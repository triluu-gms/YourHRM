package vn.yourhrm.saas.internal.application.audit;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * The platform audit (BR-SAAS-085, US-SAAS-020): operator events that are not a tenant's business ({@code
 * saas.platform_audit_event}, hash-chained by {@link PlatformAuditSealer}), e.g. a support grant requested, a
 * master-data release published, a break-glass access recorded. Written in the platform transaction of the change,
 * attributed to the bound operator ({@code PlatformContext}); the client address comes from {@code app.client_ip}.
 * Tenant-side operator accesses go to the tenant's audit store and the operator access log instead.
 */
@Service
public class PlatformAudit {

    /** One event as reported to the security officer. */
    public record EventView(UUID id, Instant occurredAt, String actorType, UUID actorId, UUID tenantId, String action,
            Map<String, Object> detail, String clientIp, Long chainSeq, Instant sealedAt) {
    }

    /** Result of a chain verification: {@code firstBroken} null = intact up to {@code lastSeq}. */
    public record Verification(long lastSeq, Long firstBroken, long unsealed) {
    }

    private final PlatformDb db;
    private final JsonMapper json;

    public PlatformAudit(PlatformDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    /** Appends an event inside the caller's platform transaction. */
    public void record(String action, UUID tenantId, Map<String, ?> detail) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Platform audit events are written inside the platform transaction");
        }
        UUID operator = PlatformContext.operatorId();
        if (vn.yourhrm.saas.internal.application.billing.SelfService.ACTOR.equals(operator)) {
            // D-dev1-11: a self-service write names who asked, in the same transaction
            Map<String, Object> d = new java.util.LinkedHashMap<>(detail == null ? Map.of() : detail);
            vn.yourhrm.saas.internal.application.billing.SelfService.origin().ifPresent(o -> {
                Map<String, Object> who = new java.util.LinkedHashMap<>();
                who.put("purpose", o.purpose());
                if (o.tenantId() != null) {
                    who.put("tenantId", o.tenantId().toString());
                }
                if (o.tenantUserId() != null) {
                    who.put("tenantUserId", o.tenantUserId().toString());
                }
                who.put("requestId", o.requestId());
                d.put("selfService", who);
            });
            detail = d;
        }
        db.jdbc().sql("""
                        insert into saas.platform_audit_event (actor_type, actor_id, tenant_id, action, detail, client_ip)
                        values (:type, :actor, :t, :action, cast(:detail as jsonb),
                                nullif(current_setting('app.client_ip', true), '')::inet)""")
                .param("type", operator == null ? "SYSTEM" : "OPERATOR").param("actor", operator)
                .param("t", tenantId).param("action", action)
                .param("detail", json.writeValueAsString(detail == null ? Map.of() : detail))
                .update();
    }

    /** Same as {@link #record}, argument order of the operations services. */
    public void append(UUID tenantId, String action, Map<String, ?> detail) {
        record(action, tenantId, detail);
    }

    @PlatformTransactional(readOnly = true)
    public List<EventView> events(Instant from, Instant to, UUID actorId, UUID tenantId, String actionPrefix,
            Integer limit) {
        return db.jdbc().sql("""
                        select id, occurred_at, actor_type, actor_id, tenant_id, action, detail::text, host(client_ip),
                               chain_seq, sealed_at
                          from saas.platform_audit_event
                         where (cast(:from as timestamptz) is null or occurred_at >= :from)
                           and (cast(:to as timestamptz) is null or occurred_at < :to)
                           and (cast(:actor as uuid) is null or actor_id = :actor)
                           and (cast(:t as uuid) is null or tenant_id = :t)
                           and (cast(:a as text) is null or action like :a || '%')
                         order by occurred_at desc, id desc limit :lim""")
                .param("from", from == null ? null : Timestamp.from(from))
                .param("to", to == null ? null : Timestamp.from(to)).param("actor", actorId).param("t", tenantId)
                .param("a", actionPrefix).param("lim", limit == null ? 200 : Math.max(1, Math.min(limit, 2000)))
                .query((rs, n) -> new EventView(rs.getObject(1, UUID.class), rs.getTimestamp(2).toInstant(),
                        rs.getString(3), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getString(6),
                        readMap(rs.getString(7)), rs.getString(8), (Long) rs.getObject(9),
                        rs.getTimestamp(10) == null ? null : rs.getTimestamp(10).toInstant()))
                .list();
    }

    /** Re-computes the whole sealed chain (US-SAAS-020): the first broken sequence number, if any. */
    @PlatformTransactional(readOnly = true)
    public Verification verify() {
        long last = db.jdbc().sql("select last_seq from saas.platform_audit_chain_head where id = 1")
                .query(Long.class).optional().orElse(0L);
        Long broken = last == 0 ? null : db.jdbc().sql("select saas.verify_platform_audit(1, :to)")
                .param("to", last).query(Long.class).optional().orElse(null);
        long unsealed = db.jdbc().sql("select count(*) from saas.platform_audit_event where sealed_at is null")
                .query(Long.class).single();
        return new Verification(last, broken, unsealed);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String s) {
        return s == null ? Map.of() : json.readValue(s, Map.class);
    }
}
