package vn.yourhrm.recruitment.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A Recruitment domain event of the hiring slice ({@code rec.<Aggregate><PastTenseVerb>}): written to
 * {@code rec.outbox_event} in the transaction of the change and published in-process. The record as a whole is the
 * JSON payload. Payloads never carry P3 values (D7, DESIGN §9.1): People pulls them by {@code hire_id} through
 * {@link HireHandoffs}.
 *
 * <p>REC-INTEGRATE: one module-wide event interface when the four phase-2 slices are merged.
 */
public interface HireEvent {

    String eventType();

    UUID tenantId();

    /** Employer of the hire / referral; null when unknown. */
    UUID legalEntityId();

    /** Bus partition key type, e.g. {@code hire_handoff}. */
    String aggregateType();

    UUID aggregateId();

    LocalDate effectiveDate();

    default int schemaVersion() {
        return 1;
    }
}
