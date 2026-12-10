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
 * Asks the employee for their consent to overtime a manager or HR planned without it (BR-ATT-040, BLLĐ Art. 107(2);
 * BRD review 2026-12-07 Q5): the request waits in DRAFT and the employee confirms or declines it in ESS ("My overtime").
 * Sent after the request committed, once per request; a failure is logged and never undoes the request.
 */
@Component
public class OvertimeConsentNotifier {

    private static final Logger log = LoggerFactory.getLogger(OvertimeConsentNotifier.class);
    private static final DateTimeFormatter VN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final Notifications notifications;

    OvertimeConsentNotifier(Notifications notifications) {
        this.notifications = notifications;
    }

    public void consentRequested(UUID employmentId, UUID requestId, LocalDate workDate) {
        SendRequest r = new SendRequest(AttendanceNotifications.OT_CONSENT_REQUESTED, "att",
                new Recipients(null, List.of(Audience.employee(employmentId))),
                Map.of("workDate", VN_DATE.format(workDate)), "att.overtime_request", requestId,
                "/attendance/me/overtime-requests", "att-ot-consent:" + requestId, null);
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
            log.warn("Overtime consent request {} not notified: {}", r.dedupeKey(), e.getMessage());
        }
    }
}
