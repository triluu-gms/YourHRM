package vn.yourhrm.saas.internal.infra.integration;

import static vn.yourhrm.saas.internal.infra.integration.ApiClientStore.instant;
import static vn.yourhrm.saas.internal.infra.integration.ApiClientStore.strings;
import static vn.yourhrm.saas.internal.infra.integration.ApiClientStore.textArray;
import static vn.yourhrm.saas.internal.infra.integration.ApiClientStore.ts;
import static vn.yourhrm.saas.internal.infra.integration.ApiClientStore.uuidArray;
import static vn.yourhrm.saas.internal.infra.integration.ApiClientStore.uuids;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * Webhook subscriptions, deliveries, the attempt log ({@code saas.webhook_*}) and the {@code webhook.Deliver} jobs of
 * queue {@code webhook} (pointer payload {@code {delivery_id}}). Tenant statements need the tenant bound (RLS).
 */
@Repository
public class WebhookStore {

    public static final String QUEUE = "webhook";
    public static final String JOB_TYPE = "webhook.Deliver";

    public record Subscription(UUID tenantId, UUID id, String name, String url, List<String> eventTypes,
            List<UUID> legalEntityIds, String secretLast4, String status, UUID apiClientId, Instant createdAt,
            Instant updatedAt) {
    }

    public record Delivery(UUID id, UUID subscriptionId, UUID eventId, String eventType, String sourceEventType,
            String payload, String status, int attempts, int replays, UUID jobId, Instant nextAttemptAt,
            Instant lastAttemptAt, Integer lastHttpStatus, String lastError, Instant deliveredAt, Instant createdAt) {
    }

    public record Attempt(int attemptNo, Instant attemptedAt, Integer httpStatus, Integer durationMs, String error) {
    }

    public record Job(UUID tenantId, UUID id, int attempts, String payload) {
    }

    private static final String SUB_COLUMNS = """
            tenant_id, id, name, url, event_types, legal_entity_ids, secret_last4, status, api_client_id, created_at,
            updated_at""";
    private static final String DELIVERY_COLUMNS = """
            id, subscription_id, event_id, event_type, source_event_type, payload::text, status, attempts, replays,
            job_id, next_attempt_at, last_attempt_at, last_http_status, last_error, delivered_at, created_at""";

    private final SaasDb saas;

    public WebhookStore(SaasDb saas) {
        this.saas = saas;
    }

    // ---------------------------------------------------------------- subscriptions

    public void insert(UUID tenantId, UUID id, String name, String url, List<String> eventTypes,
            List<UUID> legalEntityIds, byte[] secretEnc, String last4, UUID apiClientId, UUID userId) {
        saas.jdbc().sql("""
                        insert into saas.webhook_subscription (tenant_id, id, name, url, event_types, legal_entity_ids,
                               secret_enc, secret_last4, api_client_id, created_by, updated_by)
                        values (:t, :id, :n, :u, cast(:e as text[]), cast(:le as uuid[]), :s, :l4, :c, :by, :by)""")
                .param("t", tenantId).param("id", id).param("n", name).param("u", url).param("e", textArray(eventTypes))
                .param("le", uuidArray(legalEntityIds)).param("s", secretEnc).param("l4", last4).param("c", apiClientId)
                .param("by", userId).update();
    }

    /** Not DELETED, newest first; {@code apiClientId} non-null = only the subscriptions of that client. */
    public List<Subscription> list(UUID apiClientId) {
        return saas.jdbc().sql("select " + SUB_COLUMNS + " from saas.webhook_subscription where status <> 'DELETED'"
                        + " and (cast(:c as uuid) is null or api_client_id = :c) order by created_at desc")
                .param("c", apiClientId).query(WebhookStore::subscription).list();
    }

    public Optional<Subscription> find(UUID id) {
        return saas.jdbc().sql("select " + SUB_COLUMNS + " from saas.webhook_subscription where id = :id"
                        + " and status <> 'DELETED'")
                .param("id", id).query(WebhookStore::subscription).optional();
    }

    public int countLive() {
        return saas.jdbc().sql("select count(*) from saas.webhook_subscription where status <> 'DELETED'")
                .query(Integer.class).single();
    }

