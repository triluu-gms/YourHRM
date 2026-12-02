package vn.yourhrm.payroll.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A Payroll domain event ({@code pay.<Aggregate><PastTenseVerb>}). Written to {@code pay.outbox_event} in the
 * transaction of the change and published in-process. The envelope fields map to the outbox columns; the record as a
 * whole is the JSON payload. Payloads never carry P3 values, and never salary amounts (D7: minimised payloads).
 */
public interface PayrollEvent {

    /** e.g. {@code pay.PayCalendarPublished}. */
    String eventType();

    UUID tenantId();

    /** The employer the event is about; null when it spans several legal entities. */
    UUID legalEntityId();

    /** Bus partition key type, e.g. {@code pay_group}. */
    String aggregateType();

    UUID aggregateId();

    /** Earliest business date the change applies to. */
    LocalDate effectiveDate();

    default int schemaVersion() {
        return 1;
    }
}
