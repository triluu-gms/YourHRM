package vn.yourhrm.saas.internal.application.lifecycle;

import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.SaasTransactional;

/**
 * The tenant's logo in the full tenant export (BR-SAAS-018): {@code saas.tenant_branding.logo} is a {@code bytea} the
 * export does not write itself; it is the tenant's own data (not a secret), written as base64 (the media type and the
 * SHA-256 are exported columns).
 */
@Component
class TenantBrandingExport implements TenantExportContributor {

    private final SaasDb db;

    TenantBrandingExport(SaasDb db) {
        this.db = db;
    }

    @Override
    public String table() {
        return "saas.tenant_branding";
    }

    @Override
    public Set<String> columns() {
        return Set.of("logo");
    }

    @Override
    @SaasTransactional(readOnly = true)
    public Map<UUID, Map<String, Object>> values(UUID tenantId, Collection<UUID> rowIds) {
        Map<UUID, Map<String, Object>> out = new LinkedHashMap<>();
        if (rowIds.isEmpty()) {
            return out;
        }
        db.jdbc().sql("select id, logo from saas.tenant_branding where tenant_id = :t and id in (:ids)")
                .param("t", tenantId).param("ids", rowIds)
                .query(rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    byte[] logo = rs.getBytes("logo");
                    m.put("logo", logo == null ? null : Base64.getEncoder().encodeToString(logo));
                    out.put(rs.getObject("id", UUID.class), m);
                });
        return out;
    }
}
