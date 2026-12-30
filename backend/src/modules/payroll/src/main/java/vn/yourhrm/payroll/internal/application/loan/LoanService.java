package vn.yourhrm.payroll.internal.application.loan;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.LoanBalances;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.PayrollProcessTypes;
import vn.yourhrm.payroll.internal.domain.loan.Instalments;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.ProfileRow;
import vn.yourhrm.payroll.internal.infra.loan.DeductionStore;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore.Instalment;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore.Loan;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore.Txn;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;

/**
 * Interest-free employee loans and salary / cash advances recovered through payroll (BR-PAY-091, US-PAY-089; interest
 * is P2). C&amp;B creates a loan (DRAFT) with its instalment plan (a count or an instalment amount, from a start month)
 * and submits it to the Core workflow {@code pay.LOAN_APPROVAL}; on approval it becomes ACTIVE (disbursed outside
 * payroll, ledger DISBURSEMENT), on rejection or withdrawal it returns to DRAFT. An ACTIVE loan can be paused from a
 * month (no instalment is due while PAUSED; on resume the open instalments restart, one a month, from the resume
 * month), repaid early (shortening the plan from its end), or written off. Payroll recovers the instalments due in
 * the period from the net pay; the balance still open when the employment ends is due in the final pay
 * ({@code settleOnExit}). Data scope: the employment's legal entity ({@code pay.loan.view/update}); hidden = 404.
 */
@Service
public class LoanService implements LoanBalances {

    static final Set<String> TYPES = Set.of("LOAN", "SALARY_ADVANCE", "CASH_ADVANCE");
    static final String SUBJECT_TYPE = "pay.loan";

    public record CreateRequest(UUID employmentId, String loanType, String loanNo, BigDecimal principal,
            Integer installmentCount, BigDecimal installmentAmount, LocalDate startMonth, String componentCode,
            String note) {
    }

    public record PauseRequest(LocalDate fromMonth, String reason, Integer version) {
    }

    public record ResumeRequest(LocalDate fromMonth, Integer version) {
    }

    public record RepaymentRequest(BigDecimal amount, LocalDate date, String note, Integer version) {
    }

    public record WriteOffRequest(String reason, Integer version) {
    }

    public record LoanView(UUID id, UUID employmentId, String employeeNo, String fullName, UUID legalEntityId,
            String loanNo, String loanType, BigDecimal principal, BigDecimal outstanding, Integer installmentCount,
            BigDecimal installmentAmount, LocalDate startMonth, String status, String componentCode,
            LocalDate pausedFrom, String pauseReason, String note, String source, UUID workflowInstanceId,
            LocalDate disbursedAt, LocalDate settledAt, int version, List<Instalment> schedule,
            List<Txn> transactions) {
    }

    private final LoanStore store;
    private final DeductionStore deductions;
    private final ProjectionStore projections;
    private final AuthorizationService authz;
    private final WorkflowService workflow;
    private final LoanLedger ledger;
    private final BusinessClock clock;
    private final PayAccess access;
    private final ApplicationEventPublisher events;
    private final LoanInterestService interest;

    LoanService(LoanStore store, DeductionStore deductions, ProjectionStore projections, AuthorizationService authz,
            WorkflowService workflow, LoanLedger ledger, BusinessClock clock, PayAccess access,
            ApplicationEventPublisher events, LoanInterestService interest) {
        this.interest = interest;
        this.access = access;
        this.events = events;
        this.store = store;
        this.deductions = deductions;
        this.projections = projections;
        this.authz = authz;
        this.workflow = workflow;
        this.ledger = ledger;
        this.clock = clock;
    }

    // ================================================================================================= C&B

