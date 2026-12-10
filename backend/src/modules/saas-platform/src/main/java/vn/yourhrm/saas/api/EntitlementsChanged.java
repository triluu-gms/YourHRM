package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * What a tenant may use changed (BR-SAAS-008/011): an operator assigned a subscription (plan version) or granted,
 * overrode or ended an entitlement. Consumers drop cached capabilities; a module that lost access keeps its data
 * read-only (US-SAAS-007), never deletes it.
 *
 * @param cause       {@code SUBSCRIPTION} or {@code ENTITLEMENT}
 * @param subjectId   the subscription or entitlement row that changed
 * @param featureKeys the keys of an entitlement change; empty for a subscription (everything may have changed)
 */
public record EntitlementsChanged(UUID tenantId, UUID legalEntityId, String cause, UUID subjectId,
        List<String> featureKeys, LocalDate effectiveDate) implements SaasEvent {

    public static final String TYPE = "saas.EntitlementsChanged";

    public EntitlementsChanged {
        featureKeys = List.copyOf(featureKeys);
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
