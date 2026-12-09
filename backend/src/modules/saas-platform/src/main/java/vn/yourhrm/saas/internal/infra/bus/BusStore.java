package vn.yourhrm.saas.internal.infra.bus;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * SQL of the Phase-1 event bus: unpublished outbox rows and their delivery jobs (relay, {@link RelayDb}), claiming and
 * finishing {@code bus.Deliver} jobs ({@code saas.job}, {@link SaasDb}). Outbox schemas are interpolated into SQL, so
 * only names matching {@code [a-z]+} are ever accepted.
 */
@Repository
public class BusStore {

    public static final String QUEUE = "events";
    public static final String JOB_TYPE = "bus.Deliver";
    private static final Pattern SCHEMA = Pattern.compile("^[a-z]{2,16}$");

    /** An unpublished outbox row, as the relay needs it. */
    public record OutboxRow(UUID tenantId, UUID id, String createdAt, String eventType, UUID aggregateId) {
    }

    /** A claimed delivery job. {@code payload} is the pointer JSON. */
    public record Job(UUID tenantId, UUID id, int attempts, String payload) {
    }

    private final RelayDb relay;
    private final SaasDb saas;

    public BusStore(RelayDb relay, SaasDb saas) {
        this.relay = relay;
        this.saas = saas;
    }

    public static String checkedSchema(String schema) {
        if (schema == null || !SCHEMA.matcher(schema).matches()) {
            throw new IllegalArgumentException("Not an outbox schema: " + schema);
        }
        return schema;
    }

    // ---------------------------------------------------------------- relay (yhrm_relay)

    public List<OutboxRow> lockUnpublished(String schema, int limit) {
        return relay.jdbc().sql("select tenant_id, id, created_at::text, event_type, aggregate_id from "
                        + checkedSchema(schema) + ".outbox_event where published_at is null"
                        + " order by created_at, id limit :n for update skip locked")
                .param("n", limit)
                .query((rs, n) -> new OutboxRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class)))
                .list();
    }

    /** One {@code bus.Deliver} job per consumer; already enqueued ones are skipped. */
    public int enqueue(String cluster, String schema, OutboxRow row, List<String> consumers) {
        return relay.jdbc().sql("""
                        select saas.enqueue_event_delivery(:t, :cluster, :schema, :id, cast(:created as timestamptz),
                               :type, :agg, cast(:consumers as text[]))""")
                .param("t", row.tenantId()).param("cluster", cluster).param("schema", schema).param("id", row.id())
                .param("created", row.createdAt()).param("type", row.eventType()).param("agg", row.aggregateId())
                .param("consumers", "{" + String.join(",", consumers) + "}")
                .query(Integer.class).single();
    }

    /** One {@code bus.Deliver} job per live tenant and consumer for a global event; existing ones are skipped. */
    public int enqueueFanOut(String cluster, String schema, OutboxRow row, List<String> consumers) {
        return relay.jdbc().sql("""
                        select saas.enqueue_event_fanout(:cluster, :schema, :id, cast(:created as timestamptz), :type,
                               :agg, cast(:consumers as text[]))""")
                .param("cluster", cluster).param("schema", schema).param("id", row.id())
                .param("created", row.createdAt()).param("type", row.eventType()).param("agg", row.aggregateId())
                .param("consumers", "{" + String.join(",", consumers) + "}")
                .query(Integer.class).single();
    }

    public void markPublished(String schema, OutboxRow row) {
        relay.jdbc().sql("update " + checkedSchema(schema) + ".outbox_event set published_at = now()"
                        + " where id = :id and created_at = cast(:created as timestamptz)")
                .param("id", row.id()).param("created", row.createdAt()).update();
    }

    public Optional<BusEvent> readEvent(String schema, UUID eventId, String createdAt, UUID globalTenant) {
        return relay.jdbc().sql("select id, event_type, schema_version, tenant_id, legal_entity_id, aggregate_type,"
                        + " aggregate_id, occurred_at, effective_date, correlation_id,"
                        + " coalesce((headers ->> 'initial_load')::boolean, false) as initial_load, payload::text as payload"
                        + " from " + checkedSchema(schema) + ".outbox_event"
                        + " where id = :id and created_at = cast(:created as timestamptz)")
                .param("id", eventId).param("created", createdAt)
                .query((rs, n) -> {
                    UUID tenant = rs.getObject("tenant_id", UUID.class);
                    Timestamp occurred = rs.getTimestamp("occurred_at");
                    return new BusEvent(rs.getObject("id", UUID.class), rs.getString("event_type"),
                            rs.getInt("schema_version"), schema, tenant, rs.getObject("legal_entity_id", UUID.class),
                            rs.getString("aggregate_type"), rs.getObject("aggregate_id", UUID.class),
                            occurred == null ? null : occurred.toInstant(),
                            rs.getObject("effective_date", LocalDate.class), rs.getString("correlation_id"),
                            rs.getBoolean("initial_load"), tenant.equals(globalTenant), rs.getString("payload"));
                })
                .optional();
    }

    public UUID globalTenantId() {
        return relay.jdbc().sql("select sys.global_tenant_id()").query(UUID.class).single();
    }

    // ---------------------------------------------------------------- delivery (yhrm_app_saas)

    public int requeueStale(Duration stale) {
        return saas.jdbc().sql("select saas.requeue_stale_jobs(:q, cast(:s as interval))")
                .param("q", QUEUE).param("s", stale.toSeconds() + " seconds").query(Integer.class).single();
    }

    public List<Job> claim(String worker, int limit, int tenantCap) {
        return saas.jdbc().sql("""
                        select tenant_id, id, attempts, payload::text from saas.claim_jobs(:q, :w, :n, :cap)""")
                .param("q", QUEUE).param("w", worker).param("n", limit).param("cap", tenantCap)
                .query((rs, n) -> new Job(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                        rs.getString(4)))
                .list();
    }

    /** Requires the job's tenant bound (RLS). */
    public void succeed(UUID tenantId, UUID jobId) {
        saas.jdbc().sql("""
                        update saas.job set state = 'SUCCEEDED', finished_at = now(), last_error = null
                         where tenant_id = :t and id = :id""")
                .param("t", tenantId).param("id", jobId).update();
    }

    /** Back to READY after {@code retryAt}, or DEAD; requires the job's tenant bound (RLS). */
    public void fail(UUID tenantId, UUID jobId, String error, Instant retryAt) {
        saas.jdbc().sql("""
                        update saas.job
                           set state = case when cast(:retry as timestamptz) is null then 'DEAD' else 'READY' end,
                               not_before = coalesce(cast(:retry as timestamptz), not_before), last_error = :err,
                               finished_at = case when cast(:retry as timestamptz) is null then now() end
                         where tenant_id = :t and id = :id""")
                .param("retry", retryAt == null ? null : Timestamp.from(retryAt)).param("err", error)
                .param("t", tenantId).param("id", jobId).update();
    }
}
