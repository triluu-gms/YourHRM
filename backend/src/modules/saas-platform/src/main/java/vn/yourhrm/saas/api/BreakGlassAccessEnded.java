package vn.yourhrm.saas.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A break-glass access to this tenant ended (by either vendor person or at the end of its window, BR-SAAS-036): the
 * session summary the tenant gets (D-dev3-05, like the support-session summary of P6 step 4). Counts only.
 *
 * @param endReason EXPIRED | ENDED_BY_OPERATOR | ENDED_BY_APPROVER
 * @param requests  requests made under the access
 */
public record BreakGlassAccessEnded(UUID tenantId, UUID requestId, String incidentRef, String operatorName,
        String endReason, long requests, long changes, long exports, Instant validFrom, Instant endedAt,
        LocalDate effectiveDate) implements SaasEvent {

    public static final String TYPE = "saas.BreakGlassAccessEnded";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public UUID legalEntityId() {
        return null;
    }

    @Override
    public String aggregateType() {
        return "break_glass_request";
    }

    @Override
    public UUID aggregateId() {
        return requestId;
    }
}
