package vn.yourhrm.core.internal.application;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.internal.domain.SystemRoleCodes;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * Tells the Tenant Owner that a sign-in setting able to take over how people sign in changed (D-dev3-10): "SSO only"
 * groups, JIT link, claim mapping, identity provider or e-mail domains ({@code saas.SsoSettingChanged}).
 */
@Component
class SsoSettingNotifier implements BusConsumer {

    static final String NAME = "core.SsoSettingNotice";
    static final String EVENT_TYPE = "saas.SsoSettingChanged";
    static final String CODE = "core.SsoSettingChanged";

    private final Notifications notifications;
    private final JsonMapper json;
    private final TransactionTemplate tx;

    SsoSettingNotifier(Notifications notifications, JsonMapper json, PlatformTransactionManager transactionManager) {
        this.notifications = notifications;
        this.json = json;
        this.tx = new TransactionTemplate(transactionManager);
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(EVENT_TYPE);
    }

    @Override
    public void handle(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        UUID changeId = UUID.fromString(p.path("changeId").asString());
        List<String> settings = new ArrayList<>();
        p.path("settings").forEach(n -> settings.add(n.asString()));
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("settings", String.join(", ", settings));
        payload.put("alias", p.path("alias").isNull() ? "-" : p.path("alias").asString("-"));
        Recipients to = new Recipients(Set.of(),
                List.of(Audience.role(SystemRoleCodes.TENANT_OWNER, AuthorizationTarget.tenant())));
        tx.executeWithoutResult(s -> notifications.send(new SendRequest(CODE, "core", to, payload,
                "saas.sso_setting", changeId, "/saas/security/sso", "sso-setting:" + changeId, null)));
    }
}
