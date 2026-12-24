package vn.yourhrm.payroll.internal.application.advance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.component.ComponentCatalogueService;
import vn.yourhrm.payroll.internal.application.loan.LoanService;
import vn.yourhrm.payroll.internal.application.loan.LoanService.LoanOutcomeApplied;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.domain.component.LockedFlags;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.advance.AdvanceStore;
import vn.yourhrm.payroll.internal.infra.advance.AdvanceStore.Advance;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.SalaryVersion;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore.Loan;
import vn.yourhrm.payroll.internal.infra.peopleevents.PeopleEventStore;
import vn.yourhrm.payroll.internal.infra.peopleevents.PeopleEventStore.Period;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Salary advances (BR-PAY-090, Dev4 pay-p2; Bộ luật Lao động Điều 101). An employee in ESS ({@code pay.advance.self})
 * or C&amp;B ({@code pay.advance.update}) asks for an advance of the pay of a month (the deduction month); the amount
 * is capped by the setting {@value #RULES} ({@code maxPercent} of the agreed salary in force in that month, by default
 * 50 %; {@code basis} EARNED_TO_DATE prorates it by the calendar days already worked when asked within the month),
 * less the other live advances of the month; the cap is kept as evidence.
 * <p>The request becomes a SALARY_ADVANCE loan of one instalment due in the deduction month, approved through the
 * loan workflow {@code pay.LOAN_APPROVAL}. Once approved, an ADVANCE_RUN request gets a variable input of the
 * advance-pay component ({@code componentCode}, default the system component {@value #DEFAULT_COMPONENT}, seeded
 * with PIT / SI locked off, decision PAY-P2-27) targeted at the OFFCYCLE run (subtype ADVANCE) of the open period; an OUTSIDE_PAYROLL request is
 * paid by finance. Either way the regular run of the deduction month recovers it as the loan instalment (the existing
 * BR-PAY-091..093 order ADVANCE / LOAN); the request reads RECOVERED once its loan is settled.
 */
@Service
public class AdvanceService implements SettingCatalogue {

    static final String RULES = "pay.advance_rules";
    static final String DEFAULT_COMPONENT = "ADVANCE_PAY";
    static final BigDecimal DEFAULT_MAX_PERCENT = BigDecimal.valueOf(50);
    static final Set<String> CHANNELS = Set.of("ADVANCE_RUN", "OUTSIDE_PAYROLL");

    public record AdvanceRequest(UUID employmentId, LocalDate deductionMonth, BigDecimal amount, String payChannel,
            String reason) {
    }

    public record PaidRequest(LocalDate paidAt, Integer version) {
    }

    public record CancelRequest(String reason, Integer version) {
    }

    /** {@code status} is the effective one: PAID shows as RECOVERED once the loan is settled. */
    public record AdvanceView(UUID id, String requestNo, UUID employmentId, String employeeNo, String fullName,
            UUID legalEntityId, LocalDate deductionMonth, BigDecimal amount, BigDecimal capAmount, String payChannel,
            String status, String reason, boolean requestedBySelf, UUID loanId, String loanStatus,
            BigDecimal outstanding, UUID variableInputId, UUID payPeriodId, LocalDate paidAt,
            java.time.Instant decidedAt, java.time.Instant createdAt, int version) {
    }

    /** The cap the employee may still ask for in a month. */
    public record Cap(UUID employmentId, LocalDate deductionMonth, BigDecimal salary, BigDecimal maxPercent,
            String basis, BigDecimal cap, BigDecimal alreadyRequested, BigDecimal available) {
    }

    private final AdvanceStore store;
    private final LoanService loans;
    private final ProjectionStore projections;
    private final PeopleEventStore periods;
    private final AuthorizationService authz;
    private final PayAccess access;
    private final ObjectProvider<Settings> settings;
    private final BusinessClock clock;
    private final ComponentCatalogueService catalogue;

    AdvanceService(AdvanceStore store, LoanService loans, ProjectionStore projections, PeopleEventStore periods,
            AuthorizationService authz, PayAccess access, ObjectProvider<Settings> settings, BusinessClock clock,
            ComponentCatalogueService catalogue) {
        this.catalogue = catalogue;
        this.store = store;
        this.loans = loans;
        this.projections = projections;
        this.periods = periods;
        this.authz = authz;
        this.access = access;
        this.settings = settings;
        this.clock = clock;
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(new SettingDefinition(RULES, "JSON", List.of(), Map.of("maxPercent", 50, "basis", "AGREED",
                "componentCode", DEFAULT_COMPONENT), Set.of("TENANT", "LEGAL_ENTITY"), false, false,
                "Quy tắc tạm ứng lương: maxPercent (% lương thỏa thuận của tháng khấu trừ), basis AGREED | EARNED_TO_DATE"
                        + " (theo số ngày đã làm khi đề nghị trong tháng), componentCode (khoản thu nhập chi tạm ứng"
                        + " trong kỳ OFFCYCLE/ADVANCE, không tính thuế TNCN, BHXH)",
                "Salary advance rules: maxPercent (% of the agreed salary of the deduction month), basis AGREED |"
                        + " EARNED_TO_DATE (calendar days worked when asked within the month), componentCode (the"
                        + " earning paying the advance in the OFFCYCLE/ADVANCE run, without PIT / SI)"));
    }

    // ============================================================================================ C&B

    @PayTransactional
    public AdvanceView request(AdvanceRequest r) {
        ProfileRow p = profile(r.employmentId(), PayrollPermissions.ADVANCE_UPDATE);
        return create(p, r, false);
    }

    @PayTransactional(readOnly = true)
    public List<AdvanceView> list(UUID legalEntityId, UUID employmentId, String status) {
        if (legalEntityId == null && employmentId == null) {
            throw ApiException.unprocessable("employment-or-legal-entity-required",
                    "Filter by employment or legal entity");
        }
        if (legalEntityId != null && !can(PayrollPermissions.ADVANCE_VIEW, legalEntityId)) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
        List<Advance> rows = store.list(legalEntityId, employmentId, upper(status)).stream()
                .filter(a -> can(PayrollPermissions.ADVANCE_VIEW, a.legalEntityId())).toList();
        return access.visible(rows, Advance::employmentId, a -> PayAccess.EVER).stream().map(this::view).toList();
    }

    @PayTransactional(readOnly = true)
    public AdvanceView get(UUID id) {
        return view(admin(id, PayrollPermissions.ADVANCE_VIEW, false));
    }

    @PayTransactional(readOnly = true)
    public Cap cap(UUID employmentId, LocalDate month) {
        ProfileRow p = profile(employmentId, PayrollPermissions.ADVANCE_VIEW);
        return capOf(p, requireMonth(month));
    }

    /** Finance paid the advance (cash / transfer outside payroll, or the OFFCYCLE run paid it): APPROVED → PAID. */
    @PayTransactional
    public AdvanceView markPaid(UUID id, PaidRequest r) {
        Advance a = admin(id, PayrollPermissions.ADVANCE_UPDATE, true);
        if (!"APPROVED".equals(a.status())) {
            throw ApiException.conflict("advance-not-approved", "Only an APPROVED advance is paid (it is "
                    + a.status() + ")");
        }
        LocalDate paidAt = r == null || r.paidAt() == null ? clock.today() : r.paidAt();
        update(a, r == null ? null : r.version(), "PAID", a.variableInputId(), a.payPeriodId(), paidAt, false);
        return view(store.find(id, false).orElseThrow());
    }

    @PayTransactional
    public AdvanceView cancel(UUID id, CancelRequest r) {
        Advance a = admin(id, PayrollPermissions.ADVANCE_UPDATE, true);
        return doCancel(a, r);
    }

    // ============================================================================================ ESS

    @PayTransactional
    public AdvanceView requestMine(AdvanceRequest r) {
        ProfileRow p = self(r.employmentId());
        return create(p, r, true);
    }

    @PayTransactional(readOnly = true)
    public List<AdvanceView> mine(UUID employmentId) {
        ProfileRow p = self(employmentId);
        return store.list(null, p.employmentId(), null).stream().map(this::view).toList();
    }

    @PayTransactional(readOnly = true)
    public Cap myCap(UUID employmentId, LocalDate month) {
        return capOf(self(employmentId), requireMonth(month));
    }

    /** The employee withdraws an advance not decided yet. */
    @PayTransactional
    public AdvanceView cancelMine(UUID id, CancelRequest r) {
        Advance a = store.find(id, true).orElseThrow(() -> ApiException.notFound("advance", id));
        self(a.employmentId());
        if (!"PENDING_APPROVAL".equals(a.status())) {
            throw ApiException.conflict("advance-decided", "The advance was already decided; ask C&B");
        }
        return doCancel(a, r);
    }

    // ============================================================================================ loan outcome

    /** The loan of an advance was approved (ACTIVE) or sent back (DRAFT): the request follows. */
    @EventListener
    void on(LoanOutcomeApplied e) {
        if (!"SALARY_ADVANCE".equals(e.loanType())) {
            return;
        }
        Advance a = store.byLoan(e.loanId()).orElse(null);
        if (a == null) {
            return;
        }
        if (!"PENDING_APPROVAL".equals(a.status())) {
            if ("DRAFT".equals(e.status())) {
                loans.closeAdvance(e.loanId(), null);
            }
            return;
        }
        if ("ACTIVE".equals(e.status())) {
            UUID input = null;
            UUID period = null;
            if ("ADVANCE_RUN".equals(a.payChannel())) {
                Period p = openPeriod(a.employmentId(), clock.today());
                UUID component = component(a.legalEntityId());
                if (p != null && component != null) {
                    period = p.id();
                    input = periods.insertInput(p.id(), a.employmentId(), component, null, a.amount(), null,
                            "OFFCYCLE", "ADVANCE_REQUEST", a.id());
                }
            }
            update(a, a.version(), "APPROVED", input, period, null, true);
        } else {
            update(a, a.version(), "REJECTED", null, null, null, true);
            loans.closeAdvance(e.loanId(), null);
        }
    }

    // ============================================================================================ internals

    private AdvanceView create(ProfileRow p, AdvanceRequest r, boolean self) {
        LocalDate month = requireMonth(r.deductionMonth());
        if (r.amount() == null || r.amount().signum() <= 0 || r.amount().stripTrailingZeros().scale() > 0) {
            throw ApiException.unprocessable("invalid-amount", "The advance is a whole VND amount above 0");
        }
        if (month.isBefore(clock.today().withDayOfMonth(1))) {
            throw ApiException.unprocessable("deduction-month-past", "The deduction month is this month or later");
        }
        String channel = r.payChannel() == null ? "OUTSIDE_PAYROLL" : upper(r.payChannel());
        if (!CHANNELS.contains(channel)) {
            throw ApiException.unprocessable("invalid-pay-channel", "The pay channel is one of " + CHANNELS);
        }
        Cap cap = capOf(p, month);
        if (cap.salary() == null) {
            throw ApiException.unprocessable("no-agreed-salary", "No agreed salary of the employee in " + month);
        }
        if (r.amount().compareTo(cap.available()) > 0) {
            throw ApiException.unprocessable("advance-over-cap", "The advance exceeds the cap: at most "
                    + cap.available().toPlainString() + " VND this month");
        }
        UUID id = Ids.newId();
        String no = "TU-" + month.toString().substring(0, 7).replace("-", "") + "-"
                + id.toString().substring(28).toUpperCase(Locale.ROOT);
        UUID loanId = loans.draftAdvance(p, no, r.amount(), month, r.reason());
        store.insert(new AdvanceStore.NewAdvance(id, no, p.employmentId(), p.legalEntityId(), month, r.amount(),
                cap.cap(), channel, blank(r.reason()), self, loanId));
        loans.submitAdvance(loanId);
        return view(store.find(id, false).orElseThrow());
    }

    private AdvanceView doCancel(Advance a, CancelRequest r) {
        if (!"PENDING_APPROVAL".equals(a.status()) && !"APPROVED".equals(a.status())) {
            throw ApiException.conflict("advance-not-cancellable", "A " + a.status() + " advance cannot be cancelled");
        }
        if (a.variableInputId() != null && !store.cancelInput(a.variableInputId())) {
            throw ApiException.conflict("advance-input-consumed", "A run already paid the advance");
        }
        String reason = r == null ? null : blank(r.reason());
        update(a, r == null ? null : r.version(), "CANCELLED", a.variableInputId(), a.payPeriodId(), null, true);
        Loan l = a.loanId() == null ? null : loans.loanOf(a.loanId()).orElse(null);
        if (l != null && !"PENDING_APPROVAL".equals(l.status())) {
            loans.closeAdvance(l.id(), reason == null ? "advance cancelled before payment" : reason);
        } else if (l != null && l.workflowInstanceId() != null) {
            // the loan goes back to DRAFT through the workflow outcome, then is cancelled (on(LoanOutcomeApplied))
            loans.withdrawAdvance(l.id(), reason);
        }
        return view(store.find(a.id(), false).orElseThrow());
    }

    Cap capOf(ProfileRow p, LocalDate month) {
        Map<?, ?> rules = rules(p.legalEntityId());
        BigDecimal pct = number(rules.get("maxPercent"), DEFAULT_MAX_PERCENT);
        String basis = "EARNED_TO_DATE".equals(rules.get("basis")) ? "EARNED_TO_DATE" : "AGREED";
        LocalDate end = month.plusMonths(1).minusDays(1);
        SalaryVersion s = projections.salaries(p.employmentId(), month, end).stream()
                .max(Comparator.comparing(SalaryVersion::validFrom)).orElse(null);
        BigDecimal salary = s == null ? null : s.baseSalaryAmount() != null ? s.baseSalaryAmount()
                : s.agreedNetAmount();
        BigDecimal already = store.openAmount(p.employmentId(), month);
        if (salary == null) {
            return new Cap(p.employmentId(), month, null, pct, basis, BigDecimal.ZERO, already, BigDecimal.ZERO);
        }
        BigDecimal cap = cap(salary, pct, basis, month, clock.today());
        return new Cap(p.employmentId(), month, salary, pct, basis, cap, already,
                cap.subtract(already).max(BigDecimal.ZERO));
    }

    /** {@code salary x pct %}, prorated by the calendar days up to {@code today} for EARNED_TO_DATE; whole VND down. */
    static BigDecimal cap(BigDecimal salary, BigDecimal pct, String basis, LocalDate month, LocalDate today) {
        BigDecimal c = salary.multiply(pct).divide(BigDecimal.valueOf(100), 0, RoundingMode.DOWN);
        if ("EARNED_TO_DATE".equals(basis) && today.withDayOfMonth(1).equals(month)) {
            c = c.multiply(BigDecimal.valueOf(today.getDayOfMonth()))
                    .divide(BigDecimal.valueOf(month.lengthOfMonth()), 0, RoundingMode.DOWN);
        } else if ("EARNED_TO_DATE".equals(basis) && today.isBefore(month)) {
            c = BigDecimal.ZERO;
        }
        return c;
    }

    /** The OPEN period paying the advance now: today's, else next month's (its OFFCYCLE run not yet submitted). */
    private Period openPeriod(UUID employmentId, LocalDate today) {
        return periods.openPeriod(employmentId, today, "OFFCYCLE")
                .or(() -> periods.openPeriod(employmentId, today.plusMonths(1).withDayOfMonth(1), "OFFCYCLE"))
                .orElse(null);
    }

    /**
     * The component paying the advance: the system {@value #DEFAULT_COMPONENT} (seeded on first use with its PIT / SI
     * flags locked off, decision PAY-P2-27), or the tenant's own {@code componentCode} when the setting names another
     * one.
     */
    private UUID component(UUID legalEntityId) {
        Object code = rules(legalEntityId).get("componentCode");
        String c = code == null || code.toString().isBlank() ? DEFAULT_COMPONENT : code.toString();
        if (LockedFlags.locked(c)) {
            return catalogue.ensureLockedSystemComponent(c).orElse(null);
        }
        return periods.component(c).filter(x -> "ACTIVE".equals(x[2])).map(x -> (UUID) x[0]).orElse(null);
    }

    private Map<?, ?> rules(UUID legalEntityId) {
        Settings s = settings.getIfAvailable();
        if (s == null) {
            return Map.of();
        }
        try {
            return s.value(RULES, new Settings.Scope(legalEntityId, null), clock.today()) instanceof Map<?, ?> m ? m
                    : Map.of();
        } catch (RuntimeException e) {
            return Map.of();
        }
    }

    private AdvanceView view(Advance a) {
        Loan l = a.loanId() == null ? null : loans.loanOf(a.loanId()).orElse(null);
        String status = "PAID".equals(a.status()) && l != null && "SETTLED".equals(l.status()) ? "RECOVERED"
                : a.status();
        return new AdvanceView(a.id(), a.requestNo(), a.employmentId(), a.employeeNo(), a.fullName(),
                a.legalEntityId(), a.deductionMonth(), a.amount(), a.capAmount(), a.payChannel(), status, a.reason(),
                a.requestedBySelf(), a.loanId(), l == null ? null : l.status(), l == null ? null : l.outstanding(),
                a.variableInputId(), a.payPeriodId(), a.paidAt(), a.decidedAt(), a.createdAt(), a.version());
    }

    private void update(Advance a, Integer version, String status, UUID input, UUID period, LocalDate paidAt,
            boolean decided) {
        if (version != null && version != a.version()
                || !store.update(a.id(), a.version(), status, input, period, paidAt, decided)) {
            throw ApiException.conflict("stale-version", "The advance was changed; reload it");
        }
    }

    private ProfileRow profile(UUID employmentId, String permission) {
        ProfileRow p = employmentId == null ? null : projections.profile(employmentId)
                .filter(x -> can(permission, x.legalEntityId())
                        && access.employmentVisible(x.employmentId(), PayAccess.EVER)).orElse(null);
        if (p == null) {
            throw ApiException.notFound("employment", employmentId);
        }
        return p;
    }

    private ProfileRow self(UUID employmentId) {
        ProfileRow p = employmentId == null ? null : projections.profile(employmentId).orElse(null);
        if (p == null || !authz.can(PayrollPermissions.ADVANCE_SELF, new AuthorizationTarget.Employee(
                p.employmentId(), p.legalEntityId(), p.orgUnitId(), null))) {
            throw ApiException.notFound("employment", employmentId);
        }
        return p;
    }

    private Advance admin(UUID id, String permission, boolean forUpdate) {
        Advance a = store.find(id, forUpdate).orElse(null);
        if (a == null || !can(permission, a.legalEntityId())
                || !access.employmentVisible(a.employmentId(), PayAccess.EVER)) {
            throw ApiException.notFound("advance", id);
        }
        return a;
    }

    private boolean can(String permission, UUID legalEntityId) {
        return authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId));
    }

    private static LocalDate requireMonth(LocalDate month) {
        if (month == null) {
            throw ApiException.unprocessable("deduction-month-required", "The deduction month is required");
        }
        return month.withDayOfMonth(1);
    }

    private static BigDecimal number(Object v, BigDecimal dflt) {
        if (v instanceof Number n) {
            return new BigDecimal(n.toString());
        }
        try {
            return v == null ? dflt : new BigDecimal(v.toString());
        } catch (NumberFormatException e) {
            return dflt;
        }
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