    @PayTransactional
    public LoanView create(CreateRequest r) {
        ProfileRow p = r.employmentId() == null ? null : projections.profile(r.employmentId())
                .filter(x -> can(PayrollPermissions.LOAN_UPDATE, x.legalEntityId())
                        && access.employmentVisible(x.employmentId(), PayAccess.EVER)).orElse(null);
        if (p == null) {
            throw ApiException.notFound("employment", r.employmentId());
        }
        String type = r.loanType() == null ? "LOAN" : r.loanType().strip().toUpperCase(Locale.ROOT);
        if (!TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-loan-type", "The loan type is one of " + TYPES);
        }
        if (r.principal() == null || r.principal().signum() <= 0 || r.principal().stripTrailingZeros().scale() > 0) {
            throw ApiException.unprocessable("invalid-principal", "The principal is a whole VND amount above 0");
        }
        if (r.startMonth() == null) {
            throw ApiException.unprocessable("start-month-required", "The first instalment month is required");
        }
        List<BigDecimal> plan = plan(r.principal(), r.installmentCount(), r.installmentAmount());
        UUID component = component(r.componentCode());
        String no = r.loanNo() == null || r.loanNo().isBlank() ? null : r.loanNo().strip();
        UUID id = Ids.newId();
        if (no == null) {
            no = "VAY-" + id.toString().substring(24).toUpperCase(Locale.ROOT);
        } else if (store.loanNoTaken(no)) {
            throw ApiException.conflict("loan-no-taken", "Loan number " + no + " is already used");
        }
        LocalDate start = r.startMonth().withDayOfMonth(1);
        store.insert(new LoanStore.NewLoan(id, p.employmentId(), p.legalEntityId(), no, type, r.principal(),
                r.principal(), plan.size(), plan.getFirst(), start, "DRAFT", component, blank(r.note()), "APP", null,
                null));
        for (int i = 0; i < plan.size(); i++) {
            store.insertInstalment(id, i + 1, start.plusMonths(i), plan.get(i));
        }
        return view(store.find(id, false).orElseThrow());
    }

    /** DRAFT → PENDING_APPROVAL with a Core workflow; a flow that approves at once activates the loan. */
    @PayTransactional
    public LoanView submit(UUID id, Integer version) {
        Loan l = admin(id, PayrollPermissions.LOAN_UPDATE, true);
        requireVersion(l, version);
        requireStatus(l, "DRAFT");
        return doSubmit(l);
    }

    private LoanView doSubmit(Loan l) {
        UUID id = l.id();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("loanNo", l.loanNo());
        summary.put("loanType", l.loanType());
        summary.put("employeeNo", l.employeeNo() == null ? "" : l.employeeNo());
        summary.put("principal", l.principal());
        summary.put("installments", l.installmentCount() == null ? 0 : l.installmentCount());
        summary.put("startMonth", l.startMonth().toString());
        update(l, "PENDING_APPROVAL", l.outstanding(), null, null, null, null, null);
        StartResult res = workflow.start(new StartRequest(PayrollProcessTypes.LOAN_APPROVAL, SUBJECT_TYPE, l.id(),
                l.version() + 1, "loan:" + l.id() + ":" + l.version(), null, null, l.legalEntityId(), l.orgUnitId(),
                null, null, summary, Map.of("loanType", l.loanType()), Map.of()));
        // the outcome may already have been applied (a flow without steps completes inside start)
        Loan now = store.find(id, true).orElseThrow();
        update(now, now.status(), now.outstanding(), now.pausedFrom(), now.pauseReason(), res.instanceId(),
                now.disbursedAt(), now.settledAt());
        if ("APPROVED".equals(res.status()) && "PENDING_APPROVAL".equals(now.status())) {
            applyOutcome(l.id(), "APPROVED");
        }
        return view(store.find(id, false).orElseThrow());
    }