    public void update(UUID id, String name, String url, List<String> eventTypes, List<UUID> legalEntityIds,
            String status, UUID userId) {
        saas.jdbc().sql("""
                        update saas.webhook_subscription set name = :n, url = :u, event_types = cast(:e as text[]),
                               legal_entity_ids = cast(:le as uuid[]), status = :s, updated_at = now(),
                               updated_by = :by, version = version + 1
                         where id = :id and status <> 'DELETED'""")
                .param("n", name).param("u", url).param("e", textArray(eventTypes))
                .param("le", uuidArray(legalEntityIds)).param("s", status).param("by", userId).param("id", id)
                .update();
    }

    public void rotateSecret(UUID id, byte[] secretEnc, String last4, UUID userId) {
        saas.jdbc().sql("""
                        update saas.webhook_subscription set secret_enc = :s, secret_last4 = :l4, updated_at = now(),
                               updated_by = :by, version = version + 1
                         where id = :id and status <> 'DELETED'""")
                .param("s", secretEnc).param("l4", last4).param("by", userId).param("id", id).update();
    }

    /** DELETED; pending deliveries are CANCELLED (their jobs find them so and finish). */
    public void delete(UUID id, UUID userId) {
        saas.jdbc().sql("""
                        update saas.webhook_subscription set status = 'DELETED', updated_at = now(), updated_by = :by,
                               version = version + 1
                         where id = :id and status <> 'DELETED'""")
                .param("by", userId).param("id", id).update();
        saas.jdbc().sql("""
                        update saas.webhook_delivery set status = 'CANCELLED', next_attempt_at = null
                         where subscription_id = :id and status = 'PENDING'""")
                .param("id", id).update();
    }

    public Optional<byte[]> secret(UUID id) {
        return saas.jdbc().sql("select secret_enc from saas.webhook_subscription where id = :id")
                .param("id", id).query((rs, n) -> rs.getBytes(1)).optional();
    }

    /** ACTIVE subscriptions of the bound tenant to {@code eventType}. */
    public List<Subscription> activeFor(String eventType) {
        return saas.jdbc().sql("select " + SUB_COLUMNS + " from saas.webhook_subscription where status = 'ACTIVE'"
                        + " and :e = any(event_types)")
                .param("e", eventType).query(WebhookStore::subscription).list();
    }

    // ---------------------------------------------------------------- deliveries

    /** A PENDING delivery and its first job; empty when this event already has one for the subscription. */
    public Optional<UUID> enqueue(UUID tenantId, UUID subscriptionId, UUID eventId, String eventType,
            String sourceEventType, String payloadJson) {
        Optional<UUID> id = saas.jdbc().sql("""
                        insert into saas.webhook_delivery (tenant_id, subscription_id, event_id, event_type,
                               source_event_type, payload, next_attempt_at)
                        values (:t, :s, :e, :type, :src, cast(:p as jsonb), now())
                        on conflict (tenant_id, subscription_id, event_id) do nothing
                        returning id""")
                .param("t", tenantId).param("s", subscriptionId).param("e", eventId).param("type", eventType)
                .param("src", sourceEventType).param("p", payloadJson).query(UUID.class).optional();
        id.ifPresent(d -> newJob(tenantId, d, d.toString()));
        return id;
    }

    private void newJob(UUID tenantId, UUID deliveryId, String idempotencyKey) {
        UUID job = saas.jdbc().sql("""
                        insert into saas.job (tenant_id, queue, job_type, priority, payload, idempotency_key)
                        values (:t, :q, :type, 5, jsonb_build_object('delivery_id', cast(:d as text)), :k)
                        returning id""")
                .param("t", tenantId).param("q", QUEUE).param("type", JOB_TYPE).param("d", deliveryId)
                .param("k", idempotencyKey).query(UUID.class).single();
        saas.jdbc().sql("update saas.webhook_delivery set job_id = :j where id = :d").param("j", job)
                .param("d", deliveryId).update();
    }

    public Optional<Delivery> delivery(UUID id) {
        return saas.jdbc().sql("select " + DELIVERY_COLUMNS + " from saas.webhook_delivery where id = :id")
                .param("id", id).query(WebhookStore::delivery).optional();
    }

    public List<Delivery> deliveries(UUID subscriptionId, String status, int limit) {
        return saas.jdbc().sql("select " + DELIVERY_COLUMNS + " from saas.webhook_delivery"
                        + " where (cast(:s as uuid) is null or subscription_id = :s)"
                        + " and (cast(:st as text) is null or status = :st)"
                        + " order by created_at desc, id desc limit :n")
                .param("s", subscriptionId).param("st", status).param("n", limit)
                .query(WebhookStore::delivery).list();
    }

