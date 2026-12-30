package vn.yourhrm.attendance.internal.application.leave;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AbsenceChanged;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.schedule.EmploymentDaysChanged;
import vn.yourhrm.attendance.internal.domain.leave.LeaveRules;
import vn.yourhrm.attendance.internal.domain.leave.LeaveRules.CountedDay;
import vn.yourhrm.attendance.internal.domain.leave.LeaveRules.PlanDay;
import vn.yourhrm.attendance.internal.infra.AttOutbox;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.leave.LeaveCancellationStore;
import vn.yourhrm.attendance.internal.infra.leave.LeaveCancellationStore.Cancellation;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.LedgerRow;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.NewTxn;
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

/**
 * Cancelling or shortening an APPROVED leave (BR-ATT-066, T&amp;A phase 2). The employee may do it on their own request
 * (SELF scope of {@code att.leave_request.create}) only before the start date; HR in scope of
 * {@code att.leave_request.manage} at any time. A reason is mandatory. Effects, in one transaction:
 * <ul>
 *   <li>the request becomes CANCELLED, or gets its new end date / end part / duration (the overlap constraint then
 *       frees the released days for new requests);</li>
 *   <li>the days no longer taken go back to the balance as CANCEL ledger rows per leave year (balance-tracked types,
 *       BR-ATT-068): what the request still holds is recomputed from the schedule, so a re-run never refunds
 *       twice;</li>
 *   <li>a history row in {@code att.leave_cancellation};</li>
 *   <li>{@code att.AbsenceChanged} (CANCELLED / SHORTENED) for Payroll / People, and daily processing recomputes the
 *       released days after commit. A released day in a LOCKED period is never rewritten: daily processing records a
 *       retro request and the next close carries the delta to Payroll (BR-ATT-071). A released day in a CLOSED (not
 *       locked) period is refused: reopen the period first (invariant 2), or, while Payroll holds it, ask for the
 *       release (BR-ATT-087).</li>
 * </ul>
 */
@Service
public class LeaveCancellationService {

    /** What the change did. */
    public record Outcome(RequestRow request, String action, BigDecimal refundedDays, boolean retro) {
    }

    private final LeaveStore store;
    private final LeaveCancellationStore cancellations;
    private final LeaveEntitlements entitlements;
    private final PunchStore punches;
    private final AttOutbox outbox;
    private final ApplicationEventPublisher events;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final BusinessClock clock;

    public LeaveCancellationService(LeaveStore store, LeaveCancellationStore cancellations,
            LeaveEntitlements entitlements, PunchStore punches, AttOutbox outbox, ApplicationEventPublisher events,
            AuthorizationService authz, AuditLog audit, BusinessClock clock) {
        this.store = store;
        this.cancellations = cancellations;
        this.entitlements = entitlements;
        this.punches = punches;
        this.outbox = outbox;
        this.events = events;
        this.authz = authz;
        this.audit = audit;
        this.clock = clock;
    }

    /** Cancels an approved leave as a whole. */
    @AttTransactional
    public Outcome cancel(UUID requestId, String reason) {
        RequestRow r = approved(requestId);
        String role = actorRole(r);
        String why = requireReason(reason);
        LocalDate oldEnd = r.effectiveEnd();
        boolean retro = checkPeriods(r, r.startDate(), oldEnd);
        TypeRow type = store.type(r.leaveTypeId()).orElseThrow();
        BigDecimal refunded = type.data().tracksBalance() ? refund(r, type, Map.of()) : BigDecimal.ZERO;
        returnToil(r, type, BigDecimal.ZERO, why);
        if (!store.setStatus(r.id(), "APPROVED", "CANCELLED", null, why)) {
            throw ApiException.conflict("not-approved", "The leave is no longer approved");
        }
        cancellations.insert(new Cancellation(null, r.id(), r.employmentId(), r.legalEntityId(), "CANCEL", role, why,
                oldEnd, r.endPart(), null, null, r.durationDays(), BigDecimal.ZERO, refunded, retro, null, null));
        RequestRow after = store.request(r.id()).orElseThrow();
        audit.record(new BusinessAction("CANCEL", "att", "leave_request", r.id(), r.legalEntityId(),
                Map.of("reason", why, "actorRole", role, "refundedDays", refunded.toPlainString(),
                        "retro", String.valueOf(retro))));
        publish(after, type, "CANCELLED", r.startDate(), oldEnd, retro);
        notifyChange(r, role, false, oldEnd, null); // Dev4 ta-p2-r2 (D-ta-dev4-01)
        return new Outcome(after, "CANCEL", refunded, retro);
    }

