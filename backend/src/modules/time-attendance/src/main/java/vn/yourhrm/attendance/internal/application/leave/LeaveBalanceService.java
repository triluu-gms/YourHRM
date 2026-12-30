package vn.yourhrm.attendance.internal.application.leave;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.api.LeaveBalances;
import vn.yourhrm.attendance.api.LeaveEncashmentFlagged;
import vn.yourhrm.attendance.api.LeaveSettlements;
import vn.yourhrm.attendance.internal.application.timesheet.LockedDayChangeSink;
import vn.yourhrm.attendance.internal.application.approval.ApprovalCatalogues;
import vn.yourhrm.attendance.internal.domain.leave.LeaveRules;
import vn.yourhrm.attendance.internal.domain.leave.LeaveRules.YearEndSplit;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.attendance.internal.infra.AttOutbox;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.approval.ChangeRequestStore;
import vn.yourhrm.attendance.internal.infra.approval.ChangeRequestStore.ChangeRequest;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.EmploymentFacts;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.LedgerRow;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.NewTxn;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.PolicyData;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.PolicyRow;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.RequestRow;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.TypeRow;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * Leave balances (BR-ATT-058, 060, 067, 068). The balance of an employment × type × leave year is the sum of its ledger
 * rows, never a stored number; PENDING requests reserve days on top (BR-ATT-062). Every movement is a ledger row:
 * <ul>
 *   <li><b>accrual</b> (monthly, or granted up front for the year / prorated), with the ND145 half-month rule and the
 *       seniority steps; idempotent per employment × type × month;</li>
 *   <li><b>year end</b>: carry over up to the policy's maximum with an expiry date; the remainder expires, is encashed
 *       or is flagged by policy; carried days unused at their expiry follow the same policy action (taken days
 *       consume carried days first). Encashed and flagged days are handed to Payroll (ATT-P-06):
 *       {@code att.LeaveEncashmentFlagged}, and encashed days as LEAVE_ENCASH_DAYS of the Attendance Result;</li>
 *   <li><b>adjustments</b> by HR with a mandatory reason; when the legal entity requires an approval
 *       ({@code att.leave_adjust_approval}, ATT-P-11) the adjustment is a request in Core's workflow
 *       ({@code att.BALANCE_ADJUST}) and the ADJUST row is written on the final approval;</li>
 *   <li><b>termination settlement</b>: the year's entitlement prorated to the last working day, the days still owed
 *       (encashed) or taken in advance (to recover), published to Payroll / People through {@link LeaveSettlements}.</li>
 * </ul>
 * Runs process every employment in its own transaction, so one failure does not stop the run. The scheduler that
 * triggers them monthly / yearly is SaaS's (not built yet): they are endpoints for now.
 */
@Service
public class LeaveBalanceService implements LeaveSettlements, LeaveBalances {

    private static final Logger log = LoggerFactory.getLogger(LeaveBalanceService.class);

    public record BalanceView(UUID leaveTypeId, String leaveTypeCode, int leaveYear, BigDecimal opening,
            BigDecimal accrued, BigDecimal carried, BigDecimal taken, BigDecimal adjusted, BigDecimal expired,
            BigDecimal encashed, BigDecimal balance, BigDecimal pending, BigDecimal available, LocalDate yearStart,
            LocalDate yearEnd) {
    }

    public record AdjustInput(UUID leaveTypeId, Integer leaveYear, BigDecimal quantity, String reason) {
    }

    /**
     * @param outcome           ADJUSTED (the row is written) or APPROVAL_REQUESTED (it waits for the workflow)
     * @param row               the ADJUST ledger row when ADJUSTED, else null
     * @param approvalRequestId the {@code att.change_request} when APPROVAL_REQUESTED, else null
     */
    public record AdjustOutcome(String outcome, LedgerRow row, UUID approvalRequestId) {
    }

    public record RunSummary(String run, int employments, int written, int skipped, List<String> flagged,
            Map<UUID, String> failures) {
    }

    private final LeaveStore store;
    private final PunchStore punches;
    private final LeaveEntitlements entitlements;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final BusinessClock clock;
    private final TransactionTemplate perEmployment;
    private final AttOutbox outbox;
    private final ObjectProvider<LockedDayChangeSink> closedDaySinks;
    private final ChangeRequestStore changeRequests;
    private final ApprovalCatalogues approvals;
    private final WorkflowService workflow;

    public LeaveBalanceService(LeaveStore store, PunchStore punches, LeaveEntitlements entitlements,
            AuthorizationService authz, AuditLog audit, BusinessClock clock,
            @Qualifier(AttDb.TX) PlatformTransactionManager attTm, AttOutbox outbox,
            ObjectProvider<LockedDayChangeSink> closedDaySinks, ChangeRequestStore changeRequests,
            ApprovalCatalogues approvals, WorkflowService workflow) {
        this.outbox = outbox;
        this.closedDaySinks = closedDaySinks;
        this.store = store;
        this.punches = punches;
        this.entitlements = entitlements;
        this.authz = authz;
        this.audit = audit;
        this.clock = clock;
        this.perEmployment = new TransactionTemplate(attTm);
        this.perEmployment.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.changeRequests = changeRequests;
        this.approvals = approvals;
        this.workflow = workflow;
    }

    // ------------------------------------------------------------------------------------------- balances

    /** Balance of the leave year minus the days PENDING requests of the type reserve in it (except one request). */
    public BigDecimal available(UUID employmentId, UUID leaveTypeId, int leaveYear, int startMonth, UUID exceptId) {
        return store.balance(employmentId, leaveTypeId, leaveYear).subtract(pending(employmentId, leaveTypeId,
                leaveYear, startMonth, exceptId));
    }