    public List<Attempt> attempts(UUID deliveryId) {
        return saas.jdbc().sql("""
                        select attempt_no, attempted_at, http_status, duration_ms, error from saas.webhook_attempt
                         where delivery_id = :d order by attempt_no""")
                .param("d", deliveryId)
                .query((rs, n) -> new Attempt(rs.getInt(1), instant(rs.getTimestamp(2)),
                        (Integer) rs.getObject(3), (Integer) rs.getObject(4), rs.getString(5)))
                .list();
    }

    /** One attempt: logged; the delivery SUCCEEDED, DEAD or still PENDING until {@code nextAttemptAt}. */
    public void recordAttempt(UUID tenantId, UUID deliveryId, int attemptNo, Integer httpStatus, int durationMs,
            String error, String status, Instant nextAttemptAt) {
        saas.jdbc().sql("""
                        insert into saas.webhook_attempt (tenant_id, delivery_id, attempt_no, http_status, duration_ms,
                               error)
                        values (:t, :d, :no, :h, :ms, :e)""")
                .param("t", tenantId).param("d", deliveryId).param("no", attemptNo).param("h", httpStatus)
                .param("ms", durationMs).param("e", error).update();
        saas.jdbc().sql("""
                        update saas.webhook_delivery
                           set attempts = :no, last_attempt_at = now(), last_http_status = :h, last_error = :e,
                               status = :s, next_attempt_at = :next,
                               delivered_at = case when :s = 'SUCCEEDED' then now() else delivered_at end
                         where id = :d""")
                .param("no", attemptNo).param("h", httpStatus).param("e", error).param("s", status)
                .param("next", ts(nextAttemptAt)).param("d", deliveryId).update();
    }

    public void cancel(UUID deliveryId, String reason) {
        saas.jdbc().sql("""
                        update saas.webhook_delivery set status = 'CANCELLED', next_attempt_at = null, last_error = :e
                         where id = :d and status = 'PENDING'""")
                .param("e", reason).param("d", deliveryId).update();
    }

    /** A DEAD (or CANCELLED of a live subscription) delivery is PENDING again with a fresh job. */
    public void replay(UUID tenantId, UUID deliveryId) {
        int replays = saas.jdbc().sql("""
                        update saas.webhook_delivery set status = 'PENDING', replays = replays + 1,
                               next_attempt_at = now()
                         where id = :d returning replays""")
                .param("d", deliveryId).query(Integer.class).single();
        newJob(tenantId, deliveryId, deliveryId + ":r" + replays);
    }

    // ---------------------------------------------------------------- jobs

    public List<Job> claim(String worker, int limit, int tenantCap) {
        return saas.jdbc().sql("select tenant_id, id, attempts, payload::text from saas.claim_jobs(:q, :w, :n, :cap)")
                .param("q", QUEUE).param("w", worker).param("n", limit).param("cap", tenantCap)
                .query((rs, n) -> new Job(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                        rs.getString(4)))
                .list();
    }

    public void finishJob(UUID tenantId, UUID jobId, String state, String error) {
        saas.jdbc().sql("""
                        update saas.job set state = :s, finished_at = now(), last_error = :e
                         where tenant_id = :t and id = :id""")
                .param("s", state).param("e", error).param("t", tenantId).param("id", jobId).update();
    }

    public void retryJob(UUID tenantId, UUID jobId, Instant retryAt, String error) {
        saas.jdbc().sql("""
                        update saas.job set state = 'READY', not_before = :at, last_error = :e
                         where tenant_id = :t and id = :id""")
                .param("at", ts(retryAt)).param("e", error).param("t", tenantId).param("id", jobId).update();
    }

    // ---------------------------------------------------------------- mapping

    static Subscription subscription(ResultSet rs, int n) throws SQLException {
        return new Subscription(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), strings(rs.getArray(5)), uuids(rs.getArray(6)), rs.getString(7), rs.getString(8),
                rs.getObject(9, UUID.class), instant(rs.getTimestamp(10)), instant(rs.getTimestamp(11)));
    }

    static Delivery delivery(ResultSet rs, int n) throws SQLException {
        return new Delivery(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getInt(8), rs.getInt(9),
                rs.getObject(10, UUID.class), instant(rs.getTimestamp(11)), instant(rs.getTimestamp(12)),
                (Integer) rs.getObject(13), rs.getString(14), instant(rs.getTimestamp(15)),
                instant(rs.getTimestamp(16)));
    }
}
