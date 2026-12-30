package vn.yourhrm.payroll.internal.application.priorincome;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.pit.PitStore;
import vn.yourhrm.payroll.internal.infra.priorincome.PriorIncomeStore;
import vn.yourhrm.payroll.internal.infra.priorincome.PriorIncomeStore.Income;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Income from a previous employer of the group in the tax year (BR-PAY-063, Payroll phase 2), for the PIT
 * finalisation of an employee transferred within the group who authorised the new employer ({@code [verify-legal]}):
 * <ul>
 * <li><b>From another legal entity of the tenant</b> ({@link #pull}): the taxable income, insurance, other deductions
 * and PIT withheld of the person at that legal entity in the year — its frozen runs (SUBMITTED or later) and opening
 * balances — copied into a record of the finalising employment (needs {@code pay.pit.view} on the source legal
 * entity too). The copy is frozen: a later change there needs the record cancelled and pulled again.</li>
 * <li><b>From a group company outside YourHRM</b> ({@link #create}): entered from its withholding certificate.</li>
 * </ul>
 * The finalisation ({@code PitFinalisationService}) adds the ACTIVE records to the employee's 05-1 line and no longer
 * reads the runs of a source legal entity covered by a record. Recording needs {@code pay.pit_prior.update}, reading
 * {@code pay.pit.view}, on the finalising legal entity.
 */
@Service
public class PriorIncomeService {

    public record IncomeView(UUID id, UUID legalEntityId, UUID employmentId, String employeeNo, String fullName,
            int taxYear, String sourceKind, UUID sourceLegalEntityId, String sourceEmployerName,
            String sourceEmployerMst, LocalDate fromMonth, LocalDate toMonth, BigDecimal taxable, BigDecimal insurance,
            BigDecimal otherDeductions, BigDecimal pitWithheld, String certificateRef, String status,
            String cancelReason, String note, int version) {
    }

    public record PullRequest(UUID employmentId, Integer taxYear, UUID sourceLegalEntityId, String note) {
    }

    public record CreateRequest(UUID employmentId, Integer taxYear, String sourceEmployerName,
            String sourceEmployerMst, LocalDate fromMonth, LocalDate toMonth, BigDecimal taxable,
            BigDecimal insurance, BigDecimal otherDeductions, BigDecimal pitWithheld, String certificateRef,
            String note) {
    }

    public record CancelRequest(String reason, Integer version) {
    }

    private final PriorIncomeStore store;
    private final PitStore pit;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final PayAccess access;

    PriorIncomeService(PriorIncomeStore store, PitStore pit, ProjectionStore projections, AuthorizationService authz,
            PayAccess access) {
        this.store = store;
        this.pit = pit;
        this.projections = projections;
        this.authz = authz;
        this.access = access;
    }

    @PayTransactional(readOnly = true)
    public List<IncomeView> list(UUID legalEntityId, Integer taxYear, UUID employmentId) {
        scope(legalEntityId, PayrollPermissions.PIT_VIEW);
        return store.list(legalEntityId, taxYear, employmentId).stream()
                .filter(i -> access.employmentVisible(i.employmentId(), PayAccess.Window.year(i.taxYear())))
                .map(this::view).toList();
    }

    /** Copies the person's income of the year at another legal entity of the tenant. */
    @PayTransactional
    public IncomeView pull(PullRequest r) {
        if (r == null || r.employmentId() == null || r.taxYear() == null || r.sourceLegalEntityId() == null) {
            throw ApiException.unprocessable("prior-income-input-required",
                    "The employment, the tax year and the previous legal entity are required");
        }
        var p = target(r.employmentId(), r.taxYear());
        if (r.sourceLegalEntityId().equals(p.legalEntityId())) {
            throw ApiException.unprocessable("prior-income-same-entity",
                    "The previous legal entity must differ from the finalising one");
        }
        if (!authz.can(PayrollPermissions.PIT_VIEW, new AuthorizationTarget.LegalEntity(r.sourceLegalEntityId()))) {
            throw ApiException.notFound("legal entity", r.sourceLegalEntityId());
        }
        int year = r.taxYear();
        BigDecimal taxable = BigDecimal.ZERO;
        BigDecimal ins = BigDecimal.ZERO;
        BigDecimal other = BigDecimal.ZERO;
        BigDecimal withheld = BigDecimal.ZERO;
        LocalDate from = null;
        LocalDate to = null;
        for (PitStore.Withholding w : pit.ofPersonYear(p.personId(), year)) {
            if (!w.legalEntityId().equals(r.sourceLegalEntityId())) {
                continue;
            }
            taxable = taxable.add(nz(w.taxable()));
            ins = ins.add(nz(w.siDeduction()));
            other = other.add(nz(w.otherDeduction()));
            withheld = withheld.add(nz(w.pit()));
            from = min(from, w.taxMonth());
            to = max(to, w.taxMonth());
        }
        for (PitStore.Opening o : pit.openingOfPersonYear(p.personId(), year)) {
            if (!o.legalEntityId().equals(r.sourceLegalEntityId())) {
                continue;
            }
            switch (o.code()) {
                case "TAXABLE" -> taxable = taxable.add(nz(o.amount()));
                case "SI_EE", "HI_EE", "UI_EE" -> ins = ins.add(nz(o.amount()));
                case "OTHER_DEDUCTION" -> other = other.add(nz(o.amount()));
                case "PIT_WITHHELD" -> withheld = withheld.add(nz(o.amount()));
                default -> {
                    continue;
                }
            }
            from = min(from, o.month());
            to = max(to, o.month());
        }
        if (from == null) {
            throw ApiException.unprocessable("prior-income-none",
                    "The previous legal entity paid the person nothing in " + year + " (frozen runs, opening balances)");
        }
        boolean dup = store.active(r.employmentId(), year).stream()
                .anyMatch(i -> r.sourceLegalEntityId().equals(i.sourceLegalEntityId()));
        if (dup) {
            throw ApiException.conflict("prior-income-exists",
                    "An active record of that legal entity exists; cancel it before pulling again");
        }
        UUID id = store.insert(new Income(null, p.legalEntityId(), r.employmentId(), p.personId(), year,
                "GROUP_ENTITY", r.sourceLegalEntityId(), null, null, from, to, taxable, ins, other, withheld, null,
                "ACTIVE", null, blank(r.note()), 0));
        return view(store.find(id, false).orElseThrow());
    }

    /** Records the income of a group company outside YourHRM from its withholding certificate. */
    @PayTransactional
    public IncomeView create(CreateRequest r) {
        if (r == null || r.employmentId() == null || r.taxYear() == null || blank(r.sourceEmployerName()) == null
                || r.fromMonth() == null || r.toMonth() == null) {
            throw ApiException.unprocessable("prior-income-input-required",
                    "The employment, the tax year, the previous employer and the months are required");
        }
        var p = target(r.employmentId(), r.taxYear());
        int year = r.taxYear();
        LocalDate from = r.fromMonth().withDayOfMonth(1);
        LocalDate to = r.toMonth().withDayOfMonth(1);
        if (from.getYear() != year || to.getYear() != year || to.isBefore(from)) {
            throw ApiException.unprocessable("prior-income-months-invalid",
                    "The months must be within the tax year, from before to");
        }
        for (BigDecimal v : new BigDecimal[] {r.taxable(), r.insurance(), r.otherDeductions(), r.pitWithheld()}) {
            if (v != null && v.signum() < 0) {
                throw ApiException.unprocessable("invalid-amount", "Amounts are 0 or more");
            }
        }
        UUID id = store.insert(new Income(null, p.legalEntityId(), r.employmentId(), p.personId(), year, "EXTERNAL",
                null, blank(r.sourceEmployerName()), blank(r.sourceEmployerMst()), from, to, nz(r.taxable()),
                nz(r.insurance()), nz(r.otherDeductions()), nz(r.pitWithheld()), blank(r.certificateRef()), "ACTIVE",
                null, blank(r.note()), 0));
        return view(store.find(id, false).orElseThrow());
    }

    @PayTransactional
    public IncomeView cancel(UUID id, CancelRequest r) {
        Income i = store.find(id, true).orElseThrow(() -> ApiException.notFound("prior employer income", id));
        scope(i.legalEntityId(), PayrollPermissions.PIT_PRIOR_INCOME);
        if (!access.employmentVisible(i.employmentId(), PayAccess.Window.year(i.taxYear()))) {
            throw ApiException.notFound("prior employer income", id);
        }
        if (r == null || r.version() == null || r.version() != i.version()) {
            throw ApiException.conflict("stale-version", "The record was changed; reload it");
        }
        String reason = blank(r.reason());
        if (reason == null) {
            throw ApiException.unprocessable("prior-income-reason-required", "Give the reason of the cancellation");
        }
        if (!"ACTIVE".equals(i.status())) {
            throw ApiException.conflict("prior-income-cancelled", "The record is already cancelled");
        }
        store.cancel(id, reason);
        return view(store.find(id, false).orElseThrow());
    }

    /**
     * The ACTIVE records of an employment's tax year, for the finalisation (the caller checked its own permission).
     */
    public List<Income> forFinalisation(UUID employmentId, int taxYear) {
        return store.active(employmentId, taxYear);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private ProjectionStore.ProfileRow target(UUID employmentId, int year) {
        var p = projections.profile(employmentId).orElseThrow(() -> ApiException.notFound("employment", employmentId));
        scope(p.legalEntityId(), PayrollPermissions.PIT_PRIOR_INCOME);
        if (!access.employmentVisible(employmentId, PayAccess.Window.year(year))) {
            throw ApiException.notFound("employment", employmentId);
        }
        return p;
    }

    private void scope(UUID legalEntityId, String permission) {
        if (legalEntityId == null || !authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
    }

    private IncomeView view(Income i) {
        var p = projections.profile(i.employmentId()).orElse(null);
        return new IncomeView(i.id(), i.legalEntityId(), i.employmentId(), p == null ? null : p.employeeNo(),
                p == null ? null : p.fullName(), i.taxYear(), i.sourceKind(), i.sourceLegalEntityId(),
                i.sourceEmployerName(), i.sourceEmployerMst(), i.fromMonth(), i.toMonth(), i.taxable(), i.insurance(),
                i.other(), i.withheld(), i.certificateRef(), i.status(), i.cancelReason(), i.note(), i.version());
    }

    private static LocalDate min(LocalDate a, LocalDate b) {
        LocalDate m = b.withDayOfMonth(1);
        return a == null || m.isBefore(a) ? m : a;
    }

    private static LocalDate max(LocalDate a, LocalDate b) {
        LocalDate m = b.withDayOfMonth(1);
        return a == null || m.isAfter(a) ? m : a;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
