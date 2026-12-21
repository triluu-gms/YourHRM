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
 * {@code saas.BreakGlassAccessOpened} at approval) and, when it ends, the session summary
 * ({@code saas.BreakGlassAccessEnded}, D-dev3-05): a notification to the Tenant Owner and the holders of
 * {@code saas.operator_access_log.view}, tenant-wide. Deduplicated per request and kind.
 */
@Component
class BreakGlassNotifier implements BusConsumer {

    static final String NAME = "core.BreakGlassNotice";
    static final String EVENT_TYPE = "saas.BreakGlassAccessOpened";
    /** The access ended: session summary (D-dev3-05). */
    static final String ENDED_EVENT_TYPE = "saas.BreakGlassAccessEnded";
    /** Notification event codes. */
    static final String OPENED = "core.BreakGlassOpened";
    static final String ENDED = "core.BreakGlassEnded";
    /** Core's owner role: D-dev3-05 names the Tenant Owner next to the tenant's operator-access overseers. */
    static final String OWNER_ROLE = "TENANT_OWNER";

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
        return Set.of(EVENT_TYPE, ENDED_EVENT_TYPE);
    }

    @Override
    public void handle(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        UUID requestId = UUID.fromString(p.path("requestId").asString());
        boolean ended = ENDED_EVENT_TYPE.equals(event.eventType());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("incidentRef", p.path("incidentRef").asString(""));
        payload.put("operatorName", p.path("operatorName").asString(""));
        if (ended) {
            payload.put("endReason", p.path("endReason").asString(""));
            payload.put("requests", p.path("requests").asLong(0));
            payload.put("changes", p.path("changes").asLong(0));
            payload.put("exports", p.path("exports").asLong(0));
        } else {
            payload.put("reason", p.path("reason").asString(""));
            payload.put("approverName", p.path("approverName").asString(""));
            payload.put("accessMode", p.path("accessMode").asString(""));
            payload.put("validTo", p.path("validTo").asString(""));
        }
        // Tenant Owner + the tenant's overseers of operator access (Tenant Admin / DPO), D-dev3-05
        Recipients to = new Recipients(Set.of(), List.of(
                Audience.role(OWNER_ROLE, AuthorizationTarget.tenant()),
                Audience.permission(SupportSessionSummaryNotifier.ACCESS_LOG_VIEW, AuthorizationTarget.tenant())));
        tx.executeWithoutResult(s -> notifications.send(new SendRequest(ended ? ENDED : OPENED, "core", to,
                payload, "saas.break_glass_request", requestId, "/settings/support-access",
                (ended ? "break-glass-ended:" : "break-glass:") + requestId, null)));
    }
}
