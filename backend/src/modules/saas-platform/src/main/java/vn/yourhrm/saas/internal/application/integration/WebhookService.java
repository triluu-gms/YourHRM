package vn.yourhrm.saas.internal.application.integration;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.domain.integration.WebhookEvents;
import vn.yourhrm.saas.internal.domain.integration.WebhookEvents.PublicEvent;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.integration.SecretEnvelope;
import vn.yourhrm.saas.internal.infra.integration.WebhookStore;
import vn.yourhrm.saas.internal.infra.integration.WebhookStore.Attempt;
import vn.yourhrm.saas.internal.infra.integration.WebhookStore.Delivery;
import vn.yourhrm.saas.internal.infra.integration.WebhookStore.Subscription;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Webhook subscriptions of a tenant (BR-SAAS-058): registered by the Tenant Admin, or by an API client holding
 * {@code webhooks:write} through the public API. The signing secret ({@code whsec_…}, 256 random bits) is shown once
 * and kept envelope-encrypted under the tenant's keyring; every body is signed
 * {@code X-YourHRM-Signature: t=<unix seconds>,v1=<hex HMAC-SHA256(secret, t + "." + body)>}. Also the delivery log,
 * the dead-letter list, replay and a test ping. Every subscription change is row-audited.
 */
@Service
public class WebhookService {

    public static final int MAX_SUBSCRIPTIONS = 20;
    public static final String SIGNATURE_HEADER = "X-YourHRM-Signature";

    public record NewSubscription(String name, String url, List<String> eventTypes, List<UUID> legalEntityIds) {
    }

    public record Change(String name, String url, List<String> eventTypes, List<UUID> legalEntityIds,
            String status) {
    }

    /** The one-time answer of a create / rotation: {@code secret} is never shown again. */
    public record Issued(Subscription subscription, String secret) {
    }

    public record DeliveryDetail(Delivery delivery, List<Attempt> attempts) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final WebhookStore store;
    private final SecretEnvelope envelope;
    private final OutboundUrlPolicy urls;
    private final JsonMapper json;

    public WebhookService(WebhookStore store, SecretEnvelope envelope, OutboundUrlPolicy urls, JsonMapper json) {
        this.store = store;
        this.envelope = envelope;
        this.urls = urls;
        this.json = json;
    }

    public List<WebhookEvents.EventType> eventTypes() {
        return WebhookEvents.subscribable();
    }

    @SaasTransactional(readOnly = true)
    public List<Subscription> list(UUID apiClientId) {
        return store.list(apiClientId);
    }

    @SaasTransactional(readOnly = true)
    public Subscription get(UUID id, UUID apiClientId) {
        return owned(id, apiClientId);
    }

    @SaasTransactional
    public Issued create(NewSubscription n, UUID apiClientId) {
        if (n == null) {
            throw ApiException.unprocessable("invalid-request", "A body is required");
        }
        String name = name(n.name());
        String url = urls.validate(n.url());
        List<String> types = types(n.eventTypes());
        if (store.countLive() >= MAX_SUBSCRIPTIONS) {
            throw ApiException.conflict("too-many-webhooks", "A tenant may hold at most " + MAX_SUBSCRIPTIONS
                    + " webhook subscriptions");
        }
        TenantContext ctx = TenantContext.current();
        UUID id = Ids.newId();
        String secret = newSecret();
        store.insert(ctx.tenantId(), id, name, url, types, distinct(n.legalEntityIds()),
                envelope.seal(ctx.tenantId(), context(id), secret), secret.substring(secret.length() - 4),
                apiClientId, ctx.userAccountId());
        return new Issued(store.find(id).orElseThrow(), secret);
    }

    @SaasTransactional
    public Subscription update(UUID id, Change ch, UUID apiClientId) {
        Subscription s = owned(id, apiClientId);
        if (ch == null) {
            throw ApiException.unprocessable("invalid-request", "A body is required");
        }
        String status = ch.status() == null ? s.status() : ch.status();
        if (!Set.of("ACTIVE", "PAUSED").contains(status)) {
            throw ApiException.unprocessable("invalid-status", "status is ACTIVE or PAUSED");
        }
        store.update(id, ch.name() == null ? s.name() : name(ch.name()),
                ch.url() == null ? s.url() : urls.validate(ch.url()),
                ch.eventTypes() == null ? s.eventTypes() : types(ch.eventTypes()),
                ch.legalEntityIds() == null ? s.legalEntityIds() : distinct(ch.legalEntityIds()), status,
                TenantContext.current().userAccountId());
        return store.find(id).orElseThrow();
    }

    @SaasTransactional
    public Issued rotateSecret(UUID id, UUID apiClientId) {
        owned(id, apiClientId);
        TenantContext ctx = TenantContext.current();
        String secret = newSecret();
        store.rotateSecret(id, envelope.seal(ctx.tenantId(), context(id), secret),
                secret.substring(secret.length() - 4), ctx.userAccountId());
        return new Issued(store.find(id).orElseThrow(), secret);
    }

    @SaasTransactional
    public void delete(UUID id, UUID apiClientId) {
        owned(id, apiClientId);
        store.delete(id, TenantContext.current().userAccountId());
    }

