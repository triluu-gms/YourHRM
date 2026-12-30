package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.bus.DeliveryWorker;
import vn.yourhrm.saas.internal.application.bus.OutboxRelay;
import vn.yourhrm.saas.internal.application.integration.WebhookService;
import vn.yourhrm.saas.internal.application.integration.WebhookWorker;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Webhooks (BR-SAAS-058): an internal event of the catalogue becomes a thin, HMAC-signed delivery to each matching
 * subscription of the event's tenant only; failures are retried with back-off, parked DEAD after the last attempt
 * and replayable; paused subscriptions and other legal entities receive nothing; API clients manage their own
 * subscriptions through the public API with an idempotency key.
 */
class WebhookIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    @Autowired
    OutboxRelay relay;

    @Autowired
    DeliveryWorker busWorker;

    @Autowired
    WebhookWorker worker;

    record Received(Map<String, String> headers, String body) {
    }

    HttpServer server;
    final List<Received> received = new CopyOnWriteArrayList<>();
    final AtomicInteger answer = new AtomicInteger(200);

    @BeforeEach
    void startReceiver() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/hook", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            received.add(new Received(Map.of("event", String.valueOf(ex.getRequestHeaders().getFirst("X-YourHRM-Event")),
                    "signature", String.valueOf(ex.getRequestHeaders().getFirst(WebhookService.SIGNATURE_HEADER)),
                    "delivery", String.valueOf(ex.getRequestHeaders().getFirst("X-YourHRM-Delivery"))), body));
            ex.sendResponseHeaders(answer.get(), -1);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stopReceiver() {
        server.stop(0);
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";
    }

    record World(UUID tenant, UUID le1, UUID le2, TestUser admin) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID le1 = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        TestUser admin = PPL.userWith(tenant, "TENANT", List.of(), SaasPermissions.WEBHOOK_VIEW,
                SaasPermissions.WEBHOOK_UPDATE, SaasPermissions.API_CLIENT_VIEW, SaasPermissions.API_CLIENT_UPDATE);
        return new World(tenant, le1, le2, admin);
    }

    ResultActions subscribe(TestUser admin, String json) throws Exception {
        return mvc.perform(post("/api/v1/saas/webhooks").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    /** Creates a subscription; returns {id, secret}. */
    String[] subscription(TestUser admin, String events, String extra) throws Exception {
        String body = subscribe(admin, "{\"name\":\"HRIS\",\"url\":\"" + url() + "\",\"eventTypes\":[" + events + "]"
                + (extra == null ? "" : "," + extra) + "}").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return new String[] {JsonPath.read(body, "$.subscription.id"), JsonPath.read(body, "$.secret")};
    }

    UUID hired(UUID tenant, UUID le) {
        UUID event = UUID.randomUUID();
        UUID employment = UUID.randomUUID();
        ADMIN.update("""
                insert into hr.outbox_event (tenant_id, id, legal_entity_id, aggregate_type, aggregate_id, event_type,
                       payload)
                values (?, ?, ?, 'employment', ?, 'people.EmployeeHired',
                        jsonb_build_object('tenantId', ?::text, 'legalEntityId', ?::text, 'employmentId', ?::text,
                                           'personId', gen_random_uuid()::text, 'effectiveDate', '2027-01-04',
                                           'fullName', 'Nguyễn Văn A'))""",
                tenant, event, le, employment, tenant.toString(), le.toString(), employment.toString());
        return employment;
    }

    void deliverEvents() {
        for (int i = 0; i < 3; i++) {
            relay.drain(1000);
            busWorker.drain(1000);
        }
    }

    Map<String, Object> deliveryOf(UUID tenant, String subscriptionId) {
        return ADMIN.queryForMap("select * from saas.webhook_delivery where tenant_id = ? and subscription_id = ?::uuid"
                + " order by created_at desc limit 1", tenant, subscriptionId);
    }

    @Test
    void anEventIsSignedAndDeliveredToTheTenantsSubscriptionsOnly() throws Exception {
        World a = world("wh-a");
        World b = world("wh-b");
        String[] subA = subscription(a.admin(), "\"employee.created\"", null);
        String[] subB = subscription(b.admin(), "\"employee.created\"", null);
        String[] leaveOnly = subscription(a.admin(), "\"leave.approved\"", null);
        String[] le2Only = subscription(a.admin(), "\"employee.created\"", "\"legalEntityIds\":[\"" + a.le2() + "\"]");

        UUID employment = hired(a.tenant(), a.le1());
        deliverEvents();
        assertThat(worker.drain(100)).isEqualTo(1);

        assertThat(received).hasSize(1);
        Received r = received.getFirst();
        assertThat(r.headers().get("event")).isEqualTo("employee.created");
        // thin payload: ids and the API path, never a name (D-dev4-05)
        assertThat(r.body()).contains(employment.toString()).contains("/employees/" + employment)
                .doesNotContain("Nguyễn");
        assertThat(JsonPath.<Integer>read(r.body(), "$.schemaVersion")).isEqualTo(WebhookService.SCHEMA_VERSION);
        assertThat(JsonPath.<String>read(r.body(), "$.legalEntityId")).isNotBlank();
        long t = Long.parseLong(r.headers().get("signature").substring(2, r.headers().get("signature").indexOf(',')));
        assertThat(r.headers().get("signature")).isEqualTo(WebhookService.signature(subA[1], t, r.body()));
        assertThat(deliveryOf(a.tenant(), subA[0])).containsEntry("status", "SUCCEEDED").containsEntry("attempts", 1)
                .containsEntry("last_http_status", 200);
        // other tenant, other event type, other legal entity: nothing
        assertThat(ADMIN.queryForObject("select count(*) from saas.webhook_delivery where subscription_id in "
                + "(?::uuid, ?::uuid, ?::uuid)", Integer.class, subB[0], leaveOnly[0], le2Only[0])).isZero();
        // tenant B cannot see A's subscription
        mvc.perform(get("/api/v1/saas/webhooks/" + subA[0]).with(as(b.admin()))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/saas/webhooks").with(as(a.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].secret").doesNotExist());
        // the delivery log
        String deliveryId = deliveryOf(a.tenant(), subA[0]).get("id").toString();
        mvc.perform(get("/api/v1/saas/webhooks/deliveries/" + deliveryId).with(as(a.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.attempts.length()").value(1))
                .andExpect(jsonPath("$.attempts[0].httpStatus").value(200));
        // the secret is row-audited only as changed
        String change = ADMIN.queryForObject("""
                select change::text from audit.audit_event where tenant_id = ? and object_type = 'webhook_subscription'
                   and object_id = ?::uuid order by occurred_at limit 1""", String.class, a.tenant(), subA[0]);
        assertThat(change).doesNotContain(subA[1]);
    }

    @Test
    void failuresAreRetriedThenDeadAndReplayable() throws Exception {
        World w = world("wh-retry");
        String[] sub = subscription(w.admin(), "\"employee.created\"", null);
        answer.set(500);
        hired(w.tenant(), w.le1());
        deliverEvents();
        worker.drain(100);
        Map<String, Object> d = deliveryOf(w.tenant(), sub[0]);
        assertThat(d).containsEntry("status", "PENDING").containsEntry("attempts", 1)
                .containsEntry("last_http_status", 500);
        // back-off: 1 min, 2 min, 4 min ... capped at 6 h
        assertThat(worker.delayAfter(1)).hasMinutes(1);
        assertThat(worker.delayAfter(3)).hasMinutes(4);
        assertThat(worker.delayAfter(12)).hasHours(6);
        // the whole retry window (without and with jitter, which only lengthens) is at least 24 h (D-dev4-06)
        java.time.Duration window = java.time.Duration.ZERO;
        java.time.Duration jittered = java.time.Duration.ZERO;
        for (int n = 1; n < worker.maxAttempts(); n++) {
            window = window.plus(worker.delayAfter(n));
            jittered = jittered.plus(worker.jitteredDelayAfter(n));
            assertThat(worker.jitteredDelayAfter(n)).isBetween(worker.delayAfter(n),
                    worker.delayAfter(n).multipliedBy(11).dividedBy(10));
        }
        assertThat(window).isGreaterThanOrEqualTo(java.time.Duration.ofHours(24));
        assertThat(jittered).isGreaterThanOrEqualTo(window);
        assertThat(worker.drain(100)).isZero();           // not before the back-off
        for (int i = 1; i < worker.maxAttempts(); i++) {
            ADMIN.update("update saas.job set not_before = now() where tenant_id = ? and queue = 'webhook' "
                    + "and state = 'READY'", w.tenant());
            worker.drain(100);
        }
        d = deliveryOf(w.tenant(), sub[0]);
        assertThat(d).containsEntry("status", "DEAD").containsEntry("attempts", worker.maxAttempts());
        mvc.perform(get("/api/v1/saas/webhooks/deliveries?status=DEAD").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));

        answer.set(204);
        mvc.perform(post("/api/v1/saas/webhooks/deliveries/" + d.get("id") + "/replay").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING"));
        mvc.perform(post("/api/v1/saas/webhooks/deliveries/" + d.get("id") + "/replay").with(as(w.admin())))
                .andExpect(status().isConflict());
        worker.drain(100);
        assertThat(deliveryOf(w.tenant(), sub[0])).containsEntry("status", "SUCCEEDED")
                .containsEntry("attempts", worker.maxAttempts() + 1).containsEntry("replays", 1);
    }

    @Test
    void pausedSubscriptionsValidationTestPingAndDelete() throws Exception {
        World w = world("wh-pause");
        String[] sub = subscription(w.admin(), "\"employee.created\"", null);
        mvc.perform(put("/api/v1/saas/webhooks/" + sub[0]).with(as(w.admin())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"PAUSED\"}")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAUSED"));
        hired(w.tenant(), w.le1());
        deliverEvents();
        assertThat(worker.drain(100)).isZero();
        assertThat(received).isEmpty();

        subscribe(w.admin(), "{\"name\":\"x\",\"url\":\"ftp://example.com/x\",\"eventTypes\":[\"employee.created\"]}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-url"));
        subscribe(w.admin(), "{\"name\":\"x\",\"url\":\"" + url() + "\",\"eventTypes\":[\"salary.leaked\"]}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("unknown-event-type"));
        TestUser viewer = PPL.userWith(w.tenant(), "TENANT", List.of(), SaasPermissions.WEBHOOK_VIEW);
        subscribe(viewer, "{\"name\":\"x\",\"url\":\"" + url() + "\",\"eventTypes\":[\"employee.created\"]}")
                .andExpect(status().isForbidden());

        // test ping of the resumed subscription, with the rotated secret
        mvc.perform(put("/api/v1/saas/webhooks/" + sub[0]).with(as(w.admin())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"ACTIVE\"}")).andExpect(status().isOk());
        String rotated = mvc.perform(post("/api/v1/saas/webhooks/" + sub[0] + "/rotate-secret").with(as(w.admin())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String secret = JsonPath.read(rotated, "$.secret");
        assertThat(secret).isNotEqualTo(sub[1]).startsWith("whsec_");
        mvc.perform(post("/api/v1/saas/webhooks/" + sub[0] + "/test").with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.eventType").value("webhook.test"));
        worker.drain(100);
        assertThat(received).hasSize(1);
        Received r = received.getFirst();
        long t = Long.parseLong(r.headers().get("signature").substring(2, r.headers().get("signature").indexOf(',')));
        assertThat(r.headers().get("signature")).isEqualTo(WebhookService.signature(secret, t, r.body()));

        mvc.perform(delete("/api/v1/saas/webhooks/" + sub[0]).with(as(w.admin()))).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/saas/webhooks/" + sub[0]).with(as(w.admin()))).andExpect(status().isNotFound());
    }

    @Test
    void apiClientsManageTheirOwnSubscriptionsWithAnIdempotencyKey() throws Exception {
        World w = world("wh-api");
        String created = mvc.perform(post("/api/v1/saas/api-clients").with(as(w.admin()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"iPaaS\",\"scopes\":[\"webhooks:write\",\"employees:read\"]}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String key = JsonPath.read(created, "$.apiKey");
        String body = "{\"name\":\"iPaaS hook\",\"url\":\"" + url() + "\",\"eventTypes\":[\"employee.terminated\"]}";

        mvc.perform(post("/api/public/v1/webhooks").header("Authorization", "Bearer " + key)
                .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("idempotency-key-required"));
        String first = mvc.perform(post("/api/public/v1/webhooks").header("Idempotency-Key", "create-hook-0001")
                        .header("Authorization", "Bearer " + key).contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String again = mvc.perform(post("/api/public/v1/webhooks").header("Idempotency-Key", "create-hook-0001")
                        .header("Authorization", "Bearer " + key).contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated()).andExpect(header().string("Idempotent-Replayed", "true"))
                .andReturn().getResponse().getContentAsString();
        assertThat(again).isEqualTo(first);
        mvc.perform(post("/api/public/v1/webhooks").header("Idempotency-Key", "create-hook-0001")
                .header("Authorization", "Bearer " + key).contentType(MediaType.APPLICATION_JSON)
                .content(body.replace("iPaaS hook", "other"))).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("idempotency-key-reused"));
        assertThat(ADMIN.queryForObject("select count(*) from saas.webhook_subscription where tenant_id = ?",
                Integer.class, w.tenant())).isEqualTo(1);

        // the same key in another tenant is another request: keys are kept per tenant and client (D-dev4-14)
        World other = world("wh-api-2");
        String otherKey = JsonPath.read(mvc.perform(post("/api/v1/saas/api-clients").with(as(other.admin()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"iPaaS\",\"scopes\":[\"webhooks:write\"]}"))
                .andReturn().getResponse().getContentAsString(), "$.apiKey");
        String otherFirst = mvc.perform(post("/api/public/v1/webhooks").header("Idempotency-Key", "create-hook-0001")
                        .header("Authorization", "Bearer " + otherKey).contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated()).andExpect(header().doesNotExist("Idempotent-Replayed"))
                .andReturn().getResponse().getContentAsString();
        assertThat(JsonPath.<String>read(otherFirst, "$.subscription.id"))
                .isNotEqualTo(JsonPath.<String>read(first, "$.subscription.id"));
        assertThat(ADMIN.queryForObject("select count(*) from saas.webhook_subscription where tenant_id = ?",
                Integer.class, other.tenant())).isEqualTo(1);

        // the client sees its own subscriptions only; a Tenant Admin subscription is not its business
        subscription(w.admin(), "\"employee.created\"", null);
        mvc.perform(get("/api/public/v1/webhooks").header("Authorization", "Bearer " + key))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].name").value("iPaaS hook"));
        String id = JsonPath.read(first, "$.subscription.id");
        mvc.perform(delete("/api/public/v1/webhooks/" + id).header("Authorization", "Bearer " + key))
                .andExpect(status().isNoContent());

        String readOnly = JsonPath.read(mvc.perform(post("/api/v1/saas/api-clients").with(as(w.admin()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"ro\",\"scopes\":[\"employees:read\"]}"))
                .andReturn().getResponse().getContentAsString(), "$.apiKey");
        mvc.perform(post("/api/public/v1/webhooks").header("Idempotency-Key", "create-hook-0002")
                .header("Authorization", "Bearer " + readOnly).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("insufficient-scope"));
    }
}
