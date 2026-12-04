package vn.yourhrm.payroll.internal.application.settlement;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.SeveranceComputed;
import vn.yourhrm.payroll.api.SiContributionHistory;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.settlement.Severance;
import vn.yourhrm.payroll.internal.infra.PayOutbox;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.settlement.SettlementStore;
import vn.yourhrm.payroll.internal.infra.settlement.SettlementStore.Row;
import vn.yourhrm.people.api.SeparationEvents;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Severance / job-loss allowance of a leaver (US-PAY-088, decision P14-05): the service periods come with People's
 * {@code EmployeeTerminated} (or are given by hand), the unemployment-insurance months from Payroll's SI history
 * (opening balances included), the 6-month average salary from the salary history People sent (initial load
 * included); the legal values are LPS keys {@code [verify-legal]}. The result is stored on the final settlement (the
 * settlement run pays it), published as {@code pay.SeveranceComputed} for People (IF-PAY-P-10).
 */
@Service
public class SeveranceService {

    private static final Logger log = LoggerFactory.getLogger(SeveranceService.class);

    /** A period given by hand. */
    public record PeriodRequest(String kind, LocalDate from, LocalDate to) {
    }

    private final SettlementStore store;
    private final FinalSettlementService settlements;
    private final ProjectionStore projections;
    private final ObjectProvider<SiContributionHistory> si;
    private final ObjectProvider<LegalParameters> legal;
    private final PayOutbox outbox;
    private final JsonMapper json;

    SeveranceService(SettlementStore store, FinalSettlementService settlements, ProjectionStore projections,
            ObjectProvider<SiContributionHistory> si, ObjectProvider<LegalParameters> legal, PayOutbox outbox,
            JsonMapper json) {
        this.store = store;
        this.settlements = settlements;
        this.projections = projections;
        this.si = si;
        this.legal = legal;
        this.outbox = outbox;
        this.json = json;
    }

    /** People's service periods and severance type with {@code EmployeeTerminated}. */
    public void terminated(UUID settlementId, String severanceType, String eligibility,
            List<SeparationEvents.ServicePeriod> periods) {
        List<Map<String, Object>> stored = new ArrayList<>();
        for (SeparationEvents.ServicePeriod p : periods) {
            stored.add(period(p.periodKind(), p.periodFrom(), p.periodTo()));
        }
        store.servicePeriods(settlementId, json.writeValueAsString(stored), kind(severanceType, eligibility));
        try {
            compute(store.get(settlementId, true).orElseThrow());
        } catch (ApiException e) {
            log.warn("Severance of final settlement {} not computed: {}", settlementId, e.getMessage());
        }
    }

    /** Recomputes the severance, optionally with the kind and service periods given. */
    @PayTransactional
    public FinalSettlementService.SettlementView recompute(UUID id, String kind, List<PeriodRequest> periods) {
        Row r = settlements.visible(id, PayrollPermissions.SETTLEMENT_UPDATE, true);
        if (!"OPEN".equals(r.status()) && !"CALCULATED".equals(r.status())) {
            throw ApiException.conflict("settlement-not-open", "A " + r.status() + " settlement keeps its severance");
        }
        if (kind != null || periods != null) {
            String k = kind == null ? r.severanceKind() : kind(kind, null);
            String p = r.servicePeriodsJson();
            if (periods != null) {
                List<Map<String, Object>> stored = new ArrayList<>();
                for (PeriodRequest x : periods) {
                    if (x.kind() == null || x.from() == null || x.to() == null || x.to().isBefore(x.from())) {
                        throw ApiException.unprocessable("service-period-invalid", "A service period needs a kind"
                                + " and from <= to");
                    }
                    stored.add(period(x.kind().strip().toUpperCase(Locale.ROOT), x.from(), x.to()));
                }
                p = json.writeValueAsString(stored);
            }
            store.servicePeriods(id, p, k);
        }
        compute(store.get(id, true).orElseThrow());
        return settlements.view(store.get(id, false).orElseThrow());
    }

