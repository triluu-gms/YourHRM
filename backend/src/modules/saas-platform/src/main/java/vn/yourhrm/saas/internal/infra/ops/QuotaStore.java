package vn.yourhrm.saas.internal.infra.ops;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;

/** Operator-set tenant quotas ({@code saas.tenant_quota}): read by the tenant runtime, written by operators. */
@Repository
public class QuotaStore {

    public record QuotaRow(String key, int limit, String reason, Instant updatedAt, UUID updatedBy) {
    }

    private final SaasDb saas;
    private final PlatformDb platform;

    public QuotaStore(SaasDb saas, PlatformDb platform) {
        this.saas = saas;
        this.platform = platform;
    }

    /** The bound tenant's quota rows (RLS). */
    public List<QuotaRow> mine() {
        return saas.jdbc().sql("select quota_key, limit_value, reason, updated_at, updated_by from saas.tenant_quota")
                .query(QuotaStore::row).list();
    }

    public List<QuotaRow> of(UUID tenantId) {
        return platform.jdbc().sql("""
                        select quota_key, limit_value, reason, updated_at, updated_by from saas.tenant_quota
                         where tenant_id = :t order by quota_key""")
                .param("t", tenantId).query(QuotaStore::row).list();
    }

    public Optional<QuotaRow> find(UUID tenantId, String key) {
        return of(tenantId).stream().filter(r -> r.key().equals(key)).findFirst();
    }

    public void set(UUID tenantId, String key, int limit, String reason, UUID operatorId) {
        platform.jdbc().sql("""
                        insert into saas.tenant_quota (tenant_id, quota_key, limit_value, reason, updated_by)
                        values (:t, :k, :v, :r, :op)
                        on conflict (tenant_id, quota_key)
                        do update set limit_value = excluded.limit_value, reason = excluded.reason, updated_at = now(),
                                      updated_by = excluded.updated_by""")
                .param("t", tenantId).param("k", key).param("v", limit).param("r", reason).param("op", operatorId)
                .update();
    }

    public int reset(UUID tenantId, String key) {
        return platform.jdbc().sql("delete from saas.tenant_quota where tenant_id = :t and quota_key = :k")
                .param("t", tenantId).param("k", key).update();
    }

    private static QuotaRow row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new QuotaRow(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getTimestamp(4).toInstant(),
                rs.getObject(5, UUID.class));
    }
}
