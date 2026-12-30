package vn.yourhrm.saas.internal.infra.privacy;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * The retention register ({@code saas.retention_policy}, US-SAAS-039) as a tenant sees it: the platform rows (sentinel
 * tenant) and the tenant's own overrides; the tenant row wins per category. Read-only for tenants in Phase 1.
 */
@Repository
public class RetentionStore {

    /**
     * @param retentionPeriod / legalFloor ISO-8601 periods (e.g. {@code P10Y}); legalFloor null = no statutory minimum
     * @param global          true for the platform row (no tenant override)
     * @param applyEnabled    the retention job may apply (not only count) this category (BR-SAAS-082, D-dev2-12)
     */
    public record PolicyRow(String dataCategory, String retentionPeriod, String legalFloor, String anchorEvent,
            String action, boolean global, boolean applyEnabled) {

        public PolicyRow(String dataCategory, String retentionPeriod, String legalFloor, String anchorEvent,
                String action, boolean global) {
            this(dataCategory, retentionPeriod, legalFloor, anchorEvent, action, global, false);
        }
    }

    private final SaasDb db;

    public RetentionStore(SaasDb db) {
        this.db = db;
    }

    public List<PolicyRow> effective(UUID tenant) {
        return db.jdbc().sql("""
                        select distinct on (data_category) data_category, saas.retention_iso(retention_period),
                               saas.retention_iso(legal_floor), anchor_event, action, tenant_id = sys.global_tenant_id(),
                               apply_enabled
                          from saas.retention_policy
                         where tenant_id in (:t, sys.global_tenant_id())
                         order by data_category, (tenant_id = sys.global_tenant_id())""")
                .param("t", tenant)
                .query((rs, n) -> new PolicyRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getBoolean(6), rs.getBoolean(7)))
                .list();
    }

    /** The tenant's own row for {@code dataCategory} (not the platform default), if any (C-26, CORE-P2-26). */
    public java.util.Optional<PolicyRow> tenantOverride(UUID tenant, String dataCategory) {
        return db.jdbc().sql("""
                        select data_category, saas.retention_iso(retention_period), saas.retention_iso(legal_floor),
                               anchor_event, action
                          from saas.retention_policy
                         where tenant_id = :t and tenant_id <> sys.global_tenant_id() and data_category = :c""")
                .param("t", tenant).param("c", dataCategory)
                .query((rs, n) -> new PolicyRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), false))
                .optional();
    }

    /** The tenant's display name (its own row of {@code saas.tenant}), for document headers. */
    public String tenantName(UUID tenant) {
        return db.jdbc().sql("select name from saas.tenant where id = :t").param("t", tenant).query(String.class)
                .optional().orElse(tenant.toString());
    }
}
