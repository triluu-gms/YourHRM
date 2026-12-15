package vn.yourhrm.core.internal.application;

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
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * Tells the tenant that vendor staff opened break-glass access to it (BR-SAAS-036: within 24 h; SaaS publishes
 * {@code saas.BreakGlassAccessOpened} at approval): a notification to the holders of
 * {@code saas.operator_access_log.view}, tenant-wide, with incident, requester, approver, mode and window. Deduplicated
 * per request.
 */
@Component
class BreakGlassNotifier implements BusConsumer {

    static final String NAME = "core.BreakGlassNotice";
    static final String EVENT_TYPE = "saas.BreakGlassAccessOpened";
    /** Notification event code. */
    static final String OPENED = "core.BreakGlassOpened";

    private final Notifications notifications;
    private final JsonMapper json;
    private final TransactionTemplate tx;

    BreakGlassNotifier(Notifications notifications, JsonMapper json, PlatformTransactionManager transactionManager) {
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
        UUID requestId = UUID.fromString(p.path("requestId").asString());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("incidentRef", p.path("incidentRef").asString(""));
        payload.put("reason", p.path("reason").asString(""));
        payload.put("operatorName", p.path("operatorName").asString(""));
        payload.put("approverName", p.path("approverName").asString(""));
        payload.put("accessMode", p.path("accessMode").asString(""));
        payload.put("validTo", p.path("validTo").asString(""));
        tx.executeWithoutResult(s -> notifications.send(new SendRequest(OPENED, "core",
                new Recipients(Set.of(), List.of(Audience.permission(SupportSessionSummaryNotifier.ACCESS_LOG_VIEW,
                        AuthorizationTarget.tenant()))),
                payload, "saas.break_glass_request", requestId, "/settings/support-access",
                "break-glass:" + requestId, null)));
    }
}
