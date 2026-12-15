package vn.yourhrm.saas.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A source of one usage metric for the daily metering job (BR-SAAS-013, P4), declared by SaaS and implemented by the
 * module that owns the fact (SaaS never reads another module's tables): Core reports active users and document
 * storage, SaaS itself the e-mails it sent; the API gateway, SMS / Zalo and e-signature connectors add theirs when
 * they exist. {@link #measure} runs inside the tenant's {@code TenantContext}, once per tenant and day, and must be
 * idempotent (the job re-measures a day by replacing its rows). Counts only, never person identifiers.
 */
public interface UsageMetricSource {

    /** {@code ACTIVE_ACCOUNTS}, {@code STORAGE_GB}, {@code API_CALL}, {@code EMAIL_SENT}, {@code SMS_SENT}, {@code ZNS_SENT} or {@code ESIGN_TXN}. */
    String metric();

    /**
     * One measurement; {@code module} and {@code legalEntityId} null = tenant-wide. Gauges (users, storage) are the
     * value on {@code day}; counters (calls, messages) are the day's count.
     */
    record Measurement(String module, UUID legalEntityId, BigDecimal quantity, Map<String, Long> detail) {

        public static Measurement tenantWide(BigDecimal quantity) {
            return new Measurement(null, null, quantity, Map.of());
        }
    }

    List<Measurement> measure(LocalDate day);
}