    /** Shortens an approved day / half-day leave: it now ends on {@code newEnd} ({@code newEndPart}). */
    @AttTransactional
    public Outcome shorten(UUID requestId, LocalDate newEnd, String newEndPart, String reason) {
        RequestRow r = approved(requestId);
        String role = actorRole(r);
        String why = requireReason(reason);
        if ("HOUR".equals(r.requestUnit())) {
            throw invalid("hourly-not-shortened", "An hourly leave is cancelled, not shortened");
        }
        if (r.actualReturnDate() != null) {
            throw invalid("already-returned", "The leave already ended early (maternity return); cancel it instead");
        }
        String part = LeaveInputs.upper(newEndPart) == null ? "FULL" : LeaveInputs.upper(newEndPart);
        if (!LeaveRules.PARTS.contains(part)) {
            throw invalid("invalid-part", "Parts are FULL, AM or PM");
        }
        if (newEnd == null || newEnd.isBefore(r.startDate()) || newEnd.isAfter(r.endDate())) {
            throw invalid("invalid-end", "The new end lies between the start and the current end");
        }
        if (newEnd.equals(r.startDate()) && "PM".equals(r.startPart()) && "AM".equals(part)) {
            throw invalid("invalid-part", "A one-day leave cannot start in the afternoon and end at noon");
        }
        if ("PM".equals(part) && !newEnd.equals(r.startDate())) {
            throw invalid("invalid-part", "A leave ends with a full day or a morning");
        }
        TypeRow type = store.type(r.leaveTypeId()).orElseThrow();
        List<CountedDay> kept = counted(r, type, newEnd, part);
        BigDecimal newDuration = LeaveRules.total(kept);
        if (newDuration.compareTo(r.durationDays()) >= 0) {
            throw invalid("not-shorter", "The new end does not shorten the leave");
        }
        if (newDuration.signum() == 0) {
            throw invalid("nothing-left", "No working day is left; cancel the leave instead");
        }
        boolean retro = checkPeriods(r, newEnd, r.endDate());
        BigDecimal refunded = BigDecimal.ZERO;
        if (type.data().tracksBalance()) {
            Map<Integer, BigDecimal> need = new TreeMap<>();
            int startMonth = startMonth(r, type);
            for (CountedDay d : kept) {
                need.merge(LeaveRules.leaveYearOf(d.date(), startMonth), d.quantity(), BigDecimal::add);
            }
            refunded = refund(r, type, need);
        }
        returnToil(r, type, newDuration, why);
        if (!cancellations.shorten(r.id(), newEnd, part, newDuration)) {
            throw ApiException.conflict("not-approved", "The leave is no longer approved");
        }
        cancellations.insert(new Cancellation(null, r.id(), r.employmentId(), r.legalEntityId(), "SHORTEN", role, why,
                r.endDate(), r.endPart(), newEnd, part, r.durationDays(), newDuration, refunded, retro, null, null));
        RequestRow after = store.request(r.id()).orElseThrow();
        audit.record(new BusinessAction("SHORTEN", "att", "leave_request", r.id(), r.legalEntityId(),
                Map.of("reason", why, "actorRole", role, "oldEnd", r.endDate().toString(), "newEnd",
                        newEnd.toString(), "refundedDays", refunded.toPlainString(), "retro", String.valueOf(retro))));
        publish(after, type, "SHORTENED", r.startDate(), newEnd, retro);
        notifyChange(r, role, true, r.endDate(), newEnd); // Dev4 ta-p2-r2 (D-ta-dev4-01)
        // the released days lie after the new end: recompute them too (the event covers only the leave as it is now)
        events.publishEvent(new EmploymentDaysChanged(TenantContext.current().tenantId(), r.employmentId(), newEnd,
                r.endDate(), "LEAVE_SHORTENED"));
        return new Outcome(after, "SHORTEN", refunded, retro);
    }

