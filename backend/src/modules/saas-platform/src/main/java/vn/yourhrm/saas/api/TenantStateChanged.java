package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * A tenant moved to another lifecycle state (BR-SAAS-001, US-SAAS-001/002): published on every transition, including
 * the creation (fromState null) and the activation at the end of provisioning. Carries states only; the operator's
 * free-text reason stays in {@code saas.tenant_state_transition}.
 *
 * @param fromMode / toMode READ_ONLY | LOCKED while SUSPENDED, else null
 * @param transitionId      the {@code saas.tenant_state_transition} row
 */
public record TenantStateChanged(UUID tenantId, String fromState, String fromMode, String toState, String toMode,
        UUID transitionId, LocalDate effectiveDate) implements SaasEvent {

    public static final String TYPE = "saas.TenantStateChanged";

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
        return "tenant";
    }

    @Override
    public UUID aggregateId() {
        return tenantId;
    }
}
