package vn.yourhrm.attendance.internal.application.notify;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;

/**
 * Dev3 ta-p2-r3 (D-ta-r2-dev3-03): tells a leaver what happened to their pending TOIL leave when People reported the
 * termination (withdrawn / shortened to the last working day) or when its approval came after the TOIL settlement.
 * Templates in {@link ToilLeaverNotificationTemplates}. Placeholders are dates only (BR-CORE-074); sent after commit, a
 * failure is logged and never undoes the change.
 */
@Component
public class ToilLeaverNotifications {

    // Dev3 ta-p2-r3 ----------------------------------------------------------------------------------------------
    /** To the employee: a pending TOIL leave after the last working day was withdrawn. */
    public static final String TOIL_LEAVE_WITHDRAWN = "att.ToilLeaveWithdrawnOnTermination";
    /** To the employee: a pending TOIL leave was shortened to end on the last working day. */
    public static final String TOIL_LEAVE_SHORTENED = "att.ToilLeaveShortenedOnTermination";
    /** To the employee: the approval of a TOIL leave came after the settlement and was not applied. */
    public static final String TOIL_LEAVE_APPROVAL_BLOCKED = "att.ToilLeaveApprovalBlocked";
    // end Dev3 ta-p2-r3

    private static final Logger log = LoggerFactory.getLogger(ToilLeaverNotifications.class);
    private static final DateTimeFormatter VN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final Notifications notifications;

    ToilLeaverNotifications(Notifications notifications) {
        this.notifications = notifications;
    }

    public void withdrawn(UUID requestId, UUID employmentId, LocalDate start, LocalDate end, LocalDate lwd) {
        send(TOIL_LEAVE_WITHDRAWN, requestId, employmentId, start, end, lwd, null);
    }

    public void shortened(UUID requestId, UUID employmentId, LocalDate start, LocalDate end, LocalDate lwd) {
        send(TOIL_LEAVE_SHORTENED, requestId, employmentId, start, end, lwd, lwd);
    }

    public void approvalBlocked(UUID requestId, UUID employmentId, LocalDate start, LocalDate end, LocalDate lwd) {
        send(TOIL_LEAVE_APPROVAL_BLOCKED, requestId, employmentId, start, end, lwd, null);
    }

    private void send(String code, UUID requestId, UUID employmentId, LocalDate start, LocalDate end, LocalDate lwd,
            LocalDate newEnd) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("startDate", VN_DATE.format(start));
        payload.put("endDate", VN_DATE.format(end));
        payload.put("lastWorkingDate", VN_DATE.format(lwd));
        if (newEnd != null) {
            payload.put("newEndDate", VN_DATE.format(newEnd));
        }
        SendRequest r = new SendRequest(code, "att", new Recipients(null, List.of(Audience.employee(employmentId))),
                payload, "att.leave_request", requestId, "/attendance/me/leave-requests/" + requestId,
                code + ":" + requestId, null);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    deliver(r);
                }
            });
        } else {
            deliver(r);
        }
    }

    private void deliver(SendRequest r) {
        try {
            notifications.send(r);
        } catch (RuntimeException e) {
            log.warn("T&A notification {} not sent: {}", r.dedupeKey(), e.getMessage());
        }
    }
}
