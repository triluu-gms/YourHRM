package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.Map;

/**
 * Daily jobs of the People phase-2 profile and document streams (Dev2 ppl-p2), run once per tenant inside that
 * tenant's {@code TenantContext} by {@code PeopleDailyJob}. Idempotent per tenant and day.
 */
public interface ProfileDocumentJobs {

    /**
     * Runs every step: certificate expiry (BR-PPL-019), e-signature status refresh (BR-PPL-058/134), document
     * retention and retention purge (BR-PPL-133/154, NFR-PPL-012).
     *
     * @return per step its summary (counts)
     */
    Map<String, Object> runDaily(LocalDate today);

    /** Marks expired certificates and sends the expiry alerts; returns alerts sent. */
    int certificateExpiryAlerts(LocalDate today);
}