    /** The workflow outcome: APPROVED → ACTIVE (disbursed today); REJECTED / WITHDRAWN / CANCELLED → DRAFT. */
    @PayTransactional
    public Map<String, Object> applyOutcome(UUID loanId, String outcome) {
        Loan l = store.find(loanId, true).orElseThrow(() -> ApiException.notFound("loan", loanId));
        if (!"PENDING_APPROVAL".equals(l.status())) {
            return Map.of("loanId", loanId.toString(), "status", l.status(), "applied", false);
        }
        if ("APPROVED".equals(outcome)) {
            LocalDate today = clock.today();
            update(l, "ACTIVE", l.outstanding(), null, null, l.workflowInstanceId(), today, null);
            store.insertTxn(l.id(), "DISBURSEMENT", today, null, l.principal(), l.outstanding(), null, null, "[]",
                    null);
        } else {
            update(l, "DRAFT", l.outstanding(), null, null, l.workflowInstanceId(), null, null);
        }
        Loan after = store.find(loanId, false).orElseThrow();
        events.publishEvent(new LoanOutcomeApplied(loanId, after.loanType(), after.status())); // Dev4 pay-p2
        return Map.of("loanId", loanId.toString(), "status", after.status(), "applied", true);
    }

    @PayTransactional
    public LoanView cancel(UUID id, Integer version) {
        Loan l = admin(id, PayrollPermissions.LOAN_UPDATE, true);
        requireVersion(l, version);
        requireStatus(l, "DRAFT");
        update(l, "CANCELLED", l.outstanding(), null, null, l.workflowInstanceId(), null, null);
        return view(store.find(id, false).orElseThrow());
    }

    @PayTransactional
    public LoanView pause(UUID id, PauseRequest r) {
        Loan l = admin(id, PayrollPermissions.LOAN_UPDATE, true);
        requireVersion(l, r.version());
        requireStatus(l, "ACTIVE");
        if (r.fromMonth() == null || r.reason() == null || r.reason().isBlank()) {
            throw ApiException.unprocessable("pause-month-and-reason-required", "The first paused month and the"
                    + " reason are required");
        }
        update(l, "PAUSED", l.outstanding(), r.fromMonth().withDayOfMonth(1), r.reason().strip(),
                l.workflowInstanceId(), l.disbursedAt(), null);
        return view(store.find(id, false).orElseThrow());
    }

    /** PAUSED → ACTIVE: the open instalments restart one a month from {@code fromMonth} (P12-04). */
    @PayTransactional
    public LoanView resume(UUID id, ResumeRequest r) {
        Loan l = admin(id, PayrollPermissions.LOAN_UPDATE, true);
        requireVersion(l, r.version());
        requireStatus(l, "PAUSED");
        if (r.fromMonth() == null || r.fromMonth().withDayOfMonth(1).isBefore(l.pausedFrom())) {
            throw ApiException.unprocessable("invalid-resume-month", "The resume month is required and not before"
                    + " the first paused month " + l.pausedFrom());
        }
        LocalDate m = r.fromMonth().withDayOfMonth(1);
        for (Instalment i : store.schedule(l.id())) {
            if (i.open().signum() > 0 && !"WAIVED".equals(i.status())) {
                store.updateInstalment(i.id(), m, i.deducted(), i.deducted().signum() > 0 ? "PARTIAL" : "SCHEDULED",
                        i.runId());
                m = m.plusMonths(1);
            }
        }
        update(l, "ACTIVE", l.outstanding(), null, null, l.workflowInstanceId(), l.disbursedAt(), null);
        return view(store.find(id, false).orElseThrow());
    }

    /**
     * Early repayment outside payroll: the plan is shortened from its last instalment (P12-04); for a loan with
     * REDUCING interest a partial repayment is spread over the open instalments and the interest recomputed
     * (PAY-P2-28).
     */
    @PayTransactional
    public LoanView repay(UUID id, RepaymentRequest r) {
        Loan l = admin(id, PayrollPermissions.LOAN_UPDATE, true);
        requireVersion(l, r.version());
        if (!"ACTIVE".equals(l.status()) && !"PAUSED".equals(l.status())) {
            throw ApiException.conflict("loan-not-active", "The loan is " + l.status());
        }
        if (r.amount() == null || r.amount().signum() <= 0 || r.amount().compareTo(l.outstanding()) > 0
                || r.amount().stripTrailingZeros().scale() > 0) {
            throw ApiException.unprocessable("invalid-repayment", "The repayment is a whole VND amount above 0 and"
                    + " at most the outstanding balance");
        }
        LocalDate date = r.date() == null ? clock.today() : r.date();
        BigDecimal after = l.outstanding().subtract(r.amount());
        // PAY-P2-28: a partial repayment of a REDUCING-interest loan keeps the instalments (each gets smaller) and
        // recomputes the later interest; otherwise the plan is shortened from its end (P12-04)
        boolean spread = after.signum() > 0 && interest.reducing(l.id());
        String alloc = spread ? ledger.allocateProRata(l.id(), r.amount())
                : ledger.allocateBackward(l.id(), r.amount());
        store.insertTxn(l.id(), "REPAYMENT", date, null, r.amount(), after, null, null, alloc, blank(r.note()));
        if (spread) {
            interest.afterPrepayment(l.id(), date, r.amount());
        }
        boolean settled = after.signum() == 0;
        update(l, settled ? "SETTLED" : l.status(), after, l.pausedFrom(), l.pauseReason(), l.workflowInstanceId(),
                l.disbursedAt(), settled ? date : null);
        return view(store.find(id, false).orElseThrow());
    }