    private BigDecimal pending(UUID employmentId, UUID leaveTypeId, int leaveYear, int startMonth, UUID exceptId) {
        return store.pending(employmentId, leaveTypeId, exceptId).stream()
                .filter(r -> LeaveRules.leaveYearOf(r.startDate(), startMonth) == leaveYear)
                .map(RequestRow::durationDays).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Balances of the balance-tracked types of the employment for the leave year containing {@code asOf}. */
    @AttTransactional(readOnly = true)
    public List<BalanceView> balances(UUID employmentId, LocalDate asOf) {
        LocalDate d = asOf == null ? clock.today() : asOf;
        requireEmployee(AttendancePermissions.LEAVE_BALANCE_VIEW, employmentId, d);
        return balancesOf(employmentId, d);
    }

    /**
     * {@link #balances} without the permission check: for callers that checked access themselves (ESS: the caller's
     * own employment, BR-ATT-080).
     */
    @AttTransactional(readOnly = true)
    public List<BalanceView> balancesOf(UUID employmentId, LocalDate asOf) {
        LocalDate d = asOf == null ? clock.today() : asOf;
        EmploymentFacts facts = store.employment(employmentId, d)
                .orElseThrow(() -> ApiException.notFound("Employment", employmentId));
        List<BalanceView> out = new ArrayList<>();
        for (TypeRow t : store.types()) {
            if (!t.data().tracksBalance() || !"ACTIVE".equals(t.data().status())) {
                continue;
            }
            int sm = startMonth(t, facts, d);
            int year = LeaveRules.leaveYearOf(d, sm);
            out.add(view(employmentId, t, year, sm));
        }
        return out;
    }

    /** {@inheritDoc} In-process API (no permission check); the ledger balances of {@link #balancesOf}. */
    @Override
    @AttTransactional(readOnly = true)
    public List<LeaveBalances.Balance> ledgerBalances(UUID employmentId, LocalDate asOf) {
        LocalDate d = asOf == null ? clock.today() : asOf;
        List<LeaveBalances.Balance> out = new ArrayList<>();
        for (BalanceView v : balancesOf(employmentId, d)) {
            TypeRow t = store.type(v.leaveTypeId()).orElse(null);
            out.add(new LeaveBalances.Balance(v.leaveTypeId(), v.leaveTypeCode(),
                    t == null ? null : t.data().nameVi(), t == null ? null : t.data().nameEn(), v.leaveYear(),
                    v.balance(), v.pending(), v.available()));
        }
        return out;
    }

    private BalanceView view(UUID employmentId, TypeRow t, int year, int sm) {
        Map<String, BigDecimal> s = store.sums(employmentId, t.id(), year);
        BigDecimal balance = s.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal pending = pending(employmentId, t.id(), year, sm, null);
        return new BalanceView(t.id(), t.data().code(), year, z(s.get("OPENING")), z(s.get("ACCRUE")),
                z(s.get("CARRY")), z(s.get("TAKE")).add(z(s.get("CANCEL"))).negate(), z(s.get("ADJUST")),
                z(s.get("EXPIRE")).negate(), z(s.get("ENCASH")).negate(), balance, pending,
                balance.subtract(pending), LeaveRules.yearStart(year, sm), LeaveRules.yearEnd(year, sm));
    }

    @AttTransactional(readOnly = true)
    public List<LedgerRow> ledger(UUID employmentId, UUID leaveTypeId, Integer leaveYear) {
        requireEmployee(AttendancePermissions.LEAVE_BALANCE_VIEW, employmentId, clock.today());
        return store.ledger(employmentId, leaveTypeId, leaveYear);
    }

    /** A manual movement with a mandatory reason (BR-ATT-068), written at once (no approval). */
    @AttTransactional
    public LedgerRow adjust(UUID employmentId, AdjustInput in) {
        Adjustment a = checkAdjust(employmentId, in);
        return writeAdjust(a);
    }

    /**
     * A manual movement with a mandatory reason (BR-ATT-068): written at once, or, when the legal entity requires an
     * approval ({@code att.leave_adjust_approval}, ATT-P-11), filed as an {@code att.BALANCE_ADJUST} request whose
     * ADJUST row is written on the final approval ({@link #applyAdjustOutcome}).
     */
    @AttTransactional
    public AdjustOutcome adjustOrRequest(UUID employmentId, AdjustInput in) {
        Adjustment a = checkAdjust(employmentId, in);
        if (!approvals.required(ApprovalCatalogues.SETTING_ADJUST_APPROVAL, a.legalEntityId())) {
            return new AdjustOutcome("ADJUSTED", writeAdjust(a), null);
        }
        UUID requestId = changeRequests.insertAdjust(employmentId, a.legalEntityId(), a.orgUnitId(), a.type().id(),
                a.year(), a.quantity(), a.reason());
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("leaveType", a.type().data().code());
        summary.put("leaveYear", a.year());
        summary.put("quantity", a.quantity());
        summary.put("reason", a.reason());
        var started = workflow.start(new StartRequest(ApprovalCatalogues.PROCESS_BALANCE_ADJUST,
                ApprovalCatalogues.SUBJECT_CHANGE_REQUEST, requestId, 0, "att-balance-adjust-" + requestId, null,
                punches.personOf(employmentId).orElse(null), a.legalEntityId(), a.orgUnitId(), null, null, summary,
                Map.of("leaveType", a.type().data().code(), "quantity", a.quantity()), Map.of()));
        changeRequests.setWorkflow(requestId, started.instanceId());
        audit.record(new BusinessAction("ADJUST_APPROVAL_REQUEST", "att", "leave_balance", employmentId,
                a.legalEntityId(), Map.of("leaveType", a.type().data().code(), "leaveYear", String.valueOf(a.year()),
                        "quantity", a.quantity().toPlainString(), "changeRequestId", requestId.toString())));
        if ("APPROVED".equals(started.status())) { // every step skipped
            applyAdjustOutcome(requestId, "APPROVED", null);
            ChangeRequest r = changeRequests.find(requestId).orElseThrow();
            if ("APPLIED".equals(r.status())) {
                return new AdjustOutcome("ADJUSTED", store.ledger(employmentId, a.type().id(), a.year()).getLast(),
                        requestId);
            }
        }
        return new AdjustOutcome("APPROVAL_REQUESTED", null, requestId);
    }

    /**
     * The final outcome of an {@code att.BALANCE_ADJUST} approval (workflow listener; idempotent). APPROVED writes the
     * ADJUST row requested (no new permission check: the approval is the authority); a leave type that no longer
     * tracks a balance or an employment that left T&amp;A's projection is NOT_APPLIED.
     */
    @AttTransactional
    public Map<String, Object> applyAdjustOutcome(UUID requestId, String outcome, UUID decidedBy) {
        ChangeRequest r = changeRequests.find(requestId)
                .orElseThrow(() -> ApiException.notFound("Change request", requestId));
        if (!"PENDING".equals(r.status()) || !ChangeRequestStore.BALANCE_ADJUST.equals(r.requestType())) {
            return Map.of("status", r.status());
        }
        if (!"APPROVED".equals(outcome)) {
            String status = "REJECTED".equals(outcome) ? "REJECTED" : "CANCELLED";
            changeRequests.decide(r.id(), status, decidedBy, null, null);
            return Map.of("status", status);
        }
        Optional<TypeRow> type = store.type(r.leaveTypeId()).filter(x -> x.data().tracksBalance());
        LocalDate today = clock.today();
        Optional<PunchStore.Placement> where = punches.placement(r.employmentId(), today);
        if (type.isEmpty() || where.isEmpty() || store.employment(r.employmentId(), today).isEmpty()) {
            String why = type.isEmpty() ? "leave-type-not-tracked" : "employment-unknown";
            changeRequests.decide(r.id(), "NOT_APPLIED", decidedBy, why, null);
            return Map.of("status", "NOT_APPLIED", "reason", why);
        }
        LedgerRow row = writeAdjust(new Adjustment(r.employmentId(), where.get().legalEntityId(),
                where.get().orgUnitId(), type.get(), r.leaveYear(), r.quantity(), r.reason()));
        changeRequests.decide(r.id(), "APPLIED", decidedBy, "ADJUSTED", row.id());
        return Map.of("status", "APPLIED", "ledgerTxnId", row.id().toString());
    }

    /** A validated adjustment (BR-ATT-068). */
    private record Adjustment(UUID employmentId, UUID legalEntityId, UUID orgUnitId, TypeRow type, int year,
            BigDecimal quantity, String reason) {
    }

    private Adjustment checkAdjust(UUID employmentId, AdjustInput in) {
        String reason = LeaveInputs.text(in.reason());
        if (reason == null) {
            throw invalid("reason-required", "A reason is required for a balance adjustment (BR-ATT-068)");
        }
        if (in.quantity() == null || in.quantity().signum() == 0 || in.quantity().scale() > 2
                && in.quantity().stripTrailingZeros().scale() > 2) {
            throw invalid("invalid-quantity", "The quantity is a non-zero number of days (2 decimals)");
        }
        TypeRow t = store.type(in.leaveTypeId()).filter(x -> x.data().tracksBalance())
                .orElseThrow(() -> invalid("unknown-leave-type", "The leave type does not track a balance"));
        LocalDate today = clock.today();
        var where = requireEmployee(AttendancePermissions.LEAVE_BALANCE_ADJUST, employmentId, today);
        EmploymentFacts facts = store.employment(employmentId, today)
                .orElseThrow(() -> ApiException.notFound("Employment", employmentId));
        int year = in.leaveYear() != null ? in.leaveYear() : LeaveRules.leaveYearOf(today, startMonth(t, facts, today));
        return new Adjustment(employmentId, where.legalEntityId(), where.orgUnitId(), t, year, in.quantity(), reason);
    }

    private LedgerRow writeAdjust(Adjustment a) {
        TypeRow t = a.type();
        store.insertTxn(new NewTxn(a.employmentId(), a.legalEntityId(), a.orgUnitId(), t.id(), t.data().code(),
                a.year(), "ADJUST", a.quantity(), clock.today(), null, null, null, "ADMIN", null, a.reason(), null,
                "APP"));
        audit.record(new BusinessAction("ADJUST", "att", "leave_balance", a.employmentId(), a.legalEntityId(),
                Map.of("leaveType", t.data().code(), "leaveYear", String.valueOf(a.year()), "quantity",
                        a.quantity().toPlainString())));
        List<LedgerRow> rows = store.ledger(a.employmentId(), t.id(), a.year());
        return rows.getLast();
    }

    // ---------------------------------------------------------------------------------------------- accrual

    /**
     * Accrual of {@code month} (BR-ATT-058): MONTHLY policies accrue the month when it earns leave (the month must be
     * over); ANNUAL_FRONT / PRORATA grant the year's (prorated) entitlement in the first month of the leave year or
     * of the employment. Idempotent per employment × type × month.
     */
    public RunSummary runAccrual(UUID legalEntityId, YearMonth month) {
        requireRunScope(legalEntityId);
        return accrualRun(legalEntityId, month);
    }

    /**
     * {@link #runAccrual} for every legal entity of the current tenant, without a user permission check: the T&amp;A
     * nightly job (system actor) only.
     */
    public RunSummary systemAccrual(YearMonth month) {
        return accrualRun(null, month);
    }

    /** {@link #systemAccrual(YearMonth)} for one legal entity (the nightly job, where T&amp;A is entitled). */
    public RunSummary systemAccrual(YearMonth month, UUID legalEntityId) {
        return accrualRun(legalEntityId, month);
    }

    private RunSummary accrualRun(UUID legalEntityId, YearMonth month) {
        if (month == null || month.isAfter(YearMonth.from(clock.today()))) {
            throw invalid("invalid-month", "Give a month that has started");
        }
        boolean monthOver = month.atEndOfMonth().isBefore(clock.today());
        List<UUID> emps = perEmployment.execute(s -> store.employments(legalEntityId, month.atDay(1),
                month.atEndOfMonth()));
        int[] written = {0};
        int[] skipped = {0};
        Map<UUID, String> failures = new LinkedHashMap<>();
        for (UUID e : emps) {
            each(e, failures, id -> {
                for (TypeRow t : store.types()) {
                    if (!t.data().tracksBalance() || !"ACTIVE".equals(t.data().status())) {
                        continue;
                    }
                    if (accrue(id, t, month, monthOver)) {
                        written[0]++;
                    } else {
                        skipped[0]++;
                    }
                }
            });
        }
        return new RunSummary("ACCRUAL " + month, emps.size(), written[0], skipped[0], List.of(), failures);
    }

    private boolean accrue(UUID employmentId, TypeRow t, YearMonth month, boolean monthOver) {
        AccrualDue d = due(employmentId, t, month, monthOver).orElse(null);
        if (d == null || d.amount().signum() <= 0) {
            return false;
        }
        var where = punches.placement(employmentId, d.ref()).orElse(null);
        return store.insertTxn(new NewTxn(employmentId, d.facts().legalEntityId(),
                where == null ? null : where.orgUnitId(), t.id(), t.data().code(), d.year(), "ACCRUE", d.amount(),
                d.ref(), month.atDay(1), null, null, "ACCRUAL_RUN", null, null, null, "SYSTEM"));
    }

    /**
     * What the accrual of {@code month} is with today's facts.
     *
     * @param ref the date the accrual is booked on (the month end, or the last working day in that month)
     */
    private record AccrualDue(EmploymentFacts facts, int year, LocalDate ref, BigDecimal amount) {
    }

    /**
     * The accrual of {@code month} with today's facts: empty when the month accrues nothing under the type (no
     * employment or policy, before the leave year's counting start, a month still running, or not the month of an
     * up-front grant); otherwise the amount, which is zero for a MONTHLY month that earns no leave.
     */
    private Optional<AccrualDue> due(UUID employmentId, TypeRow t, YearMonth month, boolean monthOver) {
        LocalDate monthEnd = month.atEndOfMonth();
        EmploymentFacts f = store.employment(employmentId, monthEnd).orElse(null);
        if (f == null) {
            return Optional.empty();
        }
        LocalDate ref = f.lastDay() != null && f.lastDay().isBefore(monthEnd) ? f.lastDay() : monthEnd;
        PolicyData p = policy(t, f, ref).orElse(null);
        if (p == null || "NONE".equals(p.accrualMethod())) {
            return Optional.empty();
        }
        int sm = p.leaveYearStartMonth();
        int year = LeaveRules.leaveYearOf(month.atDay(1), sm);
        LocalDate ys = LeaveRules.yearStart(year, sm);
        LocalDate ye = LeaveRules.yearEnd(year, sm);
        Optional<LedgerRow> opening = store.opening(employmentId, t.id(), year);
        LocalDate countFrom = opening.map(o -> o.txnDate().withDayOfMonth(1)).filter(d -> d.isAfter(ys)).orElse(ys);
        if (month.atDay(1).isBefore(countFrom)) {
            return Optional.empty();
        }
        BigDecimal amount;
        if ("MONTHLY".equals(p.accrualMethod())) {
            if (!monthOver) {
                return Optional.empty();
            }
            if (!entitlements.counts(f, p.prorationRule(), ys, month)) {
                return Optional.of(new AccrualDue(f, year, ref, BigDecimal.ZERO));
            }
            int k = entitlements.countedMonths(f, p.prorationRule(), ys, countFrom, monthEnd);
            amount = LeaveRules.monthlyStep(entitlements.annual(t, p, f, ref), k);
        } else {
            // up-front grant: in the first month of the leave year, or of the employment within it
            LocalDate firstEmployed = f.hireDate().isAfter(countFrom) ? f.hireDate() : countFrom;
            if (!YearMonth.from(firstEmployed).equals(month) || opening.isPresent()) {
                return Optional.empty();
            }
            LocalDate until = "PRORATA".equals(p.accrualMethod()) && f.lastDay() != null && f.lastDay().isBefore(ye)
                    ? f.lastDay() : ye;
            int months = entitlements.countedMonths(f, p.prorationRule(), ys, firstEmployed, until);
            amount = LeaveRules.share(entitlements.annual(t, p, f, firstEmployed), months);
        }
        return Optional.of(new AccrualDue(f, year, ref, amount.signum() < 0 ? BigDecimal.ZERO : amount));
    }

    // ---------------------------------------------------------------------------------- accrual recompute

    /** {@code ref_type} of the ADJUST rows that correct an accrual already booked ({@link #recomputeAccrual}). */
    static final String REF_ACCRUAL_RECALC = "ACCRUAL_RECALC";

    /**
     * Recomputes the accrual already booked for the months of the leave years touching {@code [from, to]} (to null =
     * today) after a fact behind it changed for past months: a contract suspension arrived, was shortened or ended
     * (ATT-039, Q12; BRD review 2026-12-07 §3.3). [verify-legal] Days of a suspension do not count towards the leave
     * entitlement (assumption of Q12 in the BRD review 2026-12-07, not confirmed law: to be confirmed by the VN labour
     * consultant), so a month may stop earning leave and the steps of the later months move.
     *
     * <p>The ledger is append-only: a difference between what the month's accrual is now and what is booked for it
     * (its ACCRUE row plus earlier corrections) is written as an ADJUST row ({@value #REF_ACCRUAL_RECALC}, with the
     * month in {@code accrual_month} and a reason), never by changing the ACCRUE row. As for daily processing, a month
     * whose booking date lies in a CLOSED or LOCKED attendance period is never changed in place: its correction is
     * dated today, i.e. it lands in the current open period as an adjustment entry (BR-ATT-071, BR-ATT-079). Only
     * months the accrual run has already reached are recomputed (a booking exists for the month or a later one of the
     * same leave year); the following runs accrue the next months with the new facts. Idempotent.
     *
     * <p>System call (no user check): the trigger is People's suspension event, applied by T&amp;A's projection.
     *
     * @return the number of ADJUST rows written
     */
    public int recomputeAccrual(UUID employmentId, LocalDate from, LocalDate to) {
        LocalDate today = clock.today();
        LocalDate end = to == null || to.isAfter(today) ? today : to;
        if (from == null || from.isAfter(end)) {
            return 0;
        }
        Integer written = perEmployment.execute(s -> {
            int n = 0;
            for (TypeRow t : store.types()) {
                if (t.data().tracksBalance() && "ACTIVE".equals(t.data().status())) {
                    n += recompute(employmentId, t, from, end, today);
                }
            }
            return n;
        });
        return written == null ? 0 : written;
    }

    private int recompute(UUID employmentId, TypeRow t, LocalDate from, LocalDate to, LocalDate today) {
        EmploymentFacts f = store.employment(employmentId, from).or(() -> store.employment(employmentId, to))
                .orElse(null);
        if (f == null) {
            return 0;
        }
        int sm = startMonth(t, f, from);
        int firstYear = LeaveRules.leaveYearOf(from, sm);
        int lastYear = LeaveRules.leaveYearOf(to, sm);
        YearMonth lastOver = YearMonth.from(today).minusMonths(1);
        int written = 0;
        for (int year = firstYear; year <= lastYear; year++) {
            Optional<LocalDate> lastBooked = store.lastAccrualMonth(employmentId, t.id(), year);
            if (lastBooked.isEmpty()) {
                continue; // the accrual run has not reached this leave year: it accrues with the new facts
            }
            YearMonth stop = YearMonth.from(lastBooked.get()).isBefore(lastOver)
                    ? YearMonth.from(lastBooked.get()) : lastOver;
            for (YearMonth m = YearMonth.from(LeaveRules.yearStart(year, sm)); !m.isAfter(stop); m = m.plusMonths(1)) {
                AccrualDue d = due(employmentId, t, m, true).orElse(null);
                if (d == null || d.year() != year) {
                    continue;
                }
                BigDecimal booked = store.accrualBooked(employmentId, t.id(), m.atDay(1));
                BigDecimal delta = d.amount().subtract(booked);
                if (delta.signum() == 0) {
                    continue;
                }
                // never change a month of a CLOSED / LOCKED period in place: the correction goes to today. Any
                // timesheet day of the month counts (its last day may be a rest day without a timesheet row).
                boolean frozen = store.anyClosedPeriodIn(employmentId, m.atDay(1), d.ref());
                LocalDate date = frozen ? today : d.ref();
                var where = punches.placement(employmentId, date).orElse(null);
                String reason = "Accrual of " + m + " recomputed after a contract suspension change: "
                        + booked.stripTrailingZeros().toPlainString() + " -> "
                        + d.amount().stripTrailingZeros().toPlainString() + " [verify-legal]";
                store.insertTxn(new NewTxn(employmentId, d.facts().legalEntityId(),
                        where == null ? null : where.orgUnitId(), t.id(), t.data().code(), year, "ADJUST", delta,
                        date, m.atDay(1), null, null, REF_ACCRUAL_RECALC, null, reason, null, "SYSTEM"));
                audit.record(new BusinessAction("ACCRUAL_RECOMPUTE", "att", "leave_balance", employmentId,
                        d.facts().legalEntityId(), Map.of("leaveType", t.data().code(), "leaveYear",
                                String.valueOf(year), "month", m.toString(), "quantity", delta.toPlainString(),
                                "date", date.toString(), "frozenPeriod", String.valueOf(frozen))));
                written++;
            }
        }
        return written;
    }

    // --------------------------------------------------------------------------------------------- year end

    /**
     * Year end of leave year {@code year} (BR-ATT-060): per employment and balance-tracked type, the balance is carried
     * to the next year up to the policy's maximum (with its expiry date; a negative balance is carried as debt) and the
     * remainder expires, is encashed or is flagged. The leave year must be over; idempotent.
     */
    public RunSummary runYearEnd(UUID legalEntityId, int year) {
        requireRunScope(legalEntityId);
        return yearEndRun(legalEntityId, year);
    }

    /** {@link #runYearEnd} for the whole tenant without a permission check (nightly job only). */
    public RunSummary systemYearEnd(int year) {
        return yearEndRun(null, year);
    }

    /** {@link #systemYearEnd(int)} for one legal entity (the nightly job, where T&amp;A is entitled). */
    public RunSummary systemYearEnd(int year, UUID legalEntityId) {
        return yearEndRun(legalEntityId, year);
    }

    private RunSummary yearEndRun(UUID legalEntityId, int year) {
        LocalDate today = clock.today();
        int written = 0;
        int skipped = 0;
        int employments = 0;
        List<String> flagged = new ArrayList<>();
        Map<UUID, String> failures = new LinkedHashMap<>();
        List<TypeRow> types = perEmployment.execute(s -> store.types());
        for (TypeRow t : types) {
            if (!t.data().tracksBalance()) {
                continue;
            }
            List<UUID> emps = perEmployment.execute(s -> store.employmentsWithLedger(t.id(), year, legalEntityId));
            employments += emps.size();
            for (UUID e : emps) {
                int[] w = {0};
                each(e, failures, id -> w[0] += yearEnd(id, t, year, today, flagged));
                if (w[0] > 0) {
                    written += w[0];
                } else {
                    skipped++;
                }
            }
        }
        return new RunSummary("YEAR_END " + year, employments, written, skipped, flagged, failures);
    }

    private int yearEnd(UUID employmentId, TypeRow t, int year, LocalDate today, List<String> flagged) {
        EmploymentFacts f = store.employment(employmentId, today).orElse(null);
        if (f == null) {
            return 0;
        }
        int sm0 = startMonth(t, f, LeaveRules.yearEnd(year, 1));
        LocalDate ye = LeaveRules.yearEnd(year, sm0);
        PolicyData p = policy(t, f, ye).orElse(null);
        int sm = p == null ? 1 : p.leaveYearStartMonth();
        ye = LeaveRules.yearEnd(year, sm);
        if (!ye.isBefore(today) || store.yearEndDone(employmentId, t.id(), year)) {
            return 0;
        }
        BigDecimal balance = store.balance(employmentId, t.id(), year);
        YearEndSplit split = LeaveRules.yearEnd(balance, p == null ? null : p.carryOverMaxDays());
        LocalDate nextStart = LeaveRules.yearStart(year + 1, sm);
        int n = 0;
        if (split.carried().signum() != 0) {
            LocalDate expires = split.carried().signum() > 0 && p != null && p.carryOverExpiryMonths() != null
                    && p.carryOverExpiryMonths() > 0 ? nextStart.plusMonths(p.carryOverExpiryMonths()) : null;
            store.insertTxn(txn(f, t, year, "CARRY", split.carried().negate(), ye, null, "CARRY_RUN", null,
                    "Carried to " + (year + 1)));
            // the incoming row has its own ref type: CARRY_RUN marks the year whose end was processed
            store.insertTxn(txn(f, t, year + 1, "CARRY", split.carried(), nextStart, expires, "CARRY_IN", null,
                    "Carried from " + year));
            n += 2;
        }
        if (split.remainder().signum() > 0) {
            String action = p == null ? "FORFEIT" : p.expiryAction();
            switch (action) {
                case "ENCASH" -> {
                    n += handOver(f, t, year, "YEAR_END", "ENCASH", split.remainder(), ye, "CARRY_RUN", null,
                            "Unused days above the carry-over maximum, paid out (ATT-P-06)");
                }
                case "FLAG" -> {
                    n += handOver(f, t, year, "YEAR_END", "FLAG", split.remainder(), ye, "CARRY_RUN", null,
                            "Unused days above the carry-over maximum, flagged for payout (ATT-P-06)");
                    flagged.add(employmentId + " " + t.data().code() + " " + year + ": "
                            + split.remainder() + " days above the carry-over maximum");
                }
                default -> {
                    store.insertTxn(txn(f, t, year, "EXPIRE", split.remainder().negate(), ye, null, "CARRY_RUN", null,
                            "Unused days above the carry-over maximum, forfeited"));
                    n++;
                }
            }
        }
        return n;
    }

    /**
     * Expires carried days still unused at their expiry date (BR-ATT-060), up to {@code asOf}: days taken in the new
     * year before the expiry consume the carried days first. Idempotent per carry row.
     */
    public RunSummary expireCarried(UUID legalEntityId, LocalDate asOf) {
        requireRunScope(legalEntityId);
        return expiryRun(legalEntityId, asOf);
    }

    /** {@link #expireCarried} for the whole tenant without a permission check (nightly job only). */
    public RunSummary systemExpireCarried(LocalDate asOf) {
        return expiryRun(null, asOf);
    }

    /** {@link #systemExpireCarried(LocalDate)} for one legal entity (the nightly job, where T&amp;A is entitled). */
    public RunSummary systemExpireCarried(LocalDate asOf, UUID legalEntityId) {
        return expiryRun(legalEntityId, asOf);
    }

    private RunSummary expiryRun(UUID legalEntityId, LocalDate asOf) {
        LocalDate d = asOf == null || asOf.isAfter(clock.today()) ? clock.today() : asOf;
        List<LedgerRow> rows = perEmployment.execute(s -> store.carriesToExpire(d, legalEntityId));
        int[] written = {0};
        List<String> flagged = new ArrayList<>();
        Map<UUID, String> failures = new LinkedHashMap<>();
        for (LedgerRow c : rows) {
            each(c.employmentId(), failures, id -> {
                BigDecimal taken = store.takenBefore(id, c.leaveTypeId(), c.leaveYear(), c.expiresOn());
                BigDecimal rest = LeaveRules.carriedToExpire(c.quantity(), taken);
                if (rest.signum() > 0) {
                    EmploymentFacts f = store.employment(id, c.expiresOn()).orElseThrow();
                    TypeRow t = store.type(c.leaveTypeId()).orElseThrow();
                    // the expiry action of the policy in force at the expiry (ATT-P-06), FORFEIT without a policy
                    String action = policy(t, f, c.expiresOn()).map(PolicyData::expiryAction).orElse("FORFEIT");
                    String why = "Carried days not taken by " + c.expiresOn();
                    switch (action) {
                        case "ENCASH" -> written[0] += handOver(f, t, c.leaveYear(), "CARRY_EXPIRY", "ENCASH", rest,
                                c.expiresOn(), "CARRY_EXPIRY", c.id(), why + ", paid out (ATT-P-06)");
                        case "FLAG" -> {
                            written[0] += handOver(f, t, c.leaveYear(), "CARRY_EXPIRY", "FLAG", rest, c.expiresOn(),
                                    "CARRY_EXPIRY", c.id(), why + ", flagged for payout (ATT-P-06)");
                            flagged.add(id + " " + t.data().code() + " " + c.leaveYear() + ": " + rest
                                    + " carried days expired on " + c.expiresOn());
                        }
                        default -> {
                            if (store.insertTxn(txn(f, t, c.leaveYear(), "EXPIRE", rest.negate(), c.expiresOn(),
                                    null, "CARRY_EXPIRY", c.id(), why))) {
                                written[0]++;
                            }
                        }
                    }
                }
            });
        }
        return new RunSummary("CARRY_EXPIRY " + d, rows.size(), written[0], rows.size() - written[0], flagged,
                failures);
    }

    /**
     * Hands leftover days to Payroll (ATT-P-06): ENCASH writes the ENCASH ledger row (the days then travel as
     * LEAVE_ENCASH_DAYS in the Attendance Result of the period covering {@code date}); FLAG writes a zero-quantity
     * ADJUST marker (the days stay on the balance for a decision; the marker makes the run idempotent). Both publish
     * {@code att.LeaveEncashmentFlagged} in the same transaction. When the period covering {@code date} is already
     * CLOSED / LOCKED, an ENCASH records a retro request so the next close carries it as a delta (BR-ATT-071).
     *
     * @return the number of ledger rows written (0 when an idempotency index refused it)
     */
    private int handOver(EmploymentFacts f, TypeRow t, int year, String run, String outcome, BigDecimal days,
            LocalDate date, String refType, UUID refId, String reason) {
        boolean encash = "ENCASH".equals(outcome);
        Optional<UUID> id = store.insertTxnId(txn(f, t, year, encash ? "ENCASH" : "ADJUST",
                encash ? days.negate() : BigDecimal.ZERO, date, null, refType, refId, reason));
        if (id.isEmpty()) {
            return 0;
        }
        boolean retro = false;
        if (encash) {
            Optional<UUID> closed = store.closedPeriodOf(f.employmentId(), date);
            if (closed.isPresent()) {
                retro = true;
                closedDaySinks.orderedStream().forEach(s -> s.lockedDayChanged(f.employmentId(), closed.get(), date));
            }
        }
        outbox.publish(new LeaveEncashmentFlagged(TenantContext.current().tenantId(), f.legalEntityId(),
                f.employmentId(), t.id(), t.data().code(), year, run, outcome, days, date, id.get(), retro));
        audit.record(new BusinessAction(encash ? "LEAVE_ENCASH" : "LEAVE_FLAG", "att", "leave_balance",
                f.employmentId(), f.legalEntityId(), Map.of("leaveType", t.data().code(), "leaveYear",
                        String.valueOf(year), "run", run, "days", days.toPlainString(), "date", date.toString())));
        return 1;
    }

    // ------------------------------------------------------------------------------------------- settlement

    /** {@inheritDoc} In-process API (no permission check). */
    @Override
    @AttTransactional(readOnly = true)
    public Settlement settlement(UUID employmentId) {
        return compute(employmentId);
    }

    /** The settlement for an HR user in scope. */
    @AttTransactional(readOnly = true)
    public Settlement settlementInScope(UUID employmentId) {
        requireEmployee(AttendancePermissions.LEAVE_BALANCE_VIEW, employmentId, clock.today());
        return compute(employmentId);
    }

    /**
     * Writes the settlement (BR-ATT-067): the proration difference as an ADJUST row and the days owed as ENCASH, both
     * referring to TERMINATION; days taken in advance stay as a negative balance for Payroll to recover. Needs the last
     * working day; idempotent per leave type and year.
     */
    @AttTransactional
    public Settlement finalise(UUID employmentId) {
        LocalDate today = clock.today();
        requireEmployee(AttendancePermissions.LEAVE_BALANCE_ADJUST, employmentId, today);
        EmploymentFacts f = store.employment(employmentId, today)
                .orElseThrow(() -> ApiException.notFound("Employment", employmentId));
        if (f.lastDay() == null) {
            throw ApiException.conflict("no-last-working-day", "The employment has no last working day yet");
        }
        Settlement s = compute(employmentId);
        for (Line l : s.lines()) {
            if (l.finalised()) {
                continue;
            }
            TypeRow t = store.type(l.leaveTypeId()).orElseThrow();
            BigDecimal delta = prorationDelta(f, t, l.leaveYear());
            store.insertTxn(txn(f, t, l.leaveYear(), "ADJUST", delta, f.lastDay(), null, "TERMINATION", null,
                    "Termination settlement: entitlement prorated to " + f.lastDay() + " (BR-ATT-067)"));
            if (l.remaining().signum() > 0) {
                store.insertTxn(txn(f, t, l.leaveYear(), "ENCASH", l.remaining().negate(), f.lastDay(), null,
                        "TERMINATION", null, "Unused days paid out on termination"));
            }
        }
        audit.record(new BusinessAction("SETTLE", "att", "leave_balance", employmentId, f.legalEntityId(),
                Map.of("lastWorkingDate", f.lastDay().toString())));
        return compute(employmentId);
    }

    private Settlement compute(UUID employmentId) {
        LocalDate today = clock.today();
        EmploymentFacts f = store.employment(employmentId, today)
                .orElseThrow(() -> ApiException.notFound("Employment", employmentId));
        LocalDate last = f.lastDay() != null ? f.lastDay() : today;
        List<Line> lines = new ArrayList<>();
        for (TypeRow t : store.types()) {
            if (!t.data().tracksBalance()) {
                continue;
            }
            int sm = startMonth(t, f, last);
            int year = LeaveRules.leaveYearOf(last, sm);
            Map<String, BigDecimal> sums = store.sums(employmentId, t.id(), year);
            if (sums.isEmpty() && policy(t, f, last).map(p -> "NONE".equals(p.accrualMethod())).orElse(true)) {
                continue;
            }
            boolean finalised = store.hasRef(employmentId, t.id(), year, "TERMINATION");
            BigDecimal total = sums.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            // after finalisation the termination ENCASH row zeroed the owed days: report what was settled. Days paid
            // out earlier by a carry-expiry run (ATT-P-06) are not part of it: they went to Payroll in their period.
            BigDecimal remaining = finalised
                    ? total.subtract(store.sumOf(employmentId, t.id(), year, "ENCASH", "TERMINATION"))
                    : total.add(prorationDelta(f, t, year));
            BigDecimal taken = z(sums.get("TAKE")).add(z(sums.get("CANCEL"))).negate();
            lines.add(new Line(t.id(), t.data().code(), year, remaining.add(taken), taken, remaining, finalised));
        }
        return new Settlement(employmentId, f.lastDay(), lines);
    }

    /** Entitlement prorated to the last day minus what was accrued in the year (0 without an accrual policy). */
    private BigDecimal prorationDelta(EmploymentFacts f, TypeRow t, int year) {
        LocalDate last = f.lastDay() != null ? f.lastDay() : clock.today();
        PolicyData p = policy(t, f, last).orElse(null);
        if (p == null || "NONE".equals(p.accrualMethod())) {
            return BigDecimal.ZERO;
        }
        LocalDate ys = LeaveRules.yearStart(year, p.leaveYearStartMonth());
        LocalDate countFrom = store.opening(f.employmentId(), t.id(), year)
                .map(o -> o.txnDate().withDayOfMonth(1)).filter(d -> d.isAfter(ys)).orElse(ys);
        LocalDate from = f.hireDate().isAfter(countFrom) ? f.hireDate() : countFrom;
        if (last.isBefore(from)) {
            return BigDecimal.ZERO;
        }
        int months = entitlements.countedMonths(f, p.prorationRule(), ys, from, last);
        BigDecimal due = LeaveRules.share(entitlements.annual(t, p, f, last), months);
        // what was accrued: the ACCRUE rows and their corrections after a suspension change (recomputeAccrual)
        return due.subtract(z(store.sums(f.employmentId(), t.id(), year).get("ACCRUE")))
                .subtract(store.accrualRecalculated(f.employmentId(), t.id(), year));
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private NewTxn txn(EmploymentFacts f, TypeRow t, int year, String type, BigDecimal q, LocalDate date,
            LocalDate expires, String refType, UUID refId, String reason) {
        var where = punches.placement(f.employmentId(), date).orElse(null);
        return new NewTxn(f.employmentId(), f.legalEntityId(), where == null ? null : where.orgUnitId(), t.id(),
                t.data().code(), year, type, q, date, null, expires, null, refType, refId, reason, null, "SYSTEM");
    }

    private Optional<PolicyData> policy(TypeRow t, EmploymentFacts f, LocalDate date) {
        return store.policyFor(t.id(), f.legalEntityId(), f.employeeCategoryCode(), date).map(PolicyRow::data);
    }

    private int startMonth(TypeRow t, EmploymentFacts f, LocalDate date) {
        return policy(t, f, date).map(PolicyData::leaveYearStartMonth).orElse(1);
    }

    private void each(UUID employmentId, Map<UUID, String> failures, Consumer<UUID> work) {
        try {
            perEmployment.executeWithoutResult(s -> work.accept(employmentId));
        } catch (ApiException e) {
            failures.put(employmentId, e.code() + ": " + e.getMessage());
        } catch (RuntimeException e) {
            log.warn("Leave run for employment {} failed: {}", employmentId, e.toString());
            failures.put(employmentId, e.getClass().getSimpleName());
        }
    }

    private void requireRunScope(UUID legalEntityId) {
        boolean ok = legalEntityId != null
                ? authz.can(AttendancePermissions.LEAVE_BALANCE_ADJUST, new AuthorizationTarget.LegalEntity(legalEntityId))
                : authz.scopeFor(AttendancePermissions.LEAVE_BALANCE_ADJUST, clock.today()).tenantWide();
        if (!ok) {
            throw new ApiException(HttpStatus.FORBIDDEN, "legal-entity-not-in-scope",
                    legalEntityId == null ? "A run for every legal entity needs tenant-wide scope"
                            : "The legal entity is outside your data scope");
        }
    }

    private PunchStore.Placement requireEmployee(String permission, UUID employmentId, LocalDate date) {
        PunchStore.Placement p = punches.placement(employmentId, date)
                .orElseThrow(() -> ApiException.notFound("Employment", employmentId));
        if (!authz.can(permission, new AuthorizationTarget.Employee(employmentId, p.legalEntityId(), p.orgUnitId(),
                p.locationId()), date)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "employment-not-in-scope",
                    "Employment " + employmentId + " is outside your data scope");
        }
        return p;
    }

    private static BigDecimal z(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    static ApiException invalid(String code, String message) {
        return ApiException.unprocessable(code, message);
    }
}
