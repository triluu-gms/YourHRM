package vn.yourhrm.attendance.internal.application.leave;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.application.notify.ToilLeaverNotifications;
import vn.yourhrm.attendance.internal.application.toil.ToilService;
import vn.yourhrm.attendance.internal.domain.leave.LeaveRules;
import vn.yourhrm.attendance.internal.domain.leave.LeaveRules.CountedDay;
import vn.yourhrm.attendance.internal.domain.leave.LeaveRules.PlanDay;
import vn.yourhrm.attendance.internal.domain.toil.ToilRules;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.RequestRow;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.TypeRow;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * Dev3 ta-p2-r3 (D-ta-r2-dev3-03, BR-ATT-050 x BR-ATT-062): pending TOIL leave of a leaver around the TOIL settlement.
 * <ul>
 *   <li>Before the automatic settlement on {@code people.EmployeeTerminated} ({@link #beforeSettlement}): a PENDING
 *       TOIL request starting after the last working day is withdrawn (status WITHDRAWN, Core workflow cancelled,
 *       audit {@code TOIL_LEAVE_AUTO_WITHDRAW}, employee told); one that covers days on both sides is shortened to end
 *       on the last working day (still PENDING, audit {@code TOIL_LEAVE_AUTO_SHORTEN}, employee told), or withdrawn
 *       when no working day is left before it. The minutes of the requests still pending are kept out of the
 *       settlement (reserve), so their approval does not drive a lot below zero.</li>
 *   <li>Approval after the settlement ({@link #approvalBlocked}): refused when the lots left no longer cover the
 *       request; the leave request service turns the approval into a rejection ({@code toil-settled}).</li>
 *   <li>A pending TOIL request of a settled employment that ends without being taken (rejected, withdrawn,
 *       cancelled, blocked) frees its reserve, which is then settled too ({@link #afterRelease}).</li>
 * </ul>
 * Replaying the event changes nothing: withdrawn requests are no longer PENDING, a shortened one ends on the last
 * working day, and the settlement finds nothing beyond the reserve.
 */
@Component
public class ToilLeaverLeaves {

    private static final Logger log = LoggerFactory.getLogger(ToilLeaverLeaves.class);

    /** What happened to the pending TOIL leave of a leaver, and the minutes kept for the requests left pending. */
    public record Prepared(int withdrawn, int shortened, int reservedMin) {
    }

    private final LeaveStore store;
    private final LeaveEntitlements entitlements;
    private final ToilService toil;
    private final WorkflowService workflow;
    private final AuditLog audit;
    private final ToilLeaverNotifications notices;

    ToilLeaverLeaves(LeaveStore store, LeaveEntitlements entitlements, ToilService toil, WorkflowService workflow,
            AuditLog audit, ToilLeaverNotifications notices) {
        this.store = store;
        this.entitlements = entitlements;
        this.toil = toil;
        this.workflow = workflow;
        this.audit = audit;
        this.notices = notices;
    }

    /**
     * Withdraws / shortens the PENDING TOIL requests of the employment with days after {@code lastWorkingDay}; returns
     * the counts and the minutes the requests still pending reserve. Runs in the caller's T&amp;A transaction.
     */
    public Prepared beforeSettlement(UUID employmentId, LocalDate lastWorkingDay) {
        int withdrawn = 0;
        int shortened = 0;
        for (RequestRow r : pendingToil(employmentId)) {
            if (!r.endDate().isAfter(lastWorkingDay)) {
                continue;
            }
            RequestRow locked = store.requestForUpdate(r.id()).orElse(null);
            if (locked == null || !"PENDING".equals(locked.status())) {
                continue;
            }
            TypeRow type = store.type(locked.leaveTypeId()).orElseThrow();
            BigDecimal kept = locked.startDate().isAfter(lastWorkingDay) || "HOUR".equals(locked.requestUnit())
                    ? BigDecimal.ZERO : keptDays(locked, type, lastWorkingDay);
            if (kept.signum() > 0) {
                shorten(locked, lastWorkingDay, kept);
                shortened++;
            } else {
                withdraw(locked, lastWorkingDay);
                withdrawn++;
            }
        }
        return new Prepared(withdrawn, shortened, reservedMin(employmentId));
    }

    /** Minutes the PENDING TOIL requests of the employment would draw (days x the policy's minutes per day). */
    public int reservedMin(UUID employmentId) {
        return pendingToil(employmentId).stream().mapToInt(this::minutesOf).sum();
    }

    /**
     * Whether the approval of a PENDING TOIL request must be refused: the employment's TOIL was settled for its
     * termination and the lots left (the reserve) no longer cover the request.
     */
    public boolean approvalBlocked(RequestRow r) {
        if (toil.settledOn(r.employmentId()).isEmpty()) {
            return false;
        }
        return minutesOf(r) > toil.availableMin(r.employmentId(), r.startDate());
    }

    /** The approval came after the settlement and is not applied: audit and tell the employee. */
    public void approvalRefused(RequestRow r, UUID decidedBy) {
        LocalDate lwd = toil.settledOn(r.employmentId()).orElse(r.startDate());
        Map<String, String> detail = new LinkedHashMap<>();
        detail.put("reason", "toil-settled");
        detail.put("lastWorkingDay", lwd.toString());
        detail.put("requestedMin", String.valueOf(minutesOf(r)));
        detail.put("availableMin", String.valueOf(toil.availableMin(r.employmentId(), r.startDate())));
        if (decidedBy != null) {
            detail.put("approvedBy", decidedBy.toString());
        }
        audit.record(new BusinessAction("TOIL_LEAVE_APPROVAL_BLOCKED", "att", "leave_request", r.id(),
                r.legalEntityId(), detail));
        notices.approvalBlocked(r.id(), r.employmentId(), r.startDate(), r.endDate(), lwd);
    }

    /** A pending TOIL request ended without being taken: settle the reserve it freed (settled employments only). */
    public void afterRelease(UUID employmentId) {
        toil.settledOn(employmentId).ifPresent(lwd -> {
            var outcome = toil.autoSettleTermination(employmentId, lwd, reservedMin(employmentId),
                    "att.ToilLeaveReleased");
            log.debug("TOIL reserve of a settled employment released: {}", outcome);
        });
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private List<RequestRow> pendingToil(UUID employmentId) {
        return store.requestsOf(employmentId, LocalDate.of(1900, 1, 1), LocalDate.of(9999, 12, 31),
                        List.of("PENDING")).stream()
                .filter(r -> store.type(r.leaveTypeId()).map(t -> "TOIL".equals(t.data().category())).orElse(false))
                .toList();
    }

    private int minutesOf(RequestRow r) {
        return ToilRules.minutesOfDays(r.durationDays(), toil.minutesPerDayOf(r.employmentId(), r.startDate()));
    }

    /** Days the request keeps when it ends on the last working day (full day), from the schedule. */
    private BigDecimal keptDays(RequestRow r, TypeRow type, LocalDate lastWorkingDay) {
        List<PlanDay> plan = "CALENDAR_DAY".equals(type.data().countingBasis())
                ? r.startDate().datesUntil(lastWorkingDay.plusDays(1)).map(d -> new PlanDay(d, true, BigDecimal.ONE))
                        .toList()
                : entitlements.plan(r.employmentId(), r.startDate(), lastWorkingDay);
        List<CountedDay> kept = LeaveRules.countedDays(plan, type.data().countingBasis(), r.startPart(), "FULL");
        return LeaveRules.total(kept);
    }

    private void withdraw(RequestRow r, LocalDate lwd) {
        String why = "Tự động rút: nhân viên nghỉ việc, ngày làm việc cuối " + lwd
                + " (Auto-withdrawn: termination, last working day " + lwd + ")";
        if (!store.setStatus(r.id(), "PENDING", "WITHDRAWN", null, why)) {
            return;
        }
        // close the request first: the workflow publishes CANCELLED synchronously and the outcome is then a no-op
        if (r.workflowInstanceId() != null) {
            workflow.cancelByOwner(r.workflowInstanceId(), why);
        }
        audit.record(new BusinessAction("TOIL_LEAVE_AUTO_WITHDRAW", "att", "leave_request", r.id(), r.legalEntityId(),
                Map.of("lastWorkingDay", lwd.toString(), "startDate", r.startDate().toString(),
                        "endDate", r.endDate().toString(), "durationDays", r.durationDays().toPlainString(),
                        "trigger", "people.EmployeeTerminated")));
        notices.withdrawn(r.id(), r.employmentId(), r.startDate(), r.endDate(), lwd);
    }

    private void shorten(RequestRow r, LocalDate lwd, BigDecimal kept) {
        if (!store.shortenPending(r.id(), lwd, "FULL", kept)) {
            return;
        }
        audit.record(new BusinessAction("TOIL_LEAVE_AUTO_SHORTEN", "att", "leave_request", r.id(), r.legalEntityId(),
                Map.of("lastWorkingDay", lwd.toString(), "oldEnd", r.endDate().toString(), "oldEndPart",
                        String.valueOf(r.endPart()), "newEnd", lwd.toString(), "oldDurationDays", r.durationDays().toPlainString(),
                        "newDurationDays", kept.toPlainString(), "trigger", "people.EmployeeTerminated")));
        notices.shortened(r.id(), r.employmentId(), r.startDate(), r.endDate(), lwd);
    }
}