    @PayTransactional
    public LoanView writeOff(UUID id, WriteOffRequest r) {
        Loan l = admin(id, PayrollPermissions.LOAN_UPDATE, true);
        requireVersion(l, r.version());
        if (!"ACTIVE".equals(l.status()) && !"PAUSED".equals(l.status())) {
            throw ApiException.conflict("loan-not-active", "The loan is " + l.status());
        }
        if (r.reason() == null || r.reason().isBlank()) {
            throw ApiException.unprocessable("write-off-reason-required", "The reason of the write-off is required");
        }
        LocalDate today = clock.today();
        for (Instalment i : store.schedule(l.id())) {
            if (i.open().signum() > 0) {
                store.updateInstalment(i.id(), i.dueMonth(), i.deducted(), "WAIVED", i.runId());
            }
        }
        store.insertTxn(l.id(), "WRITE_OFF", today, null, l.outstanding(), BigDecimal.ZERO, null, null, "[]",
                r.reason().strip());
        update(l, "WRITTEN_OFF", BigDecimal.ZERO, null, null, l.workflowInstanceId(), l.disbursedAt(), null);
        return view(store.find(id, false).orElseThrow());
    }

    @PayTransactional(readOnly = true)
    public LoanView get(UUID id) {
        return view(admin(id, PayrollPermissions.LOAN_VIEW, false));
    }

    @PayTransactional(readOnly = true)
    public List<LoanView> list(UUID employmentId, UUID legalEntityId, String status) {
        if (employmentId == null && legalEntityId == null) {
            throw ApiException.unprocessable("employment-or-legal-entity-required",
                    "Filter by employment or legal entity");
        }
        if (legalEntityId != null && !can(PayrollPermissions.LOAN_VIEW, legalEntityId)) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
        List<Loan> rows = store.list(employmentId, legalEntityId, status).stream()
                .filter(l -> can(PayrollPermissions.LOAN_VIEW, l.legalEntityId())).toList();
        // a loan is timeless: hidden when the employment ever was in a confidential group (P19-01)
        return access.visible(rows, Loan::employmentId, l -> PayAccess.EVER).stream().map(l -> summary(l)).toList();
    }

    /** IF-PAY-P-09 for C&amp;B: the outstanding balances of an employment. */
    @PayTransactional(readOnly = true)
    public Summary balanceOf(UUID employmentId) {
        ProfileRow p = projections.profile(employmentId)
                .filter(x -> can(PayrollPermissions.LOAN_VIEW, x.legalEntityId())
                        && access.employmentVisible(employmentId, PayAccess.EVER))
                .orElseThrow(() -> ApiException.notFound("employment", employmentId));
        return outstanding(p.employmentId());
    }

    // ======================================================================= salary advances (Dev4 pay-p2)

    /**
     * The approval outcome of a loan was applied (published in the Payroll transaction, BR-PAY-090): an advance
     * request follows its SALARY_ADVANCE loan.
     */
    public record LoanOutcomeApplied(UUID loanId, String loanType, String status) {
    }

