package vn.yourhrm.saas.internal.application.identity;

import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.infra.SaasInbox;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * Bus consumer {@code saas.IdentitySync} (CO-06, US-SAAS-026, US-SAAS-024): Core's {@code core.UserStatusChanged} and
 * {@code core.RoleAssignmentChanged} re-apply login status and MFA-by-role to that user's Keycloak identity;
 * {@code core.RoleChanged} (a role's permission matrix changed, so which roles are privileged may have changed)
 * re-applies MFA to every user of the tenant. Deduped through {@code saas.inbox_message}; a Keycloak failure fails the
 * delivery so the bus retries it.
 */
@Component
class IdentitySyncConsumer implements BusConsumer {

    static final String NAME = "saas.IdentitySync";
    static final String USER_STATUS = "core.UserStatusChanged";
    static final String ROLE_ASSIGNMENT = "core.RoleAssignmentChanged";
    static final String ROLE = "core.RoleChanged";

    private final SaasInbox inbox;
    private final IdentitySyncService sync;
    private final JsonMapper json;

    IdentitySyncConsumer(SaasInbox inbox, IdentitySyncService sync, JsonMapper json) {
        this.inbox = inbox;
        this.sync = sync;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(USER_STATUS, ROLE_ASSIGNMENT, ROLE);
    }

    @Override
    @SaasTransactional
    public void handle(BusEvent event) {
        inbox.handle(NAME, event.eventId(), event.eventType(), () -> apply(event));
    }

    private boolean apply(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        if (ROLE.equals(event.eventType())) {
            return sync.enforceAll(null).changed() > 0;
        }
        String user = p.path("userAccountId").asString(null);
        return user != null && sync.syncUser(UUID.fromString(user), null);
    }
}
