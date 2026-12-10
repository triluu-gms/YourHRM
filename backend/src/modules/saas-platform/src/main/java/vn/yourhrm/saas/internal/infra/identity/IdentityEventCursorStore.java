package vn.yourhrm.saas.internal.infra.identity;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * {@code saas.identity_event_cursor}: how far a tenant's identity provider events were copied into the tenant audit
 * (BR-CORE-091). Cursor methods run inside the caller's SaaS transaction (tenant context, RLS); {@link #tenants} runs
 * on the platform pool inside a platform transaction.
 */
@Component
public class IdentityEventCursorStore {

    public record Cursor(Instant lastEventAt, List<String> lastKeys, long copiedTotal) {
    }

    private final SaasDb db;
    private final PlatformDb platform;

    public IdentityEventCursorStore(SaasDb db, PlatformDb platform) {
        this.db = db;
        this.platform = platform;
    }

    /** Tenants whose members may still sign in or whose sign-ins still matter (not yet terminated or purged). */
    public List<UUID> tenants() {
        return platform.jdbc().sql("""
                        select id from saas.tenant
                         where state in ('TRIAL', 'ACTIVE', 'SUSPENDED', 'TERMINATING')
                         order by id""")
                .query(UUID.class).list();
    }

    /** Transaction-scoped advisory lock of the tenant's copy pass; false when another instance runs it. */
    public boolean tryLock(UUID tenant) {
        return Boolean.TRUE.equals(db.jdbc().sql("select pg_try_advisory_xact_lock(hashtextextended(:k, 0))")
                .param("k", "identity-event-copy:" + tenant).query(Boolean.class).single());
    }

    public Optional<Cursor> find(UUID tenant) {
        return db.jdbc().sql("""
                        select last_event_at, last_keys, copied_total from saas.identity_event_cursor
                         where tenant_id = :t""")
                .param("t", tenant)
                .query(IdentityEventCursorStore::cursor).optional();
    }

    public void save(UUID tenant, Instant lastEventAt, List<String> lastKeys, int copied, String error) {
        db.jdbc().sql("""
                        insert into saas.identity_event_cursor (tenant_id, last_event_at, last_keys, copied_total,
                               last_run_at, last_error)
                        values (:t, :at, :keys, :n, now(), :err)
                        on conflict (tenant_id) do update
                           set last_event_at = excluded.last_event_at, last_keys = excluded.last_keys,
                               copied_total = saas.identity_event_cursor.copied_total + excluded.copied_total,
                               last_run_at = now(), last_error = excluded.last_error""")
                .param("t", tenant)
                .param("at", lastEventAt == null ? null : OffsetDateTime.ofInstant(lastEventAt, ZoneOffset.UTC))
                .param("keys", lastKeys.toArray(String[]::new))
                .param("n", copied)
                .param("err", error)
                .update();
    }

    private static Cursor cursor(ResultSet rs, int n) throws SQLException {
        Timestamp at = rs.getTimestamp(1);
        Array keys = rs.getArray(2);
        return new Cursor(at == null ? null : at.toInstant(),
                keys == null ? List.of() : Arrays.asList((String[]) keys.getArray()), rs.getLong(3));
    }
}
