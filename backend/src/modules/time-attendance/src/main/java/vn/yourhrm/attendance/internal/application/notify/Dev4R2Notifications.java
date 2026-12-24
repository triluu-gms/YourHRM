package vn.yourhrm.attendance.internal.application.notify;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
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
 * Dev4 ta-p2-r2: notifications of leave cancellation (D-ta-dev4-01, BR-ATT-066), timesheet confirmation (D-ta-dev4-08,
 * BR-ATT-077) and sign-off revocation (D-ta-dev4-09, BR-ATT-078); templates in {@link Dev4R2NotificationTemplates}.
 * Placeholders are dates and the employee number only (BR-CORE-074: the record is behind the deep link). Everything
 * is sent after the change committed; a failure is logged and never undoes the change.
 */
@Component
public class Dev4R2Notifications {

    // Dev4 ta-p2-r2 ----------------------------------------------------------------------------------------------
    /** To the line manager: the employee cancelled their approved leave themself. */
    public static final String LEAVE_CANCELLED_BY_EMPLOYEE = "att.LeaveCancelledByEmployee";
    /** To the line manager: the employee shortened their approved leave themself. */
    public static final String LEAVE_SHORTENED_BY_EMPLOYEE = "att.LeaveShortenedByEmployee";
    /** To the employee: HR cancelled their approved leave. */
    public static final String LEAVE_CANCELLED_BY_HR = "att.LeaveCancelledByHr";
    /** To the employee: HR shortened their approved leave. */
    public static final String LEAVE_SHORTENED_BY_HR = "att.LeaveShortenedByHr";
    /** To the employee: the confirmation window of the period's timesheet is open. */
    public static final String CONFIRM_WINDOW_OPEN = "att.TimesheetConfirmWindowOpen";
    /** To the employee: a recalculation changed the timesheet they confirmed; it needs a new confirmation. */
    public static final String RECONFIRM_REQUIRED = "att.TimesheetReconfirmRequired";
    /** To the manager who signed: a recalculation changed the unit's figures; the sign-off was revoked. */
    public static final String SIGNOFF_REVOKED = "att.TimesheetSignoffAutoRevoked";
    // end Dev4 ta-p2-r2
    // Dev4 ta-p2-r3 ----------------------------------------------------------------------------------------------
    /** To the employee: their dispute's correction requests were decided and the timesheet changed (confirm again). */
    public static final String DISPUTE_SETTLED_RECONFIRM = "att.TimesheetDisputeSettledReconfirm";
    /** To the employee: HR closed their comment-only dispute (the reason is behind the deep link). */
    public static final String DISPUTE_CLOSED = "att.TimesheetDisputeClosed";
    // end Dev4 ta-p2-r3

    private static final Logger log = LoggerFactory.getLogger(Dev4R2Notifications.class);
    private static final DateTimeFormatter VN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private final Notifications notifications;

    Dev4R2Notifications(Notifications notifications) {
        this.notifications = notifications;
    }

    // ------------------------------------------------------------------------------------------------ sending

    /**
     * D-ta-dev4-01: the employee changed their own leave → their line manager (user of the manager employment, or
     * the user who approved the leave when People names no manager); HR changed it → the employee.
     */
    public void leaveChanged(UUID requestId, boolean byEmployee, boolean shortened, UUID employmentId,
            UUID managerEmploymentId, UUID approverUserId, String employeeNo, LocalDate start, LocalDate end,
            LocalDate newEnd) {
        Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("startDate", VN_DATE.format(start));
        payload.put("endDate", VN_DATE.format(end));
        if (shortened) {
            payload.put("newEndDate", VN_DATE.format(newEnd));
        }
        String key = "att-leave-" + (shortened ? "shorten:" + newEnd : "cancel") + ":" + requestId;
        if (byEmployee) {
            Recipients to;
            if (managerEmploymentId != null) {
                to = new Recipients(null, List.of(Audience.employee(managerEmploymentId)));
            } else if (approverUserId != null) {
                to = Recipients.users(approverUserId);
            } else {
                log.info("Leave {} changed by the employee: no line manager or approver to notify", requestId);
                return;
            }
            payload.put("employeeNo", employeeNo == null ? "" : employeeNo);
            afterCommit(new SendRequest(shortened ? LEAVE_SHORTENED_BY_EMPLOYEE : LEAVE_CANCELLED_BY_EMPLOYEE, "att",
                    to, payload, "att.leave_request", requestId, "/attendance/leave-requests/" + requestId,
                    key, null));
        } else {
            afterCommit(new SendRequest(shortened ? LEAVE_SHORTENED_BY_HR : LEAVE_CANCELLED_BY_HR, "att",
                    new Recipients(null, List.of(Audience.employee(employmentId))), payload, "att.leave_request",
                    requestId, "/attendance/me/leave-requests/" + requestId, key, null));
        }
    }

