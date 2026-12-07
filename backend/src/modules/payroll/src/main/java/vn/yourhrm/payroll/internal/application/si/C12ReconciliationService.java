package vn.yourhrm.payroll.internal.application.si;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.LegalEntityProfiles;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.calc.CalcInputAssembler;
import vn.yourhrm.payroll.internal.domain.calc.CalcError;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.calc.PayrollKernel;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.si.SiDeclarationStore;
import vn.yourhrm.payroll.internal.infra.si.SiDeclarationStore.Declaration;
import vn.yourhrm.payroll.internal.infra.si.SiLedgerStore;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;

/**
 * Reconciliation of the VSS notice C12-TS with Payroll's contributions of a legal entity's month (BR-PAY-047,
 * US-PAY-067). The notice is imported through Core's import engine ({@link C12Import}: amounts due per fund, and per
 * employee when the notice lists them) and kept on the month's D02-LT declaration. Payroll's side is its SI history
 * of the month (employee + employer per type); a month not posted yet is calculated by the kernel for every employee
 * with a pay period (source CALCULATED). Each fund and employee gets MATCH, AMOUNT_DIFFERS, MISSING_IN_NOTICE or
 * MISSING_IN_PAYROLL with the difference (payroll - notice). Needs {@code pay.si.declaration}.
 */
@Service
public class C12ReconciliationService {

    static final List<String> FUNDS = List.of("SI", "HI", "UI", "OA_OD");

    /** One row of the notice: a fund total, or an employee's amount of a fund. */
    public record NoticeRow(String fund, String employeeNo, BigDecimal amount) {
    }

    public record Difference(String fund, String employeeNo, BigDecimal payroll, BigDecimal notice,
            BigDecimal difference, String result) {
    }

    /**
     * @param source LEDGER (posted months) or CALCULATED (the kernel, month not posted yet)
     */
    public record Reconciliation(UUID legalEntityId, LocalDate month, String source, List<Difference> funds,
            List<Difference> employees, Instant reconciledAt, List<String> notes) {
    }

    private final SiDeclarationStore declarations;
    private final SiLedgerStore ledger;
    private final ProjectionStore projections;
    private final PayGroupStore groups;
    private final CalcInputAssembler assembler;
    private final AuthorizationService authz;
    private final ObjectProvider<LegalEntityProfiles> profiles;
    private final ObjectProvider<LegalParameters> legal;
    private final JsonMapper json;
    private final PayAccess access;

    C12ReconciliationService(SiDeclarationStore declarations, SiLedgerStore ledger, ProjectionStore projections,
            PayGroupStore groups, CalcInputAssembler assembler, AuthorizationService authz,
            ObjectProvider<LegalEntityProfiles> profiles, ObjectProvider<LegalParameters> legal, JsonMapper json,
            PayAccess access) {
        this.access = access;
        this.declarations = declarations;
        this.ledger = ledger;
        this.projections = projections;
        this.groups = groups;
        this.assembler = assembler;
        this.authz = authz;
        this.profiles = profiles;
        this.legal = legal;
        this.json = json;
    }

    @PayTransactional(readOnly = true)
    public Reconciliation reconciliation(UUID legalEntityId, LocalDate month) {
        scope(legalEntityId);
        LocalDate m = month.withDayOfMonth(1);
        Declaration d = declarations.latestForRead(legalEntityId, m, SiDeclarationService.D02_LT)
                .orElseThrow(() -> ApiException.notFound("C12-TS notice", m));
        Reconciliation r = compute(legalEntityId, m, notice(d), d.c12ReconciledAt());
        // fund totals stay; the rows of confidential employees are left out (BR-PAY-120, P19-02)
        List<ProfileRow> staff = projections.profilesOf(legalEntityId, m, m.plusMonths(1).minusDays(1));
        PayAccess.Hidden hidden = access.hidden(staff.stream().map(ProfileRow::employmentId).toList());
        if (!hidden.any()) {
            return r;
        }
        java.util.Set<String> hiddenNos = new java.util.HashSet<>();
        for (ProfileRow p : staff) {
            if (p.employeeNo() != null && hidden.hides(p.employmentId(), PayAccess.Window.month(m))) {
                hiddenNos.add(p.employeeNo().strip().toUpperCase(Locale.ROOT));
            }
        }
        return new Reconciliation(r.legalEntityId(), r.month(), r.source(), r.funds(), r.employees().stream()
                .filter(e -> e.employeeNo() == null
                        || !hiddenNos.contains(e.employeeNo().strip().toUpperCase(Locale.ROOT)))
                .toList(), r.reconciledAt(), r.notes().stream()
                .filter(n -> hiddenNos.stream().noneMatch(no -> mentions(n, no)))
                .toList());
    }