    // T&A P2 integration (Dev3 x Dev4, done): a TOIL leave draws att.toil_ledger, not the leave ledger; give the minutes back
    private vn.yourhrm.attendance.internal.application.toil.ToilService toil;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setToilService(vn.yourhrm.attendance.internal.application.toil.ToilService toil) {
        this.toil = toil;
    }

    private void returnToil(RequestRow r, TypeRow type, BigDecimal keepDays, String why) {
        if (toil != null && "TOIL".equals(type.data().category())) {
            toil.returnLeave(r.id(), r.employmentId(), r.legalEntityId(), r.startDate(), keepDays, why);
            if (leaverLeaves != null) {
                leaverLeaves.afterRelease(r.employmentId()); // Dev3 ta-p2-r3: minutes back after the settlement
            }
        }
    }

    // Dev3 ta-p2-r3 (D-ta-r2-dev3-03): minutes given back to a leaver whose TOIL was settled are settled too
    private ToilLeaverLeaves leaverLeaves;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setToilLeaverLeaves(ToilLeaverLeaves leaverLeaves) {
        this.leaverLeaves = leaverLeaves;
    }
    // end Dev3 ta-p2-r3

    // Dev4 ta-p2-r2 (D-ta-dev4-01): the employee's own change → their line manager; HR's change → the employee
    private vn.yourhrm.attendance.internal.application.notify.Dev4R2Notifications notices;
    private org.springframework.beans.factory.ObjectProvider<vn.yourhrm.people.api.EmployeeDirectory> directory;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDev4R2Notifications(vn.yourhrm.attendance.internal.application.notify.Dev4R2Notifications notices,
            org.springframework.beans.factory.ObjectProvider<vn.yourhrm.people.api.EmployeeDirectory> directory) {
        this.notices = notices;
        this.directory = directory;
    }

    private void notifyChange(RequestRow r, String role, boolean shortened, LocalDate oldEnd, LocalDate newEnd) {
        if (notices == null) {
            return;
        }
        boolean byEmployee = "EMPLOYEE".equals(role);
        UUID manager = null;
        String employeeNo = null;
        if (byEmployee) {
            manager = cancellations.managerEmployment(r.employmentId(), clock.today()).orElse(null);
            var dir = directory == null ? null : directory.getIfAvailable();
            if (dir != null) {
                employeeNo = dir.approvalSubject(r.employmentId())
                        .map(vn.yourhrm.people.api.EmployeeDirectory.EmployeeLabel::employeeNo).orElse(null);
            }
        }
        notices.leaveChanged(r.id(), byEmployee, shortened, r.employmentId(), manager, r.decidedBy(), employeeNo,
                r.startDate(), oldEnd, newEnd);
    }
    // end Dev4 ta-p2-r2

