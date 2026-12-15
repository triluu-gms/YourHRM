package vn.yourhrm.saas.internal.infra.support;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.id.Ids;

/**
 * {@code saas.support_grant} and {@code saas.operator_access_log} (BR-SAAS-033/037). Two pools: the SaaS pool
 * ({@code yhrm_app_saas}, RLS: the bound tenant only) for everything the tenant does or that happens in a tenant's
 * context (grant check, access logging, approval outcome, revocation, expiry), and the platform pool
 * ({@code yhrm_platform}, {@code platform_all} policies) for the operator's side (request, withdraw, cross-tenant
 * reports). The access log is append-only (trigger); support grants are row-audited into the tenant audit.
 */
@Repository
public class SupportGrantStore {

    public static final String REQUESTED = "REQUESTED";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String ACTIVE = "ACTIVE";
    public static final String EXPIRED = "EXPIRED";
    public static final String REVOKED = "REVOKED";

    /** One grant as stored. */
    public record GrantRow(UUID id, UUID tenantId, UUID operatorId, String operatorDisplay, String ticketRef,
            Set<String> modules, String accessMode, boolean includesSensitive, String reason, int requestedHours,
            String status, UUID approvedBy, UUID decidedBy, Instant decidedAt, String decisionNote,
            Instant validFrom, Instant validTo, UUID workflowInstanceId, Instant firstUsedAt, Instant endedAt,
            UUID endedBy, String endReason, String sessionSummary, Instant createdAt, boolean allowsImpersonation) {

        public boolean readWrite() {
            return "READ_WRITE".equals(accessMode);
        }
    }

    /** One access log row (BR-SAAS-037). */
    public record AccessRow(UUID id, UUID tenantId, Instant occurredAt, UUID operatorId, String operatorDisplay,
            String accessType, UUID supportGrantId, String ticketRef, String reason, String action,
            List<String> modules, String objectType, UUID auditEventId, String detail, String clientIp) {
    }

    /** A new access log row. */
    public record NewAccess(UUID tenantId, UUID operatorId, String operatorDisplay, String accessType,
            UUID supportGrantId, UUID sessionId, String ticketRef, String reason, String action, Set<String> modules,
            String objectType, UUID auditEventId, String detailJson, String clientIp, Instant occurredAt,
            UUID impersonatedUserId) {

        public NewAccess(UUID tenantId, UUID operatorId, String operatorDisplay, String accessType,
                UUID supportGrantId, UUID sessionId, String ticketRef, String reason, String action,
                Set<String> modules, String objectType, UUID auditEventId, String detailJson, String clientIp,
                Instant occurredAt) {
            this(tenantId, operatorId, operatorDisplay, accessType, supportGrantId, sessionId, ticketRef, reason,
                    action, modules, objectType, auditEventId, detailJson, clientIp, occurredAt, null);
        }
    }

    /** Filter of the access log. */
    public record AccessFilter(Instant from, Instant to, UUID operatorId, UUID supportGrantId, String action,
            UUID tenantId, int limit) {
    }

    /** Session counts of one grant, from its access log. */
    public record Counts(long requests, long views, long changes, long exports, Instant firstAt, Instant lastAt) {
    }

    private static final String GRANT_COLUMNS = """
            id, tenant_id, operator_id, operator_display, ticket_ref, modules, access_mode, includes_sensitive,
            reason, requested_hours, status, approved_by, decided_by, decided_at, decision_note, valid_from, valid_to,
            workflow_instance_id, first_used_at, ended_at, ended_by, end_reason, session_summary::text, created_at,
            allows_impersonation""";

    private static final String ACCESS_COLUMNS = """
            id, tenant_id, occurred_at, operator_id, operator_display, access_type, support_grant_id, ticket_ref,
            reason, action, modules, object_type, audit_event_id, detail::text, host(client_ip)""";

    private final SaasDb saas;
    private final PlatformDb platform;

    public SupportGrantStore(SaasDb saas, PlatformDb platform) {
        this.saas = saas;
        this.platform = platform;
    }

    // ------------------------------------------------------------------------------------- platform pool (operator)

