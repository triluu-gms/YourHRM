package vn.yourhrm.saas.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Two vendor people opened break-glass access to this tenant for a platform incident (BR-SAAS-036). Published at
 * approval, once per affected tenant, so the tenant is told well inside the 24 h the BR allows; Core turns it into a
 * notification to the users who oversee operator access. No business data: who, why, mode and window only.
 *
 * @param operatorName requester shown to the tenant
 * @param approverName the second vendor person who approved
 * @param accessMode   READ | READ_WRITE
 */
public record BreakGlassAccessOpened(UUID tenantId, UUID requestId, String incidentRef, String reason,
        String operatorName, String approverName, String accessMode, boolean includesSensitive, Instant validFrom,
        Instant validTo, LocalDate effectiveDate) implements SaasEvent {

    public static final String TYPE = "saas.BreakGlassAccessOpened";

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
