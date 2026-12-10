package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A tenant was provisioned by the operator back-office and is live (BR-SAAS-003, US-SAAS-004, C-01): its first legal
 * entity, reference data, owner account and baseline entitlements exist. Keys only, no contact data.
 *
 * @param state   TRIAL or ACTIVE
 * @param modules module codes subscribed at provisioning (e.g. core, hr, att, pay)
 */
public record TenantProvisioned(UUID tenantId, String slug, String tier, String state, UUID legalEntityId,
        List<String> modules, UUID provisioningRunId, LocalDate effectiveDate) implements SaasEvent {

    public static final String TYPE = "saas.TenantProvisioned";

    public TenantProvisioned {
        modules = List.copyOf(modules);
    }

    @Override
    public String eventType() {
        return TYPE;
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