    public UUID insertRequest(UUID tenantId, UUID operatorId, String operatorDisplay, String ticketRef,
            Set<String> modules, boolean readWrite, boolean includesSensitive, String reason, int hours, Instant now) {
        UUID id = Ids.newId();
        platform.jdbc().sql("""
                        insert into saas.support_grant (tenant_id, id, operator_id, operator_display, ticket_ref, modules,
                               access_mode, includes_sensitive, reason, requested_hours, status, valid_from, valid_to)
                        values (:t, :id, :op, :disp, :ticket, cast(:modules as text[]), :mode, :sens, :reason, :hours,
                                'REQUESTED', :from, :to)""")
                .param("t", tenantId).param("id", id).param("op", operatorId).param("disp", operatorDisplay)
                .param("ticket", ticketRef).param("modules", modules.toArray(String[]::new))
                .param("mode", readWrite ? "READ_WRITE" : "READ").param("sens", includesSensitive)
                .param("reason", reason).param("hours", hours).param("from", Timestamp.from(now))
                .param("to", Timestamp.from(now.plusSeconds(hours * 3600L)))
                .update();
        return id;
    }

    /** The request asks for "view as user" (BR-SAAS-035); the tenant's approval of the grant is the consent. */
    public void allowImpersonation(UUID tenantId, UUID id) {
        platform.jdbc().sql("update saas.support_grant set allows_impersonation = true where tenant_id = :t and id = :id")
                .param("t", tenantId).param("id", id).update();
    }

    public Optional<GrantRow> findAsPlatform(UUID tenantId, UUID id, boolean forUpdate) {
        return find(platform.jdbc(), tenantId, id, forUpdate);
    }

    public void setWorkflow(UUID tenantId, UUID id, UUID instanceId) {
        platform.jdbc().sql("update saas.support_grant set workflow_instance_id = :w where tenant_id = :t and id = :id")
                .param("w", instanceId).param("t", tenantId).param("id", id).update();
    }

    /** The approval could not even be started: the request is closed as rejected with the reason. */
    public void failRequest(UUID tenantId, UUID id, String note) {
        platform.jdbc().sql("""
                        update saas.support_grant set status = 'REJECTED', decided_at = now(), decision_note = :n
                         where tenant_id = :t and id = :id and status = 'REQUESTED'""")
                .param("n", note).param("t", tenantId).param("id", id).update();
    }

    public List<GrantRow> listAsPlatform(UUID operatorId, UUID tenantId, String status, int limit) {
        return platform.jdbc().sql("select " + GRANT_COLUMNS + """
                         from saas.support_grant
                        where (cast(:op as uuid) is null or operator_id = :op)
                          and (cast(:t as uuid) is null or tenant_id = :t)
                          and (cast(:s as text) is null or status = :s)
                        order by created_at desc limit :lim""")
                .param("op", operatorId).param("t", tenantId).param("s", status).param("lim", limit)
                .query(SupportGrantStore::grant).list();
    }

    /** Open grants whose window has passed, and requests nobody decided within the maximum window, of all tenants. */
    public List<GrantRow> dueForExpiry(Instant now, Instant staleRequestsBefore, int limit) {
        return platform.jdbc().sql("select " + GRANT_COLUMNS + """
                         from saas.support_grant
                        where (status in ('APPROVED', 'ACTIVE') and valid_to <= :now)
                           or (status = 'REQUESTED' and created_at < :stale)
                        order by valid_to limit :lim""")
                .param("now", Timestamp.from(now)).param("stale", Timestamp.from(staleRequestsBefore))
                .param("lim", limit)
                .query(SupportGrantStore::grant).list();
    }

    /** Break-glass and other operator-side entries written by the back-office (platform pool). */
    public UUID insertAccessAsPlatform(NewAccess a) {
        return insertAccess(platform.jdbc(), a);
    }

    public List<AccessRow> accessReport(AccessFilter f) {
        return accessQuery(platform.jdbc(), f);
    }

    public Optional<GrantRow> latestGrantOfTenant(UUID tenantId) {
        return platform.jdbc().sql("select " + GRANT_COLUMNS
                        + " from saas.support_grant where tenant_id = :t order by created_at desc limit 1")
                .param("t", tenantId).query(SupportGrantStore::grant).optional();
    }

