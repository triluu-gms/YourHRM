package vn.yourhrm.saas.internal.application.integration;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.domain.integration.WebhookEvents;
import vn.yourhrm.saas.internal.domain.integration.WebhookEvents.PublicEvent;
import vn.yourhrm.saas.internal.infra.SaasInbox;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.integration.WebhookStore;
import vn.yourhrm.saas.internal.infra.integration.WebhookStore.Subscription;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@code saas.Webhooks} (BR-SAAS-058): turns the internal events of the catalogue ({@link WebhookEvents}) into one
 * PENDING delivery per ACTIVE subscription of the tenant that names the public type and, when it filters by legal
 * entity, covers the event's. Opening-balance loads ({@code initialLoad}) and platform-wide events publish nothing.
 * SaaS reads only the event payload (no other schema); the delivery body carries ids only (D-dev4-05).
 */
@Component
class WebhookConsumer implements BusConsumer {

    static final String NAME = "saas.Webhooks";

    private final SaasInbox inbox;
    private final WebhookStore store;
    private final WebhookService webhooks;
    private final JsonMapper json;

    WebhookConsumer(SaasInbox inbox, WebhookStore store, WebhookService webhooks, JsonMapper json) {
        this.inbox = inbox;
        this.store = store;
        this.webhooks = webhooks;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return WebhookEvents.sourceTypes();
    }

    @Override
    @SaasTransactional
    public void handle(BusEvent event) {
        if (event.global() || event.initialLoad()) {
            return;
        }
        inbox.handle(NAME, event.eventId(), event.eventType(), () -> apply(event));
    }

    private boolean apply(BusEvent event) {
        JsonNode p = json.readTree(event.payload());
        Optional<PublicEvent> mapped = WebhookEvents.map(event.eventType(), new WebhookEvents.Source() {
            @Override
            public String text(String field) {
                JsonNode n = p.path(field);
                return n.isMissingNode() || n.isNull() ? null : n.asString();
            }

            @Override
            public UUID uuid(String field) {
                String s = text(field);
                try {
                    return s == null || s.isBlank() ? null : UUID.fromString(s);
                } catch (IllegalArgumentException e) {
                    return null;
                }
            }
        });
        if (mapped.isEmpty()) {
            return false;
        }
        PublicEvent e = mapped.get();
        UUID le = e.legalEntityId() != null ? e.legalEntityId() : event.legalEntityId();
        UUID tenant = TenantContext.current().tenantId();
        String body = webhooks.payload(event.eventId(), e, event.occurredAt());
        boolean any = false;
        for (Subscription s : store.activeFor(e.type())) {
            if (!s.legalEntityIds().isEmpty() && (le == null || !s.legalEntityIds().contains(le))) {
                continue;
            }
            any |= store.enqueue(tenant, s.id(), event.eventId(), e.type(), event.eventType(), body).isPresent();
        }
        return any;
    }
}
