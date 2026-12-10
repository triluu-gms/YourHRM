package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A SaaS Platform domain event ({@code saas.<Aggregate><PastTenseVerb>}). Written to {@code saas.outbox_event} in the
 * transaction of the change and published in-process (ADR-0028). The envelope fields map to the outbox columns; the
 * record as a whole is the JSON payload. Payloads are pointers and keys only, never P3 values or amounts (D7).
 */
public interface SaasEvent {

    /** e.g. {@code saas.LegalParameterOverridesActivated}. */
    String eventType();

    UUID tenantId();

    /** The employer the event is about; null when it is tenant-wide. */
    UUID legalEntityId();

    /** Bus partition key type, e.g. {@code legal_param_override_set}. */
    String aggregateType();

    UUID aggregateId();

    /** Earliest business date the change applies to. */
    LocalDate effectiveDate();

    default int schemaVersion() {
        return 1;
    }
}
