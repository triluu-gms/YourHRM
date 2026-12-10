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
 * The session summary of a platform support grant (US-SAAS-016, BR-SAAS-037): {@code saas.SupportGrantEnded} from
 * the event bus becomes a notification to the tenant users who oversee operator access (holders of
 * {@code saas.operator_access_log.view}, tenant-wide): ticket, operator, why it ended and what was done (counts
 * only; the detail is in the operator access log behind the link). Deduplicated per grant.
 */
@Component
class SupportSessionSummaryNotifier implements BusConsumer {

    static final String NAME = "core.SupportSessionSummary";
    static final String EVENT_TYPE = "saas.SupportGrantEnded";
    /** Notification event code. */
    static final String SESSION_ENDED = "core.SupportSessionEnded";
    /** SaaS permission of the operator access log (owner SaaS; a string, Core does not depend on SaaS). */
    static final String ACCESS_LOG_VIEW = "saas.operator_access_log.view";

    private final Notifications notifications;
    private final JsonMapper json;
    private final TransactionTemplate tx;

    SupportSessionSummaryNotifier(Notifications notifications, JsonMapper json,
            PlatformTransactionManager transactionManager) {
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
        UUID grantId = UUID.fromString(p.path("supportGrantId").asString());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ticketRef", p.path("ticketRef").asString(""));
        payload.put("operatorName", p.path("operatorName").asString(""));
        payload.put("endReason", p.path("endReason").asString(""));
        payload.put("requests", p.path("requests").asLong(0));
        payload.put("changes", p.path("changes").asLong(0));
        payload.put("exports", p.path("exports").asLong(0));
        tx.executeWithoutResult(s -> notifications.send(new SendRequest(SESSION_ENDED, "core",
                new Recipients(Set.of(), List.of(Audience.permission(ACCESS_LOG_VIEW, AuthorizationTarget.tenant()))),
                payload, "saas.support_grant", grantId, "/settings/support-access/" + grantId,
                "support-ended:" + grantId, null)));
    }
}