    // ------------------------------------------------------------------------------------- SaaS pool (tenant context)

    public Optional<GrantRow> find(UUID tenantId, UUID id, boolean forUpdate) {
        return find(saas.jdbc(), tenantId, id, forUpdate);
    }

    public List<GrantRow> listOfTenant(UUID tenantId, String status) {
        return saas.jdbc().sql("select " + GRANT_COLUMNS + """
                         from saas.support_grant where tenant_id = :t and (cast(:s as text) is null or status = :s)
                        order by created_at desc""")
                .param("t", tenantId).param("s", status).query(SupportGrantStore::grant).list();
    }

    public void approve(UUID tenantId, UUID id, UUID approver, String note, Instant from, Instant to) {
        saas.jdbc().sql("""
                        update saas.support_grant
                           set status = 'APPROVED', approved_by = :u, decided_by = :u, decided_at = now(),
                               decision_note = :n, valid_from = :from, valid_to = :to
                         where tenant_id = :t and id = :id and status = 'REQUESTED'""")
                .param("u", approver).param("n", note).param("from", Timestamp.from(from))
                .param("to", Timestamp.from(to)).param("t", tenantId).param("id", id).update();
    }

    public void reject(UUID tenantId, UUID id, UUID decidedBy, String note) {
        saas.jdbc().sql("""
                        update saas.support_grant set status = 'REJECTED', decided_by = :u, decided_at = now(),
                               decision_note = :n
                         where tenant_id = :t and id = :id and status = 'REQUESTED'""")
                .param("u", decidedBy).param("n", note).param("t", tenantId).param("id", id).update();
    }

    /** APPROVED → ACTIVE at the first accepted request; true when this call started the session. */
    public boolean markActive(UUID tenantId, UUID id) {
        return saas.jdbc().sql("""
                        update saas.support_grant set status = 'ACTIVE', first_used_at = now()
                         where tenant_id = :t and id = :id and status = 'APPROVED'""")
                .param("t", tenantId).param("id", id).update() > 0;
    }

    /** Ends an open (or still requested) grant; false when it was already closed. */
    public boolean end(boolean asPlatform, UUID tenantId, UUID id, String status, String endReason, UUID endedBy,
            String summaryJson) {
        return (asPlatform ? platform.jdbc() : saas.jdbc()).sql("""
                        update saas.support_grant
                           set status = :s, end_reason = :r, ended_by = :by, ended_at = now(),
                               session_summary = cast(:sum as jsonb)
                         where tenant_id = :t and id = :id and status in ('REQUESTED', 'APPROVED', 'ACTIVE')""")
                .param("s", status).param("r", endReason).param("by", endedBy).param("sum", summaryJson)
                .param("t", tenantId).param("id", id).update() > 0;
    }

    public UUID insertAccess(boolean asPlatform, NewAccess a) {
        return insertAccess(asPlatform ? platform.jdbc() : saas.jdbc(), a);
    }

    public List<AccessRow> accessLog(AccessFilter f) {
        return accessQuery(saas.jdbc(), f);
    }