    /** Cancel / shorten history of a request (who, when, why, before and after). */
    @AttTransactional(readOnly = true)
    public List<Cancellation> history(UUID requestId) {
        RequestRow r = store.request(requestId).orElseThrow(() -> ApiException.notFound("Leave request", requestId));
        if (!authz.can(AttendancePermissions.LEAVE_REQUEST_VIEW, target(r), r.startDate())) {
            throw notInScope(r);
        }
        return cancellations.ofRequest(requestId);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private RequestRow approved(UUID requestId) {
        RequestRow r = store.requestForUpdate(requestId)
                .orElseThrow(() -> ApiException.notFound("Leave request", requestId));
        if (!"APPROVED".equals(r.status())) {
            throw ApiException.conflict("not-approved", "Only an approved leave is cancelled or shortened (it is "
                    + r.status() + "); a pending one is withdrawn");
        }
        return r;
    }

    /** HR (manage in scope) at any time; the employee (create in scope) only before the start date. */
    private String actorRole(RequestRow r) {
        AuthorizationTarget t = target(r);
        if (authz.can(AttendancePermissions.LEAVE_REQUEST_MANAGE, t, r.startDate())) {
            return "HR";
        }
        if (!authz.can(AttendancePermissions.LEAVE_REQUEST_CREATE, t, r.startDate())) {
            throw notInScope(r);
        }
        if (!clock.today().isBefore(r.startDate())) {
            throw ApiException.conflict("leave-started", "The leave has started: ask HR to cancel or shorten it");
        }
        return "EMPLOYEE";
    }

    private AuthorizationTarget target(RequestRow r) {
        var p = punches.placement(r.employmentId(), r.startDate()).orElse(null);
        return p == null ? new AuthorizationTarget.Employee(r.employmentId(), r.legalEntityId(), r.orgUnitId(), null)
                : new AuthorizationTarget.Employee(r.employmentId(), p.legalEntityId(), p.orgUnitId(), p.locationId());
    }

    private static ApiException notInScope(RequestRow r) {
        return new ApiException(HttpStatus.FORBIDDEN, "employment-not-in-scope",
                "Employment " + r.employmentId() + " is outside your data scope");
    }

    private static String requireReason(String reason) {
        String why = LeaveInputs.text(reason);
        if (why == null) {
            throw invalid("reason-required", "A reason is required");
        }
        if (why.length() > 1000) {
            throw invalid("reason-too-long", "The reason has at most 1000 characters");
        }
        return why;
    }

    /**
     * The released days {@code [from, to]}: a CLOSED period is refused (reopen first), a LOCKED one makes the change a
     * retro delta. Returns whether a LOCKED period is touched.
     */
    private boolean checkPeriods(RequestRow r, LocalDate from, LocalDate to) {
        List<String> frozen = store.frozenPeriods(r.legalEntityId(), from, to);
        if (frozen.contains("CLOSED")) {
            throw ApiException.conflict("period-closed", "An attendance period of the released days is closed; "
                    + "reopen it first (a locked period gets a retro delta instead)");
        }
        return frozen.contains("LOCKED");
    }

    private int startMonth(RequestRow r, TypeRow type) {
        var facts = store.employment(r.employmentId(), r.startDate()).orElse(null);
        return store.policyFor(type.id(), r.legalEntityId(), facts == null ? null : facts.employeeCategoryCode(),
                r.startDate()).map(PolicyRow::data).map(LeaveStore.PolicyData::leaveYearStartMonth).orElse(1);
    }

    private List<CountedDay> counted(RequestRow r, TypeRow type, LocalDate end, String endPart) {
        List<PlanDay> plan = "CALENDAR_DAY".equals(type.data().countingBasis())
                ? r.startDate().datesUntil(end.plusDays(1)).map(d -> new PlanDay(d, true, BigDecimal.ONE)).toList()
                : entitlements.plan(r.employmentId(), r.startDate(), end);
        return LeaveRules.countedDays(plan, type.data().countingBasis(), r.startPart(), endPart);
    }

    /**
     * CANCEL rows so that the request holds exactly {@code need} days per leave year: what it holds now is its TAKE
     * rows net of earlier CANCEL rows. Returns the days refunded.
     */
    private BigDecimal refund(RequestRow r, TypeRow type, Map<Integer, BigDecimal> need) {
        Map<Integer, BigDecimal> held = new TreeMap<>();
        for (LedgerRow l : store.ledgerOfRequest(r.id())) {
            if ("TAKE".equals(l.txnType()) || "CANCEL".equals(l.txnType())) {
                held.merge(l.leaveYear(), l.quantity().negate(), BigDecimal::add);
            }
        }
        BigDecimal total = BigDecimal.ZERO;
        for (var e : held.entrySet()) {
            BigDecimal back = e.getValue().subtract(need.getOrDefault(e.getKey(), BigDecimal.ZERO));
            if (back.signum() > 0) {
                store.insertTxn(new NewTxn(r.employmentId(), r.legalEntityId(), r.orgUnitId(), type.id(),
                        type.data().code(), e.getKey(), "CANCEL", back, clock.today(), null, null, r.id(),
                        "LEAVE_REQUEST", r.id(), null, null, "APP"));
                total = total.add(back);
            }
        }
        return total;
    }

    private void publish(RequestRow r, TypeRow type, String status, LocalDate start, LocalDate end, boolean retro) {
        outbox.publish(new AbsenceChanged(TenantContext.current().tenantId(), r.legalEntityId(), r.id(),
                r.employmentId(), r.personId(), type.data().code(), type.data().category(), type.data().paidBy(),
                type.data().payrollCategory(), type.data().attendanceCode(), start, end, r.startPart(), r.endPart(),
                r.actualReturnDate(), "CANCELLED".equals(status) ? end : r.effectiveEnd(), r.durationDays(), status,
                r.hasSiClaimData(), r.siCertificateType(), retro));
    }

    private static ApiException invalid(String code, String message) {
        return ApiException.unprocessable(code, message);
    }
}