    /** Adds a notice row of an import job (a new job replaces the previous notice) and saves the differences. */
    void addNoticeRow(UUID legalEntityId, LocalDate month, UUID jobId, NoticeRow row) {
        scope(legalEntityId);
        LocalDate m = month.withDayOfMonth(1);
        Declaration d = declarations.latest(legalEntityId, m, SiDeclarationService.D02_LT).orElseGet(() -> {
            LegalEntityProfiles.Profile le = Optional.ofNullable(profiles.getIfAvailable())
                    .flatMap(p -> p.asOf(legalEntityId, m)).filter(p -> p.siUnitCode() != null)
                    .orElseThrow(() -> ApiException.unprocessable("si-unit-code-missing",
                            "The legal entity has no VSS unit code"));
            String version = Optional.ofNullable(legal.getIfAvailable())
                    .flatMap(lp -> lp.value(SiDeclarationService.FORM_VERSION_KEY,
                            new LegalParameters.Scope(legalEntityId, null), m))
                    .map(v -> v.value() instanceof Map<?, ?> map && map.get("D02_LT") != null
                            ? map.get("D02_LT").toString() : null)
                    .orElse("UNSPECIFIED");
            UUID id = declarations.insert(legalEntityId, le.siUnitCode(), m, SiDeclarationService.D02_LT, version,
                    declarations.nextSeq(legalEntityId, m, SiDeclarationService.D02_LT), "DRAFT");
            return declarations.declaration(id).orElseThrow();
        });
        Map<String, Object> stored = stored(d);
        List<NoticeRow> rows = new ArrayList<>();
        if (jobId.toString().equals(stored.get("jobId"))) {
            rows.addAll(notice(d));
        }
        rows.add(row);
        Reconciliation r = compute(legalEntityId, m, rows, Instant.now());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("jobId", jobId.toString());
        out.put("notice", rows);
        out.put("source", r.source());
        out.put("funds", r.funds());
        out.put("employees", r.employees());
        declarations.saveC12(d.id(), json.writeValueAsString(out));
    }

    // ------------------------------------------------------------------------------------------ rules

