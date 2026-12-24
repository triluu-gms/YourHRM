package vn.yourhrm.payroll.internal.application.si;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.SiContributionHistory;
import vn.yourhrm.payroll.api.SiContributionPosted;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Contribution;
import vn.yourhrm.payroll.internal.infra.PayOutbox;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.si.SiLedgerStore;
import vn.yourhrm.payroll.internal.infra.si.SiLedgerStore.NewRow;
import vn.yourhrm.payroll.internal.infra.si.SiLedgerStore.Row;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Payroll's SI contribution history (US-PAY-064, IF-PAY-P-08; gap §5 #20): one current row per employment, month
 * and insurance type ({@code pay.si_contribution}), written
 * <ul>
 * <li>by an approved payroll run ({@link #post}; OPENING months are never recalculated);</li>
 * <li>by the opening-balance load {@code OB_SI_HISTORY} (ADR-0037, {@link SiHistoryImport});</li>
 * <li>by a manual adjustment ({@link #adjust}): the current row is superseded, never updated in place.</li>
 * </ul>
 * Every write publishes {@code pay.SiContributionPosted}. Reads for users need {@code pay.si.view}, adjustments
 * {@code pay.si.update}, on the employment's legal entity; other modules read through {@link SiContributionHistory}.
 */
@Service
public class SiLedgerService implements SiContributionHistory {

    static final Set<String> TYPES = Set.of("SI", "HI", "UI", "OA_OD", "TU");
    static final Set<String> STATUSES = Set.of("CONTRIBUTE", "EXEMPT", "NO_CONTRIBUTION", "NOT_PARTICIPATING");
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** What an approved run posts for one employment and month. */
    public record Posting(UUID runId, UUID runEmployeeId, UUID employmentId, UUID personId, UUID legalEntityId,
            String siUnitCode, LocalDate month, List<Contribution> contributions, String ruleApplied,
            Long legalPackVersion) {
    }

    /** A manual correction of a current row; amounts default to basis x the row's rates. */
    public record Adjustment(String status, String exemptionReasonCode, BigDecimal basisAmount, BigDecimal eeAmount,
            BigDecimal erAmount) {
    }

    private final SiLedgerStore store;
    private final ProjectionStore projections;
    private final PayOutbox outbox;
    private final AuthorizationService authz;
    private final PayAccess access;

    SiLedgerService(SiLedgerStore store, ProjectionStore projections, PayOutbox outbox, AuthorizationService authz,
            PayAccess access) {
        this.access = access;
        this.store = store;
        this.projections = projections;
        this.outbox = outbox;
        this.authz = authz;
    }

    // ------------------------------------------------------------------------------------------ module API

    @Override
    @PayTransactional(readOnly = true)
    public Years years(UUID personId, LocalDate asOf) {
        int si = store.months(personId, "SI", List.of("CONTRIBUTE", "EXEMPT"), asOf);
        int ui = store.months(personId, "UI", List.of("CONTRIBUTE"), asOf);
        return new Years(personId, asOf, si, ui, BigDecimal.valueOf(si).divide(BigDecimal.valueOf(12), 2,
                RoundingMode.HALF_UP));
    }

    @Override
    @PayTransactional(readOnly = true)
    public List<Month> months(UUID employmentId) {
        return store.currentOfEmployment(employmentId).stream().map(SiLedgerService::month).toList();
    }

    // ------------------------------------------------------------------------------------------ user API

    @PayTransactional(readOnly = true)
    public List<Month> history(UUID employmentId) {
        scope(employmentId, PayrollPermissions.SI_VIEW, PayAccess.EVER);
        return months(employmentId);
    }

    @PayTransactional(readOnly = true)
    public Years yearsOfEmployment(UUID employmentId, LocalDate asOf) {
        return years(scope(employmentId, PayrollPermissions.SI_VIEW, PayAccess.EVER), asOf);
    }

    /** Supersedes the current row {@code rowId} by an ADJUSTMENT row. */
    @PayTransactional
    public Month adjust(UUID rowId, Adjustment a, Integer version) {
        Row r = store.row(rowId).orElseThrow(() -> ApiException.notFound("SI contribution", rowId));
        scope(r.employmentId(), PayrollPermissions.SI_UPDATE, PayAccess.Window.month(r.contributionMonth()));
        if (version == null || version != r.version()) {
            throw ApiException.conflict("stale-version", "The SI row was changed; reload it");
        }
        return month(store.row(restate(r, a)).orElseThrow());
    }

    /**
     * Supersedes the current row {@code r} by an ADJUSTMENT row and publishes {@code pay.SiContributionPosted}; the
     * caller checked the permission (the manual adjustment above; a retroactive SI adjustment, BR-PAY-048). Returns
     * the new row's id.
     */
    @PayTransactional
    public UUID restate(Row r, Adjustment a) {
        if (store.current(r.employmentId(), r.contributionMonth(), r.insuranceType())
                .filter(c -> c.id().equals(r.id())).isEmpty()) {
            throw ApiException.conflict("row-superseded", "Only the current row of the month can be adjusted");
        }
        String status = a.status() == null ? r.status() : a.status().strip().toUpperCase(Locale.ROOT);
        if (!STATUSES.contains(status)) {
            throw ApiException.unprocessable("invalid-status", "The status is one of " + STATUSES);
        }
        BigDecimal basis = a.basisAmount() == null ? r.basisAmount() : a.basisAmount();
        if (basis.signum() < 0) {
            throw ApiException.unprocessable("invalid-amount", "Amounts are 0 or more");
        }
        BigDecimal ee = BigDecimal.ZERO;
        BigDecimal er = BigDecimal.ZERO;
        if ("CONTRIBUTE".equals(status)) {
            ee = a.eeAmount() != null ? a.eeAmount() : amount(basis, r.eeRate());
            er = a.erAmount() != null ? a.erAmount() : amount(basis, r.erRate());
        }
        if (ee.signum() < 0 || er.signum() < 0) {
            throw ApiException.unprocessable("invalid-amount", "Amounts are 0 or more");
        }
        store.retire(r.id());
        UUID id = store.insert(new NewRow(r.employmentId(), r.personId(), r.legalEntityId(), r.siUnitCode(),
                r.contributionMonth(), r.insuranceType(), "ADJUSTMENT", status,
                "CONTRIBUTE".equals(status) ? null : a.exemptionReasonCode(), basis, r.capAmount(), r.eeRate(),
                r.erRate(), ee, er, r.ruleApplied(), r.legalPackVersion(), null, null, null, r.id()));
        store.linkSuperseded(r.id(), id);
        posted(r.legalEntityId(), r.personId(), r.employmentId(), r.contributionMonth(), "ADJUSTMENT", null);
        return id;
    }

    /**
     * Writes the contributions of an approved run (US-PAY-064). OPENING months stay as loaded (ADR-0037: trusted,
     * never recalculated); their types are returned.
     */
    @PayTransactional
    public List<String> post(Posting p) {
        List<String> keptOpening = new ArrayList<>();
        for (Contribution c : p.contributions()) {
            Row current = store.current(p.employmentId(), p.month(), c.type()).orElse(null);
            if (current != null && "OPENING".equals(current.source())) {
                keptOpening.add(c.type());
                continue;
            }
            if (current != null) {
                store.retire(current.id());
            }
            UUID id = store.insert(new NewRow(p.employmentId(), p.personId(), p.legalEntityId(), p.siUnitCode(),
                    p.month(), c.type(), "RUN", c.status(), c.reason(), c.basis(), c.cap(), fraction(c.eeRatePct()),
                    fraction(c.erRatePct()), c.employee(), c.employer(), p.ruleApplied(), p.legalPackVersion(),
                    p.runId(), p.runEmployeeId(), null, null));
            if (current != null) {
                store.linkSuperseded(current.id(), id);
            }
        }
        posted(p.legalEntityId(), p.personId(), p.employmentId(), p.month(), "RUN", p.runId());
        return keptOpening;
    }

    // Dev2 pay-p2 (BR-PAY-079) ------------------------------------------------------------------------------------

    /**
     * The reversal of an approved run: every current row the run posted is superseded; where it had replaced an earlier
     * row (a previous run, an opening balance or an adjustment), that earlier state comes back as an ADJUSTMENT row
     * adjusting the reversed one; where it had replaced nothing, the month has no current row any more. Nothing is
     * deleted. Returns the number of rows superseded.
     */
    @PayTransactional
    public int reverseRun(UUID runId) {
        List<Row> rows = store.currentOfRun(runId);
        java.util.Set<String> months = new java.util.LinkedHashSet<>();
        for (Row r : rows) {
            Row before = store.predecessor(r.id()).orElse(null);
            store.retire(r.id());
            if (before != null) {
                UUID id = store.insert(new NewRow(before.employmentId(), before.personId(), before.legalEntityId(),
                        before.siUnitCode(), before.contributionMonth(), before.insuranceType(), "ADJUSTMENT",
                        before.status(), before.exemptionReasonCode(), before.basisAmount(), before.capAmount(),
                        before.eeRate(), before.erRate(), before.eeAmount(), before.erAmount(), before.ruleApplied(),
                        before.legalPackVersion(), null, null, null, r.id()));
                store.linkSuperseded(r.id(), id);
            }
            if (months.add(r.employmentId() + "|" + r.contributionMonth())) {
                posted(r.legalEntityId(), r.personId(), r.employmentId(), r.contributionMonth(), "ADJUSTMENT", null);
            }
        }
        return rows.size();
    }
    // end Dev2 pay-p2

    void posted(UUID legalEntityId, UUID personId, UUID employmentId, LocalDate month, String source, UUID runId) {
        List<String> statuses = store.currentOfEmployment(employmentId).stream()
                .filter(r -> r.contributionMonth().equals(month.withDayOfMonth(1)))
                .map(r -> r.insuranceType() + ":" + r.status()).toList();
        outbox.publish(new SiContributionPosted(vn.yourhrm.shared.common.tenancy.TenantContext.current().tenantId(),
                legalEntityId, personId, employmentId, month.withDayOfMonth(1), source, statuses, runId));
    }

    /**
     * The person of the employment if the user holds {@code permission} on its legal entity and may see it in the
     * period (BR-PAY-120): the whole history spans every assignment, one row its month.
     */
    private UUID scope(UUID employmentId, String permission, PayAccess.Window w) {
        var p = projections.profile(employmentId)
                .filter(x -> authz.can(permission, new AuthorizationTarget.LegalEntity(x.legalEntityId()))
                        && access.employmentVisible(employmentId, w))
                .orElseThrow(() -> ApiException.notFound("employment", employmentId));
        return p.personId();
    }

    static BigDecimal fraction(BigDecimal pct) {
        return pct == null ? null : pct.divide(HUNDRED, 8, RoundingMode.HALF_UP);
    }

    private static BigDecimal amount(BigDecimal basis, BigDecimal rate) {
        return rate == null ? BigDecimal.ZERO : basis.multiply(rate).setScale(0, RoundingMode.HALF_UP);
    }

    static Month month(Row r) {
        return new Month(r.id(), r.version(), r.employmentId(), r.legalEntityId(), r.siUnitCode(), r.contributionMonth(),
                r.insuranceType(), r.source(), r.status(), r.exemptionReasonCode(), r.basisAmount(), r.eeRate(),
                r.erRate(), r.eeAmount(), r.erAmount());
    }
}
