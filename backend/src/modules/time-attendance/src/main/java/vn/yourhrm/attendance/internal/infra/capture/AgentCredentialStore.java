package vn.yourhrm.attendance.internal.infra.capture;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** P2C Dev3: SQL of {@code att.device_agent_credential} (connector agent credentials, BR-ATT-021 / NFR-ATT-010). */
@Component
public class AgentCredentialStore {

    private final AttDb db;

    public AgentCredentialStore(AttDb db) {
        this.db = db;
    }

    /** A credential without its secret hash. */
    public record Credential(UUID id, UUID deviceId, String label, String secretHint, Instant expiresAt,
            Instant revokedAt, UUID revokedBy, String revokeReason, Instant lastUsedAt, Instant createdAt,
            UUID createdBy) {

        public boolean usable(Instant now) {
            return revokedAt == null && (expiresAt == null || expiresAt.isAfter(now));
        }
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static OffsetDateTime utc(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static final String COLUMNS = """
            select id, device_id, label, secret_hint, expires_at, revoked_at, revoked_by, revoke_reason, last_used_at,
                   created_at, created_by
              from att.device_agent_credential
            """;

    private static Credential row(ResultSet rs, int n) throws SQLException {
        return new Credential(rs.getObject("id", UUID.class), rs.getObject("device_id", UUID.class),
                rs.getString("label"), rs.getString("secret_hint"), instant(rs, "expires_at"),
                instant(rs, "revoked_at"), rs.getObject("revoked_by", UUID.class), rs.getString("revoke_reason"),
                instant(rs, "last_used_at"), instant(rs, "created_at"), rs.getObject("created_by", UUID.class));
    }

    public void insert(UUID id, UUID deviceId, String label, byte[] secretHash, String hint, Instant expiresAt) {
        db.jdbc().sql("""
                        insert into att.device_agent_credential (tenant_id, id, device_id, label, secret_sha256,
                               secret_hint, expires_at, created_by)
                        values (:t, :id, :d, :l, :h, :hint, :exp, :by)""")
                .param("t", tenant()).param("id", id).param("d", deviceId).param("l", label).param("h", secretHash)
                .param("hint", hint).param("exp", utc(expiresAt))
                .param("by", TenantContext.current().userAccountId()).update();
    }

    public List<Credential> ofDevice(UUID deviceId) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and device_id = :d order by created_at desc, id desc")
                .param("t", tenant()).param("d", deviceId).query(AgentCredentialStore::row).list();
    }

    public Optional<Credential> get(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query(AgentCredentialStore::row).optional();
    }

    /** The stored hash, read only to authenticate. */
    public Optional<byte[]> secretHash(UUID id) {
        return db.jdbc().sql("select secret_sha256 from att.device_agent_credential where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> rs.getBytes(1)).optional();
    }

    public boolean revoke(UUID id, String reason) {
        return db.jdbc().sql("""
                        update att.device_agent_credential set revoked_at = now(), revoked_by = :by,
                               revoke_reason = :r
                         where tenant_id = :t and id = :id and revoked_at is null""")
                .param("t", tenant()).param("id", id).param("by", TenantContext.current().userAccountId())
                .param("r", reason).update() == 1;
    }

    /** Marks the use; at most one write a minute per credential. */
    public void touch(UUID id) {
        db.jdbc().sql("""
                        update att.device_agent_credential set last_used_at = now()
                         where tenant_id = :t and id = :id
                           and (last_used_at is null or last_used_at < now() - interval '1 minute')""")
                .param("t", tenant()).param("id", id).update();
    }
}