    public Counts counts(boolean asPlatform, UUID tenantId, UUID grantId) {
        return (asPlatform ? platform.jdbc() : saas.jdbc()).sql("""
                        select count(*) filter (where action in ('VIEW', 'CHANGE', 'EXPORT', 'UNMASK')),
                               count(*) filter (where action in ('VIEW', 'UNMASK')),
                               count(*) filter (where action = 'CHANGE'),
                               count(*) filter (where action = 'EXPORT'),
                               min(occurred_at), max(occurred_at)
                          from saas.operator_access_log where tenant_id = :t and support_grant_id = :g""")
                .param("t", tenantId).param("g", grantId)
                .query((rs, n) -> new Counts(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4),
                        instant(rs.getTimestamp(5)), instant(rs.getTimestamp(6))))
                .single();
    }

    // ------------------------------------------------------------------------------------------------- shared SQL

    private static Optional<GrantRow> find(JdbcClient jdbc, UUID tenantId, UUID id, boolean forUpdate) {
        return jdbc.sql("select " + GRANT_COLUMNS + " from saas.support_grant where tenant_id = :t and id = :id"
                        + (forUpdate ? " for update" : ""))
                .param("t", tenantId).param("id", id).query(SupportGrantStore::grant).optional();
    }

    private static UUID insertAccess(JdbcClient jdbc, NewAccess a) {
        UUID id = Ids.newId();
        jdbc.sql("""
                        insert into saas.operator_access_log (tenant_id, id, occurred_at, operator_id, operator_display,
                               access_type, support_grant_id, operator_session_id, ticket_ref, reason, action, modules,
                               object_type, audit_event_id, detail, client_ip, impersonated_user_id)
                        values (:t, :id, coalesce(cast(:at as timestamptz), clock_timestamp()), :op, :disp, :type, :grant, :sess,
                                :ticket, :reason, :action, cast(:modules as text[]), :otype, :audit,
                                cast(:detail as jsonb), cast(:ip as inet), :imp)""")
                .param("t", a.tenantId()).param("id", id)
                .param("at", a.occurredAt() == null ? null : Timestamp.from(a.occurredAt()))
                .param("op", a.operatorId()).param("disp", a.operatorDisplay()).param("type", a.accessType())
                .param("grant", a.supportGrantId()).param("sess", a.sessionId()).param("ticket", a.ticketRef())
                .param("reason", a.reason()).param("action", a.action())
                .param("modules", a.modules() == null ? new String[0] : a.modules().toArray(String[]::new))
                .param("otype", a.objectType()).param("audit", a.auditEventId())
                .param("detail", a.detailJson() == null ? "{}" : a.detailJson())
                .param("ip", a.clientIp() == null || a.clientIp().isBlank() ? null : a.clientIp())
                .param("imp", a.impersonatedUserId())
                .update();
        return id;
    }

    private static List<AccessRow> accessQuery(JdbcClient jdbc, AccessFilter f) {
        return jdbc.sql("select " + ACCESS_COLUMNS + """
                         from saas.operator_access_log
                        where (cast(:t as uuid) is null or tenant_id = :t)
                          and (cast(:from as timestamptz) is null or occurred_at >= :from)
                          and (cast(:to as timestamptz) is null or occurred_at < :to)
                          and (cast(:op as uuid) is null or operator_id = :op)
                          and (cast(:g as uuid) is null or support_grant_id = :g)
                          and (cast(:a as text) is null or action = :a)
                        order by occurred_at desc, id desc limit :lim""")
                .param("t", f.tenantId())
                .param("from", f.from() == null ? null : Timestamp.from(f.from()))
                .param("to", f.to() == null ? null : Timestamp.from(f.to()))
                .param("op", f.operatorId()).param("g", f.supportGrantId()).param("a", f.action())
                .param("lim", f.limit())
                .query((rs, n) -> new AccessRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        instant(rs.getTimestamp(3)), rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6),
                        rs.getObject(7, UUID.class), rs.getString(8), rs.getString(9), rs.getString(10),
                        List.copyOf(strings(rs.getArray(11))), rs.getString(12), rs.getObject(13, UUID.class),
                        rs.getString(14), rs.getString(15)))
                .list();
    }

    private static GrantRow grant(ResultSet rs, int n) throws SQLException {
        Integer hours = (Integer) rs.getObject(10);
        return new GrantRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getString(4), rs.getString(5), strings(rs.getArray(6)), rs.getString(7), rs.getBoolean(8),
                rs.getString(9), hours == null ? 0 : hours, rs.getString(11), rs.getObject(12, UUID.class),
                rs.getObject(13, UUID.class), instant(rs.getTimestamp(14)), rs.getString(15),
                instant(rs.getTimestamp(16)), instant(rs.getTimestamp(17)), rs.getObject(18, UUID.class),
                instant(rs.getTimestamp(19)), instant(rs.getTimestamp(20)), rs.getObject(21, UUID.class),
                rs.getString(22), rs.getString(23), instant(rs.getTimestamp(24)), rs.getBoolean(25));
    }

    private static Set<String> strings(Array a) throws SQLException {
        if (a == null) {
            return Set.of();
        }
        return new LinkedHashSet<>(Arrays.stream((Object[]) a.getArray()).map(String::valueOf).toList());
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
