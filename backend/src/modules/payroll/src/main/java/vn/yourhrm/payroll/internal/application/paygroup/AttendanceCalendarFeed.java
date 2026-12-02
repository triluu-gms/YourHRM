package vn.yourhrm.payroll.internal.application.paygroup;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.attendance.api.PayrollInbound;
import vn.yourhrm.payroll.api.PayCalendarPublished;
import vn.yourhrm.payroll.internal.infra.PayOutbox;

/**
 * Hands {@code pay.PayCalendarPublished} to T&amp;A after commit, through T&amp;A's in-process port
 * {@link PayrollInbound} (ATT-C-18; T&amp;A cannot depend on Payroll, so Payroll calls the consumer's port). T&amp;A
 * dedupes through its inbox; the outbox row stays the durable record for the relay.
 *
 * <p>T&amp;A's payload carries one method per delivery, while a calendar may hold two after an effective-dated method
 * change (US-PAY-020): the periods are split into runs of equal method and value, each delivered with an event id
 * derived from the outbox event id, so a redelivery is still a duplicate. A failure is logged, never thrown at the
 * caller whose change is already committed.
 */
@Component
class AttendanceCalendarFeed {

    private static final Logger log = LoggerFactory.getLogger(AttendanceCalendarFeed.class);

    private final PayrollInbound attendance;

    AttendanceCalendarFeed(PayrollInbound attendance) {
        this.attendance = attendance;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(PayOutbox.Published published) {
        if (!(published.event() instanceof PayCalendarPublished e)) {
            return;
        }
        for (PayrollInbound.PayCalendarPublished delivery : split(published.eventId(), e)) {
            try {
                String outcome = attendance.deliver(delivery);
                log.debug("pay.PayCalendarPublished {} ({} periods, {}) to T&A: {}", delivery.eventId(),
                        delivery.periods().size(), delivery.stdDayMethod(), outcome);
            } catch (RuntimeException ex) {
                log.warn("pay.PayCalendarPublished {} could not be delivered to T&A; the outbox relay retries",
                        delivery.eventId(), ex);
            }
        }
    }

    /** The calendar as T&amp;A deliveries, one per run of periods with the same method and value. */
    static List<PayrollInbound.PayCalendarPublished> split(UUID eventId, PayCalendarPublished e) {
        Map<String, List<PayCalendarPublished.Period>> runs = new LinkedHashMap<>();
        for (PayCalendarPublished.Period p : e.periods()) {
            runs.computeIfAbsent(key(p.stdDayMethod(), p.stdDayValue()), k -> new ArrayList<>()).add(p);
        }
        List<PayrollInbound.PayCalendarPublished> out = new ArrayList<>(runs.size());
        boolean single = runs.size() == 1;
        for (Map.Entry<String, List<PayCalendarPublished.Period>> run : runs.entrySet()) {
            PayCalendarPublished.Period first = run.getValue().getFirst();
            UUID id = single ? eventId
                    : UUID.nameUUIDFromBytes((eventId + "|" + run.getKey()).getBytes(StandardCharsets.UTF_8));
            out.add(new PayrollInbound.PayCalendarPublished(id, e.legalEntityId(), e.payGroupId(),
                    first.stdDayMethod(), first.stdDayValue(), run.getValue().stream()
                            .map(p -> new PayrollInbound.PayPeriod(p.payPeriodId(), p.periodStart(), p.periodEnd(),
                                    p.otPeriodStart(), p.otPeriodEnd(), p.attCloseDeadline()))
                            .toList()));
        }
        return out;
    }

    private static String key(String method, BigDecimal value) {
        return method + "|" + (value == null ? "" : value.stripTrailingZeros().toPlainString());
    }
}