    /** D-ta-dev4-08: the confirmation window is open (to each employee, once per period). */
    public void confirmWindowOpen(UUID periodId, UUID employmentId, LocalDate start, LocalDate end,
            LocalDate windowTo) {
        afterCommit(new SendRequest(CONFIRM_WINDOW_OPEN, "att",
                new Recipients(null, List.of(Audience.employee(employmentId))),
                Map.of("periodStart", VN_DATE.format(start), "periodEnd", VN_DATE.format(end),
                        "windowTo", windowTo == null ? "—" : VN_DATE.format(windowTo)),
                "att.attendance_period", periodId, "/attendance/me/timesheet-confirmation",
                "att-confirm-window:" + periodId + ":" + employmentId, null));
    }

    /** D-ta-dev4-08: the confirmed timesheet changed. */
    public void reconfirmRequired(UUID confirmationId, UUID employmentId, LocalDate start, LocalDate end) {
        afterCommit(new SendRequest(RECONFIRM_REQUIRED, "att",
                new Recipients(null, List.of(Audience.employee(employmentId))),
                Map.of("periodStart", VN_DATE.format(start), "periodEnd", VN_DATE.format(end)),
                "att.timesheet_confirmation", confirmationId, "/attendance/me/timesheet-confirmation",
                "att-reconfirm:" + confirmationId + ":" + java.time.Instant.now().toEpochMilli(), null));
    }

    /** D-ta-dev4-09: the sign-off was revoked by a recalculation (to the manager who signed). */
    public void signoffRevoked(UUID signoffId, UUID periodId, UUID signedBy, LocalDate start, LocalDate end) {
        if (signedBy == null) {
            return;
        }
        afterCommit(new SendRequest(SIGNOFF_REVOKED, "att", Recipients.users(signedBy),
                Map.of("periodStart", VN_DATE.format(start), "periodEnd", VN_DATE.format(end)),
                "att.timesheet_signoff", signoffId, "/attendance/periods/" + periodId + "/signoffs",
                "att-signoff-revoked:" + signoffId + ":" + java.time.Instant.now().toEpochMilli(), null));
    }

    // Dev4 ta-p2-r3 ----------------------------------------------------------------------------------------------

    /** D-ta-r2-dev4-03: the disputed timesheet changed once the dispute's requests were decided. */
    public void disputeSettled(UUID confirmationId, UUID employmentId, LocalDate start, LocalDate end) {
        afterCommit(new SendRequest(DISPUTE_SETTLED_RECONFIRM, "att",
                new Recipients(null, List.of(Audience.employee(employmentId))),
                Map.of("periodStart", VN_DATE.format(start), "periodEnd", VN_DATE.format(end)),
                "att.timesheet_confirmation", confirmationId, "/attendance/me/timesheet-confirmation",
                "att-dispute-settled:" + confirmationId + ":" + java.time.Instant.now().toEpochMilli(), null));
    }

    /** D-ta-r2-dev4-02: HR closed the comment-only dispute. */
    public void disputeClosed(UUID confirmationId, UUID employmentId, LocalDate start, LocalDate end) {
        afterCommit(new SendRequest(DISPUTE_CLOSED, "att",
                new Recipients(null, List.of(Audience.employee(employmentId))),
                Map.of("periodStart", VN_DATE.format(start), "periodEnd", VN_DATE.format(end)),
                "att.timesheet_confirmation", confirmationId, "/attendance/me/timesheet-confirmation",
                "att-dispute-closed:" + confirmationId + ":" + java.time.Instant.now().toEpochMilli(), null));
    }
    // end Dev4 ta-p2-r3

    private void afterCommit(SendRequest r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    send(r);
                }
            });
        } else {
            send(r);
        }
    }

    private void send(SendRequest r) {
        try {
            notifications.send(r);
        } catch (RuntimeException e) {
            log.warn("T&A notification {} not sent: {}", r.dedupeKey(), e.getMessage());
        }
    }
}