    /** Queues a {@code webhook.test} delivery to the subscription (whatever its event types). */
    @SaasTransactional
    public Delivery test(UUID id) {
        Subscription s = owned(id, null);
        UUID eventId = Ids.newId();
        PublicEvent e = new PublicEvent(WebhookEvents.TEST, null, Map.of("subscriptionId", s.id().toString()));
        UUID delivery = store.enqueue(TenantContext.current().tenantId(), s.id(), eventId, e.type(), null,
                payload(eventId, e, Instant.now())).orElseThrow();
        return store.delivery(delivery).orElseThrow();
    }

    @SaasTransactional(readOnly = true)
    public List<Delivery> deliveries(UUID subscriptionId, String status, int limit) {
        if (subscriptionId != null) {
            owned(subscriptionId, null);
        }
        if (status != null && !Set.of("PENDING", "SUCCEEDED", "DEAD", "CANCELLED").contains(status)) {
            throw ApiException.unprocessable("invalid-status", "Unknown delivery status " + status);
        }
        return store.deliveries(subscriptionId, status, Math.max(1, Math.min(limit, 500)));
    }

    @SaasTransactional(readOnly = true)
    public DeliveryDetail delivery(UUID deliveryId) {
        Delivery d = store.delivery(deliveryId).orElseThrow(() -> ApiException.notFound("webhook delivery",
                deliveryId));
        return new DeliveryDetail(d, store.attempts(deliveryId));
    }

    /** A DEAD or CANCELLED delivery of a live subscription is sent again (attempt counter continues). */
    @SaasTransactional
    public Delivery replay(UUID deliveryId) {
        Delivery d = store.delivery(deliveryId).orElseThrow(() -> ApiException.notFound("webhook delivery",
                deliveryId));
        if (!Set.of("DEAD", "CANCELLED").contains(d.status())) {
            throw ApiException.conflict("delivery-not-replayable", "Only a dead or cancelled delivery is replayed");
        }
        if (store.find(d.subscriptionId()).isEmpty()) {
            throw ApiException.conflict("webhook-deleted", "The subscription was deleted");
        }
        store.replay(TenantContext.current().tenantId(), deliveryId);
        return store.delivery(deliveryId).orElseThrow();
    }

    // ---------------------------------------------------------------- delivery helpers (consumer, worker)

    /** Version of the delivery body layout (D-dev4-05); raised on an incompatible change. */
    public static final int SCHEMA_VERSION = 1;

    /** The thin JSON body of a delivery (D-dev4-05): ids only, with the legal entity and the schema version. */
    public String payload(UUID eventId, PublicEvent e, Instant occurredAt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", eventId.toString());
        body.put("type", e.type());
        body.put("occurredAt", occurredAt.toString());
        body.put("apiVersion", "v1");
        body.put("schemaVersion", SCHEMA_VERSION);
        if (e.legalEntityId() != null) {
            body.put("legalEntityId", e.legalEntityId().toString());
        }
        body.put("data", e.data());
        return json.writeValueAsString(body);
    }

    /** The plain signing secret of a subscription of the bound tenant (worker only, never logged). */
    String secretOf(UUID subscriptionId) {
        byte[] sealed = store.secret(subscriptionId).orElseThrow();
        return envelope.open(TenantContext.current().tenantId(), context(subscriptionId), sealed);
    }

    /** {@code t=<unix>,v1=<hex HMAC-SHA256(secret, t.body)>}. */
    public static String signature(String secret, long unixSeconds, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] sig = mac.doFinal((unixSeconds + "." + body).getBytes(StandardCharsets.UTF_8));
            return "t=" + unixSeconds + ",v1=" + HexFormat.of().formatHex(sig);
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- helpers

    private Subscription owned(UUID id, UUID apiClientId) {
        Subscription s = store.find(id).orElseThrow(() -> ApiException.notFound("webhook", id));
        if (apiClientId != null && !apiClientId.equals(s.apiClientId())) {
            throw ApiException.notFound("webhook", id);       // an API client manages only its own subscriptions
        }
        return s;
    }

    private static String context(UUID id) {
        return "saas.webhook_subscription|" + id + "|secret";
    }

    private static String name(String name) {
        if (name == null || name.isBlank() || name.strip().length() > 120) {
            throw ApiException.unprocessable("name-required", "A name of at most 120 characters is required");
        }
        return name.strip();
    }

    private static List<String> types(List<String> types) {
        if (types == null || types.isEmpty()) {
            throw ApiException.unprocessable("event-types-required", "At least one event type is required");
        }
        Set<String> unknown = WebhookEvents.unknown(types);
        if (!unknown.isEmpty()) {
            throw ApiException.unprocessable("unknown-event-type", "Unknown event types: " + unknown,
                    Map.of("eventTypes", List.copyOf(unknown)));
        }
        return List.copyOf(new LinkedHashSet<>(types));
    }

    private static List<UUID> distinct(List<UUID> ids) {
        return ids == null ? List.of() : List.copyOf(new LinkedHashSet<>(ids));
    }

    private static String newSecret() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return "whsec_" + Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }
}
