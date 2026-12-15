package vn.yourhrm.saas.internal.infra.support;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.id.Ids;

/**
 * {@code saas.impersonation_session} (BR-SAAS-035): written by the operator on {@link PlatformDb}; read by Core's grant
 * check on {@link SaasDb} in the token's tenant (RLS).
 */
@Repository
public class ImpersonationStore {

    public record SessionRow(UUID tenantId, UUID id, UUID supportGrantId, UUID operatorId, String operatorDisplay,
            UUID impersonatedUserId, String reason, boolean readWrite, Instant startedAt, Instant endedAt,
            String endReason) {
    }

    private static final String COLUMNS = """
            tenant_id, id, support_grant_id, operator_id, operator_display, impersonated_user_id, reason, read_write,
            started_at, ended_at, end_reason""";

    private final SaasDb saas;
    private final PlatformDb platform;

    public ImpersonationStore(SaasDb saas, PlatformDb platform) {
        this.saas = saas;
        this.platform = platform;
    }

    public UUID insert(UUID tenantId, UUID grantId, UUID operatorId, String operatorDisplay, UUID userId, String reason,
            boolean readWrite) {
        UUID id = Ids.newId();
        platform.jdbc().sql("""
                        insert into saas.impersonation_session (tenant_id, id, support_grant_id, operator_id,
                               operator_display, impersonated_user_id, reason, read_write)
                        values (:t, :id, :g, :op, :disp, :u, :why, :rw)""")
                .param("t", tenantId).param("id", id).param("g", grantId).param("op", operatorId)
                .param("disp", operatorDisplay).param("u", userId).param("why", reason).param("rw", readWrite)
                .update();
        return id;
    }

    /** Ends the open session of the grant; the ended row, empty when none was open. */
    public Optional<SessionRow> endOpen(boolean asPlatform, UUID tenantId, UUID grantId, String endReason) {
        return (asPlatform ? platform.jdbc() : saas.jdbc()).sql("""
                        update saas.impersonation_session set ended_at = now(), end_reason = :r
                         where tenant_id = :t and support_grant_id = :g and ended_at is null
                        returning """ + " " + COLUMNS)
                .param("t", tenantId).param("g", grantId).param("r", endReason)
                .query(ImpersonationStore::row).optional();
    }

    public List<SessionRow> ofGrantAsPlatform(UUID tenantId, UUID grantId) {
        return platform.jdbc().sql("select " + COLUMNS + """
                         from saas.impersonation_session where tenant_id = :t and support_grant_id = :g
                        order by started_at desc""")
                .param("t", tenantId).param("g", grantId).query(ImpersonationStore::row).list();
    }

    /** Users viewed as within the grant, first viewed first (the session summary, D-dev3-06). */
    public List<UUID> impersonatedUsers(boolean asPlatform, UUID tenantId, UUID grantId) {
        return (asPlatform ? platform.jdbc() : saas.jdbc()).sql("""
                        select impersonated_user_id from saas.impersonation_session
                         where tenant_id = :t and support_grant_id = :g
                         group by impersonated_user_id order by min(started_at)""")
                .param("t", tenantId).param("g", grantId).query(UUID.class).list();
    }

    /** The open session of the grant in the bound tenant (RLS). */
    public Optional<SessionRow> open(UUID tenantId, UUID grantId) {
        return saas.jdbc().sql("select " + COLUMNS + """
                         from saas.impersonation_session
                        where tenant_id = :t and support_grant_id = :g and ended_at is null""")
                .param("t", tenantId).param("g", grantId).query(ImpersonationStore::row).optional();
    }

    private static SessionRow row(ResultSet rs, int n) throws SQLException {
        return new SessionRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class), rs.getString(5), rs.getObject(6, UUID.class), rs.getString(7),
                rs.getBoolean(8), instant(rs.getTimestamp(9)), instant(rs.getTimestamp(10)), rs.getString(11));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