    /**
     * BR-PAY-090: a DRAFT SALARY_ADVANCE loan of one instalment due in {@code deductionMonth}; the caller checked the
     * access (C&amp;B or the employee in ESS). Submit it with {@link #submitAdvance}.
     */
    @PayTransactional
    public UUID draftAdvance(ProfileRow p, String requestNo, BigDecimal amount, LocalDate deductionMonth,
            String note) {
        UUID id = Ids.newId();
        LocalDate month = deductionMonth.withDayOfMonth(1);
        String no = store.loanNoTaken(requestNo) ? "TU-" + id.toString().substring(24).toUpperCase(Locale.ROOT)
                : requestNo;
        store.insert(new LoanStore.NewLoan(id, p.employmentId(), p.legalEntityId(), no, "SALARY_ADVANCE", amount,
                amount, 1, amount, month, "DRAFT", null, blank(note), "APP", null, null));
        store.insertInstalment(id, 1, month, amount);
        return id;
    }

    /** Submits the advance loan to {@code pay.LOAN_APPROVAL} (the caller checked the access). */
    @PayTransactional
    public LoanView submitAdvance(UUID loanId) {
        Loan l = store.find(loanId, true).orElseThrow(() -> ApiException.notFound("loan", loanId));
        requireStatus(l, "DRAFT");
        return doSubmit(l);
    }

    /** An advance loan that will not be paid: DRAFT → CANCELLED, or ACTIVE → SETTLED by a repayment (never paid). */
    @PayTransactional
    public void closeAdvance(UUID loanId, String reason) {
        Loan l = store.find(loanId, true).orElseThrow(() -> ApiException.notFound("loan", loanId));
        if ("DRAFT".equals(l.status())) {
            update(l, "CANCELLED", l.outstanding(), null, null, l.workflowInstanceId(), null, null);
        } else if (("ACTIVE".equals(l.status()) || "PAUSED".equals(l.status())) && l.outstanding().signum() > 0) {
            LocalDate today = clock.today();
            String alloc = ledger.allocateBackward(l.id(), l.outstanding());
            store.insertTxn(l.id(), "REPAYMENT", today, null, l.outstanding(), BigDecimal.ZERO, null, null, alloc,
                    reason == null ? "advance cancelled before payment" : reason);
            update(l, "SETTLED", BigDecimal.ZERO, null, null, l.workflowInstanceId(), l.disbursedAt(), today);
        }
    }

    /** Withdraws the approval of an advance loan still PENDING_APPROVAL (its outcome CANCELLED returns it to DRAFT). */
    @PayTransactional
    public void withdrawAdvance(UUID loanId, String reason) {
        Loan l = store.find(loanId, true).orElseThrow(() -> ApiException.notFound("loan", loanId));
        if ("PENDING_APPROVAL".equals(l.status()) && l.workflowInstanceId() != null) {
            workflow.cancelByOwner(l.workflowInstanceId(), reason == null ? "advance withdrawn" : reason);
        }
    }

    /** The loan of an advance request as it stands (status, outstanding), without an access check. */
    @PayTransactional(readOnly = true)
    public java.util.Optional<Loan> loanOf(UUID loanId) {
        return store.find(loanId, false);
    }

    // ================================================================================================= ESS

    /** ESS (US-PAY-090): one's own loans and advances with their schedule and movements. */
    @PayTransactional(readOnly = true)
    public List<LoanView> mine(UUID employmentId) {
        ProfileRow p = employmentId == null ? null : projections.profile(employmentId).orElse(null);
        if (p == null || !authz.can(PayrollPermissions.LOAN_SELF, new AuthorizationTarget.Employee(
                p.employmentId(), p.legalEntityId(), p.orgUnitId(), null))) {
            throw ApiException.notFound("employment", employmentId);
        }
        return store.list(p.employmentId(), null, null).stream()
                .filter(l -> !"DRAFT".equals(l.status()) && !"CANCELLED".equals(l.status()))
                .map(this::view).toList();
    }

    // ============================================================================================ IF-PAY-P-09