    private Reconciliation compute(UUID le, LocalDate m, List<NoticeRow> notice, Instant at) {
        List<String> notes = new ArrayList<>();
        Map<String, BigDecimal> payrollFunds = new TreeMap<>();
        Map<String, BigDecimal> payrollEmployees = new TreeMap<>();
        String source = "LEDGER";
        var rows = ledger.currentOfMonth(le, m);
        if (!rows.isEmpty()) {
            Map<UUID, String> numbers = new LinkedHashMap<>();
            for (var r : rows) {
                if (!FUNDS.contains(r.insuranceType()) || !"CONTRIBUTE".equals(r.status())) {
                    continue;
                }
                BigDecimal amt = r.eeAmount().add(r.erAmount());
                payrollFunds.merge(r.insuranceType(), amt, BigDecimal::add);
                String no = numbers.computeIfAbsent(r.employmentId(),
                        e -> projections.profile(e).map(ProfileRow::employeeNo).orElse(e.toString()));
                payrollEmployees.merge(r.insuranceType() + "|" + no, amt, BigDecimal::add);
            }
        } else {
            source = "CALCULATED";
            LocalDate end = m.plusMonths(1).minusDays(1);
            for (ProfileRow p : projections.profilesOf(le, m, end)) {
                var period = groups.periodOf(p.employmentId(), p.endDate() != null && p.endDate().isBefore(end)
                        ? p.endDate() : end);
                if (period.isEmpty()) {
                    notes.add("no-pay-period: " + p.employeeNo());
                    continue;
                }
                try {
                    CalcResult r = PayrollKernel.calculate(assembler.assemble(p, period.get(), null).input());
                    for (CalcResult.Contribution c : r.contributions()) {
                        if (!FUNDS.contains(c.type()) || !"CONTRIBUTE".equals(c.status())) {
                            continue;
                        }
                        BigDecimal amt = c.employee().add(c.employer());
                        payrollFunds.merge(c.type(), amt, BigDecimal::add);
                        payrollEmployees.merge(c.type() + "|" + p.employeeNo(), amt, BigDecimal::add);
                    }
                } catch (CalcError e) {
                    notes.add("not-calculated: " + p.employeeNo() + " (" + e.code() + ")");
                }
            }
        }
        Map<String, BigDecimal> noticeFunds = new TreeMap<>();
        Map<String, BigDecimal> noticeEmployees = new TreeMap<>();
        for (NoticeRow n : notice) {
            if (n.employeeNo() == null || n.employeeNo().isBlank()) {
                noticeFunds.merge(n.fund(), n.amount(), BigDecimal::add);
            } else {
                noticeEmployees.merge(n.fund() + "|" + n.employeeNo().strip().toUpperCase(Locale.ROOT), n.amount(),
                        BigDecimal::add);
            }
        }
        if (noticeFunds.isEmpty()) {
            noticeEmployees.forEach((k, v) -> noticeFunds.merge(k.substring(0, k.indexOf('|')), v, BigDecimal::add));
        }
        List<Difference> funds = new ArrayList<>();
        for (String f : new TreeSet<>(union(payrollFunds, noticeFunds))) {
            funds.add(diff(f, null, payrollFunds.get(f), noticeFunds.get(f)));
        }
        List<Difference> employees = new ArrayList<>();
        if (!noticeEmployees.isEmpty()) {
            Map<String, BigDecimal> upper = new TreeMap<>();
            payrollEmployees.forEach((k, v) -> upper.merge(k.toUpperCase(Locale.ROOT), v, BigDecimal::add));
            for (String k : new TreeSet<>(union(upper, noticeEmployees))) {
                employees.add(diff(k.substring(0, k.indexOf('|')), k.substring(k.indexOf('|') + 1), upper.get(k),
                        noticeEmployees.get(k)));
            }
        }
        return new Reconciliation(le, m, source, funds, employees, at, notes);
    }

    /** Whether a note ({@code "kind: EMPLOYEE_NO"} or {@code "kind: EMPLOYEE_NO (code)"}) names the employee. */
    static boolean mentions(String note, String employeeNo) {
        String n = note.toUpperCase(Locale.ROOT);
        int i = n.indexOf(": ");
        if (i < 0) {
            return false;
        }
        String rest = n.substring(i + 2);
        return rest.equals(employeeNo) || rest.startsWith(employeeNo + " ");
    }

    private static java.util.Set<String> union(Map<String, BigDecimal> a, Map<String, BigDecimal> b) {
        java.util.Set<String> s = new TreeSet<>(a.keySet());
        s.addAll(b.keySet());
        return s;
    }

    private static Difference diff(String fund, String employee, BigDecimal payroll, BigDecimal notice) {
        String result = payroll == null ? "MISSING_IN_PAYROLL" : notice == null ? "MISSING_IN_NOTICE"
                : payroll.compareTo(notice) == 0 ? "MATCH" : "AMOUNT_DIFFERS";
        BigDecimal p = payroll == null ? BigDecimal.ZERO : payroll;
        BigDecimal n = notice == null ? BigDecimal.ZERO : notice;
        return new Difference(fund, employee, payroll, notice, p.subtract(n), result);
    }

    private Map<String, Object> stored(Declaration d) {
        if (d.c12Json() == null) {
            return Map.of();
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> m = json.readValue(d.c12Json(), Map.class);
        return m;
    }

    private List<NoticeRow> notice(Declaration d) {
        Object rows = stored(d).get("notice");
        List<NoticeRow> out = new ArrayList<>();
        if (rows instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> r) {
                    out.add(new NoticeRow(String.valueOf(r.get("fund")),
                            r.get("employeeNo") == null ? null : String.valueOf(r.get("employeeNo")),
                            new BigDecimal(String.valueOf(r.get("amount")))));
                }
            }
        }
        return out;
    }

    private void scope(UUID legalEntityId) {
        if (legalEntityId == null || !authz.can(PayrollPermissions.SI_DECLARATION,
                new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("Legal entity", legalEntityId);
        }
    }
}
