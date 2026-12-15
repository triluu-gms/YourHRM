package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.OrgStructureLabels;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@link OrgStructureLabels}: codes and names of org units ({@code core.org_unit_version} in force on a date, else the
 * latest one) and cost centres. Each read runs in its own transaction, so a caller in another module's transaction
 * still sees the tenant's rows.
 */
@Service
class OrgStructureLabelDirectory implements OrgStructureLabels {

    private final JdbcClient jdbc;

    OrgStructureLabelDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Map<UUID, Label> orgUnits(Collection<UUID> ids, LocalDate asOf) {
        Map<UUID, Label> out = new HashMap<>();
        if (ids == null || ids.isEmpty()) {
            return out;
        }
        jdbc.sql("""
                        select distinct on (u.id) u.id, u.code, v.name_vi
                          from core.org_unit u
                          join core.org_unit_version v on v.tenant_id = u.tenant_id and v.org_unit_id = u.id
                         where u.tenant_id = :t and u.id in (:ids)
                         order by u.id, (v.valid_during @> cast(:d as date)) desc, v.valid_from desc""")
                .param("t", TenantContext.current().tenantId()).param("ids", List.copyOf(ids)).param("d", asOf)
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class),
                        new Label(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3))))
                .list();
        return out;
    }

    @Override
    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public Map<UUID, Label> costCentres(Collection<UUID> ids) {
        Map<UUID, Label> out = new HashMap<>();
        if (ids == null || ids.isEmpty()) {
            return out;
        }
        jdbc.sql("select id, code, name from core.cost_centre where tenant_id = :t and id in (:ids)")
                .param("t", TenantContext.current().tenantId()).param("ids", List.copyOf(ids))
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class),
                        new Label(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3))))
                .list();
        return out;
    }
}