    @Override
    @PayTransactional(readOnly = true)
    public Summary outstanding(UUID employmentId) {
        List<Balance> out = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Loan l : store.list(employmentId, null, null)) {
            if (!"ACTIVE".equals(l.status()) && !"PAUSED".equals(l.status())
                    && !"PENDING_APPROVAL".equals(l.status())) {
                continue;
            }
            Instalment next = store.schedule(l.id()).stream()
                    .filter(i -> i.open().signum() > 0 && !"WAIVED".equals(i.status())).findFirst().orElse(null);
            out.add(new Balance(l.id(), l.loanNo(), l.loanType(), l.status(), l.principal(), l.outstanding(),
                    next == null ? null : next.dueMonth(), next == null ? null : next.open()));
            if (!"PENDING_APPROVAL".equals(l.status())) {
                total = total.add(l.outstanding());
            }
        }
        return new Summary(employmentId, total, out);
    }

    // ============================================================================================= internals

    static List<BigDecimal> plan(BigDecimal amount, Integer count, BigDecimal instalment) {
        try {
            if (count != null && instalment == null) {
                return Instalments.byCount(amount, count);
            }
            if (count == null && instalment != null && instalment.stripTrailingZeros().scale() <= 0) {
                return Instalments.byAmount(amount, instalment);
            }
        } catch (IllegalArgumentException | ArithmeticException e) {
            // fall through
        }
        throw ApiException.unprocessable("invalid-instalment-plan", "Give either the number of instalments (1.."
                + Instalments.MAX_COUNT + ") or a whole VND instalment amount");
    }

    /** The instalment component: a tenant DEDUCTION component, or none (kernel default line). */
    UUID component(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        Object[] c = deductions.component(code.strip()).orElse(null);
        if (c == null || !"DEDUCTION".equals(c[1]) || !"ACTIVE".equals(c[2])) {
            throw ApiException.unprocessable("invalid-deduction-component", "Component " + code
                    + " is not an active DEDUCTION component");
        }
        return (UUID) c[0];
    }

    private Loan admin(UUID id, String permission, boolean forUpdate) {
        Loan l = store.find(id, forUpdate).orElse(null);
        if (l == null || !can(permission, l.legalEntityId())
                || !access.employmentVisible(l.employmentId(), PayAccess.EVER)) {
            throw ApiException.notFound("loan", id);
        }
        return l;
    }

    private boolean can(String permission, UUID legalEntityId) {
        return authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId));
    }

    private void update(Loan l, String status, BigDecimal outstanding, LocalDate pausedFrom, String pauseReason,
            UUID workflowInstanceId, LocalDate disbursedAt, LocalDate settledAt) {
        if (!store.update(l.id(), l.version(), status, outstanding, pausedFrom, pauseReason, workflowInstanceId,
                disbursedAt, settledAt)) {
            throw ApiException.conflict("stale-version", "The loan was changed; reload it");
        }
    }

    private static void requireVersion(Loan l, Integer version) {
        if (version != null && version != l.version()) {
            throw ApiException.conflict("stale-version", "The loan was changed; reload it");
        }
    }

    private static void requireStatus(Loan l, String status) {
        if (!status.equals(l.status())) {
            throw ApiException.conflict("invalid-loan-status", "The loan is " + l.status() + ", not " + status);
        }
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private LoanView summary(Loan l) {
        return toView(l, List.of(), List.of());
    }

    private LoanView view(Loan l) {
        return toView(l, store.schedule(l.id()), store.transactions(l.id()));
    }

    private static LoanView toView(Loan l, List<Instalment> schedule, List<Txn> txns) {
        return new LoanView(l.id(), l.employmentId(), l.employeeNo(), l.fullName(), l.legalEntityId(), l.loanNo(),
                l.loanType(), l.principal(), l.outstanding(), l.installmentCount(), l.installmentAmount(),
                l.startMonth(), l.status(), l.componentCode(), l.pausedFrom(), l.pauseReason(), l.note(), l.source(),
                l.workflowInstanceId(), l.disbursedAt(), l.settledAt(), l.version(), schedule, txns);
    }
}
