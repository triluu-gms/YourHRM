package vn.yourhrm.payroll.internal.application.paygroup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.attendance.api.PayrollInbound;
import vn.yourhrm.payroll.api.PayGroupAssigned;
import vn.yourhrm.payroll.internal.infra.PayOutbox;
import vn.yourhrm.people.api.IntegrationInbox;

/**
 * Hands {@code pay.PayGroupAssigned} to its consumers after commit, through their in-process ports (T&amp;A and People
 * cannot depend on Payroll): T&amp;A's {@link PayrollInbound} (ATT-C-24, the employments of its attendance periods)
 * and People's {@link IntegrationInbox} (IN-30, onboarding readiness item PAY_GROUP). Both dedupe through their inbox
 * on the outbox event id; the outbox row stays the durable record for the relay.
 *
 * <p>T&amp;A's projection keeps no status (P8-02 adds one there, pending the T&amp;A owner): a CANCELLED row is not sent
 * to T&amp;A. Rows a change replaces are reused rather than cancelled where possible ({@code AssignmentPlanner}), so
 * T&amp;A still sees one pay group per employment and date. A failure is logged, never thrown at the committed caller.
 */
@Component
class PayGroupAssignmentFeed {

    private static final Logger log = LoggerFactory.getLogger(PayGroupAssignmentFeed.class);

    private final ObjectProvider<PayrollInbound> attendance;
    private final ObjectProvider<IntegrationInbox> people;

    PayGroupAssignmentFeed(ObjectProvider<PayrollInbound> attendance, ObjectProvider<IntegrationInbox> people) {
        this.attendance = attendance;
        this.people = people;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(PayOutbox.Published published) {
        if (!(published.event() instanceof PayGroupAssigned e)) {
            return;
        }
        boolean active = "ACTIVE".equals(e.status());
        PayrollInbound att = attendance.getIfAvailable();
        if (att != null && active) {
            try {
                att.deliver(new PayrollInbound.PayGroupAssigned(published.eventId(), e.assignmentId(),
                        e.employmentId(), e.payGroupId(), e.legalEntityId(), e.validFrom(), e.validTo(),
                        e.sourceVersion()));
            } catch (RuntimeException ex) {
                log.warn("pay.PayGroupAssigned {} could not be delivered to T&A; the outbox relay retries",
                        published.eventId(), ex);
            }
        }
        IntegrationInbox hr = people.getIfAvailable();
        if (hr != null) {
            try {
                hr.payGroupAssigned(published.eventId(), e.employmentId(), e.payGroupCode(), active);
            } catch (RuntimeException ex) {
                log.warn("pay.PayGroupAssigned {} could not be delivered to People; the outbox relay retries",
                        published.eventId(), ex);
            }
        }
    }
}
