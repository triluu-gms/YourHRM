package vn.yourhrm.saas.internal.infra.ops;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * Release rings ({@code saas.tenant_release_ring}) and toggle opt-ins ({@code saas.feature_toggle_choice}): the tenant
 * side reads and opts in on {@link SaasDb} under RLS; the operator sets rings on {@link PlatformDb}.
 */
@Repository
public class ToggleStore {

    public record Ring(String ring, String reason, Instant assignedAt, UUID assignedBy) {
    }

    private final SaasDb saas;
    private final PlatformDb platform;

    public ToggleStore(SaasDb saas, PlatformDb platform) {
        this.saas = saas;
        this.platform = platform;
    }

    /** The bound tenant's ring row. */
    public Optional<Ring> ring() {
        return saas.jdbc().sql("select ring, reason, assigned_at, assigned_by from saas.tenant_release_ring")
                .query(ToggleStore::ringRow).optional();
    }

    /** The bound tenant's opt-ins: toggle key → opted in. */
    public Map<String, Boolean> choices() {
        return saas.jdbc().sql("select toggle_key, opted_in from saas.feature_toggle_choice")
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getBoolean(2))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    public void choose(UUID tenantId, String key, boolean optedIn, UUID userId) {
        saas.jdbc().sql("""
                        insert into saas.feature_toggle_choice (tenant_id, toggle_key, opted_in, decided_by)
                        values (:t, :k, :o, :u)
                        on conflict (tenant_id, toggle_key)
                        do update set opted_in = excluded.opted_in, decided_at = now(), decided_by = excluded.decided_by""")
                .param("t", tenantId).param("k", key).param("o", optedIn).param("u", userId).update();
    }

    // ---------------------------------------------------------------- operator

    public Optional<Ring> ringOf(UUID tenantId) {
        return platform.jdbc().sql("""
                        select ring, reason, assigned_at, assigned_by from saas.tenant_release_ring where tenant_id = :t""")
                .param("t", tenantId).query(ToggleStore::ringRow).optional();
    }

    public Map<String, Boolean> choicesOf(UUID tenantId) {
        return platform.jdbc().sql("select toggle_key, opted_in from saas.feature_toggle_choice where tenant_id = :t")
                .param("t", tenantId)
                .query((rs, n) -> Map.entry(rs.getString(1), rs.getBoolean(2))).list().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    public boolean tenantExists(UUID tenantId) {
        return platform.jdbc().sql("select exists (select 1 from saas.tenant where id = :t)").param("t", tenantId)
                .query(Boolean.class).single();
    }

    public void setRing(UUID tenantId, String ring, String reason, UUID operatorId) {
        platform.jdbc().sql("""
                        insert into saas.tenant_release_ring (tenant_id, ring, reason, assigned_by)
                        values (:t, :r, :why, :op)
                        on conflict (tenant_id)
                        do update set ring = excluded.ring, reason = excluded.reason, assigned_at = now(),
                                      assigned_by = excluded.assigned_by""")
                .param("t", tenantId).param("r", ring).param("why", reason).param("op", operatorId).update();
    }

    private static Ring ringRow(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Ring(rs.getString(1), rs.getString(2), rs.getTimestamp(3).toInstant(),
                rs.getObject(4, UUID.class));
    }
}
