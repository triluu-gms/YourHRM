package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A sign-in setting that can take over how people sign in changed (D-dev3-10, BR-SAAS-040/041): "SSO only" groups,
 * JIT link to existing users, claim mapping, identity provider or e-mail domains. Core tells the Tenant Owner. Keys
 * only: which settings, which connection alias, who.
 *
 * @param settings SSO_ONLY | JIT_LINK | CLAIM_MAPPING | IDENTITY_PROVIDER | EMAIL_DOMAINS
 * @param alias    the connection's alias; null for the "SSO only" policy
 */
public record SsoSettingChanged(UUID tenantId, UUID changeId, List<String> settings, String alias,
        UUID actorUserAccountId, LocalDate effectiveDate) implements SaasEvent {

    public static final String TYPE = "saas.SsoSettingChanged";

    public SsoSettingChanged {
        settings = List.copyOf(settings);
    }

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
        return "sso_setting";
    }

    @Override
    public UUID aggregateId() {
        return changeId;
    }
}