    @SuppressWarnings("unchecked")
    void compute(Row r) {
        String kind = r.severanceKind() == null ? "NONE" : r.severanceKind();
        List<Severance.ServicePeriod> periods = new ArrayList<>();
        List<Map<String, Object>> stored = r.servicePeriodsJson() == null ? List.of()
                : json.readValue(r.servicePeriodsJson(), List.class);
        for (Map<String, Object> m : stored) {
            periods.add(new Severance.ServicePeriod(String.valueOf(m.get("kind")),
                    LocalDate.parse(String.valueOf(m.get("from"))), LocalDate.parse(String.valueOf(m.get("to")))));
        }
        Severance.Result res;
        if ("NONE".equals(kind)) {
            res = new Severance.Result(Severance.months(periods, List.of("WORKED", "RECOGNISED_PRIOR")),
                    Severance.months(periods, List.of("PAID_SEVERANCE", "PAID_JOB_LOSS")), BigDecimal.ZERO,
                    BigDecimal.ZERO, BigDecimal.ZERO, null, null);
        } else {
            LocalDate asOf = r.terminationDate();
            UUID le = r.legalEntityId();
            boolean jobLoss = "JOB_LOSS".equals(kind);
            Severance.Rules rules = new Severance.Rules(
                    value(le, jobLoss ? PayrollLegalKeys.JOB_LOSS_MONTHS_PER_YEAR
                            : PayrollLegalKeys.SEVERANCE_MONTHS_PER_YEAR, asOf),
                    value(le, PayrollLegalKeys.SEVERANCE_HALF_YEAR_MONTHS, asOf),
                    jobLoss ? value(le, PayrollLegalKeys.JOB_LOSS_MIN_MONTHS, asOf) : null,
                    value(le, PayrollLegalKeys.SEVERANCE_BASIS_MONTHS, asOf).intValue());
            SiContributionHistory history = si.getIfAvailable();
            BigDecimal ui = history == null ? BigDecimal.ZERO
                    : BigDecimal.valueOf(history.years(r.personId(), asOf).uiMonths());
            List<Severance.Salary> salaries = new ArrayList<>();
            for (ProjectionStore.SalaryVersion v : projections.salaries(r.employmentId(),
                    asOf.minusMonths(rules.basisMonths() + 1L).withDayOfMonth(1), asOf)) {
                BigDecimal monthly = v.baseSalaryAmount();
                for (Map<String, Object> a : v.allowances() == null ? List.<Map<String, Object>>of() : v.allowances()) {
                    if (a.get("amount") != null) {
                        monthly = monthly.add(new BigDecimal(String.valueOf(a.get("amount"))));
                    }
                }
                salaries.add(new Severance.Salary(v.validFrom(), v.validTo(), monthly));
            }
            res = Severance.compute(kind, periods, ui, salaries, asOf, rules);
        }
        store.severance(r.id(), res.serviceMonths(), res.paidMonths(), res.uiMonths(), res.basis(), res.amount(),
                kind, res.countedYears());
        if (r.runId() != null && "CALCULATED".equals(r.status())) {
            store.runStale(r.runId(), "SEVERANCE_CHANGED");
        }
        outbox.publish(new SeveranceComputed(TenantContext.current().tenantId(), r.legalEntityId(), r.id(),
                r.employmentId(), r.personId(), r.terminationDate(), kind, res.serviceMonths(), res.paidMonths(),
                res.uiMonths(), res.countedYears()));
    }

    private BigDecimal value(UUID le, String key, LocalDate asOf) {
        LegalParameters lp = legal.getIfAvailable();
        Optional<Object> v = lp == null ? Optional.empty()
                : lp.value(key, new LegalParameters.Scope(le, null), asOf).map(LegalParameters.Value::value);
        return v.map(x -> x instanceof BigDecimal b ? b : new BigDecimal(String.valueOf(x)))
                .orElseThrow(() -> ApiException.unprocessable("legal-parameter-missing", "The legal parameter " + key
                        + " has no value"));
    }

    /** People's severance type and eligibility as Payroll's kind. */
    static String kind(String type, String eligibility) {
        if ("NOT_ELIGIBLE".equals(eligibility) || type == null) {
            return "NONE";
        }
        return switch (type.strip().toUpperCase(Locale.ROOT)) {
            case "SEVERANCE", "SEVERANCE_ALLOWANCE" -> "SEVERANCE";
            case "JOB_LOSS", "JOB_LOSS_ALLOWANCE" -> "JOB_LOSS";
            default -> "NONE";
        };
    }

    private static Map<String, Object> period(String kind, LocalDate from, LocalDate to) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("kind", kind);
        m.put("from", from.toString());
        m.put("to", to.toString());
        return m;
    }
}
