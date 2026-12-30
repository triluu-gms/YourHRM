package vn.yourhrm.core.internal.application;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.OrgStructure;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@link OrgStructure} over {@code core.org_unit_version} (CORE-P2-39). Subtree and ancestor queries use the
 * materialised ltree {@code path} (gist index) restricted to the versions in force on the date (NFR-CORE-003).
 */
@Service
class OrgStructureDirectory implements OrgStructure {

    private static final String SELECT = """
            select v.org_unit_id, u.code, v.name_vi, v.name_en, v.org_unit_type_id, t.code as type_code,
                   v.legal_entity_id, v.parent_id, v.location_id, v.cost_centre_id, v.manager_user_id,
                   v.manager_position_id, v.status, v.depth, v.valid_from, v.valid_to
              from core.org_unit_version v
              join core.org_unit u on u.tenant_id = v.tenant_id and u.id = v.org_unit_id
              join core.org_unit_type t on t.tenant_id = v.tenant_id and t.id = v.org_unit_type_id
            """;

    private final JdbcClient jdbc;

    OrgStructureDirectory(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Overrides the interface default: a default method calling {@link #find(Collection, LocalDate)} would bypass the
     * transaction (self-invocation) and RLS would then return nothing.
     */
    @Override
    @Transactional(readOnly = true)
    public Optional<OrgUnitInfo> find(UUID orgUnitId, LocalDate asOf) {
        return Optional.ofNullable(find(List.of(orgUnitId), asOf).get(orgUnitId));
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, OrgUnitInfo> find(Collection<UUID> orgUnitIds, LocalDate asOf) {
        Map<UUID, OrgUnitInfo> out = new LinkedHashMap<>();
        Set<UUID> ids = ids(orgUnitIds);
        if (ids.isEmpty()) {
            return out;
        }
        jdbc.sql(SELECT + " where v.tenant_id = :t and v.org_unit_id in (:ids) and v.valid_during @> cast(:d as date)")
                .param("t", tenant()).param("ids", ids).param("d", date(asOf))
                .query((rs, n) -> map(rs)).list().forEach(u -> out.put(u.id(), u));
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public Set<UUID> subtreeIds(UUID orgUnitId, LocalDate asOf) {
        if (orgUnitId == null) {
            return Set.of();
        }
        return new LinkedHashSet<>(jdbc.sql("""
                        select v.org_unit_id from core.org_unit_version v
                         where v.tenant_id = :t and v.valid_during @> cast(:d as date)
                           and v.path <@ (select r.path from core.org_unit_version r
                                           where r.tenant_id = :t and r.org_unit_id = :id
                                             and r.valid_during @> cast(:d as date))
                         order by v.path""")
                .param("t", tenant()).param("id", orgUnitId).param("d", date(asOf)).query(UUID.class).list());
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isInSubtree(UUID orgUnitId, UUID ancestorId, LocalDate asOf) {
        if (orgUnitId == null || ancestorId == null) {
            return false;
        }
        return jdbc.sql("""
                        select exists (select 1 from core.org_unit_version v, core.org_unit_version a
                                        where v.tenant_id = :t and v.org_unit_id = :id
                                          and v.valid_during @> cast(:d as date)
                                          and a.tenant_id = :t and a.org_unit_id = :anc
                                          and a.valid_during @> cast(:d as date) and v.path <@ a.path)""")
                .param("t", tenant()).param("id", orgUnitId).param("anc", ancestorId).param("d", date(asOf))
                .query(Boolean.class).single();
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrgUnitInfo> ancestors(UUID orgUnitId, LocalDate asOf) {
        return chain(orgUnitId, asOf, false);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<OrgUnitInfo> nearestManagedUnit(UUID orgUnitId, LocalDate asOf) {
        return chain(orgUnitId, asOf, true).stream()
                .filter(u -> u.managerUserId() != null || u.managerPositionId() != null).findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrgUnitInfo> byLegalEntity(UUID legalEntityId, LocalDate asOf, boolean includeClosed) {
        if (legalEntityId == null) {
            return List.of();
        }
        return jdbc.sql(SELECT + """
                         where v.tenant_id = :t and v.legal_entity_id = :le and v.valid_during @> cast(:d as date)
                           and (:closed or v.status = 'ACTIVE')
                         order by v.path""")
                .param("t", tenant()).param("le", legalEntityId).param("d", date(asOf)).param("closed", includeClosed)
                .query((rs, n) -> map(rs)).list();
    }

    /** The unit (when {@code includeSelf}) and its ancestors on the date, nearest first. */
    private List<OrgUnitInfo> chain(UUID orgUnitId, LocalDate asOf, boolean includeSelf) {
        if (orgUnitId == null) {
            return List.of();
        }
        List<OrgUnitInfo> rows = jdbc.sql(SELECT + """
                         where v.tenant_id = :t and v.valid_during @> cast(:d as date)
                           and v.path @> (select r.path from core.org_unit_version r
                                           where r.tenant_id = :t and r.org_unit_id = :id
                                             and r.valid_during @> cast(:d as date))
                         order by v.depth desc""")
                .param("t", tenant()).param("id", orgUnitId).param("d", date(asOf))
                .query((rs, n) -> map(rs)).list();
        List<OrgUnitInfo> out = new ArrayList<>(rows.size());
        for (OrgUnitInfo u : rows) {
            if (includeSelf || !Objects.equals(u.id(), orgUnitId)) {
                out.add(u);
            }
        }
        return out;
    }

    private static OrgUnitInfo map(ResultSet rs) throws SQLException {
        return new OrgUnitInfo(rs.getObject("org_unit_id", UUID.class), rs.getString("code"),
                rs.getString("name_vi"), rs.getString("name_en"), rs.getObject("org_unit_type_id", UUID.class),
                rs.getString("type_code"), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("parent_id", UUID.class), rs.getObject("location_id", UUID.class),
                rs.getObject("cost_centre_id", UUID.class), rs.getObject("manager_user_id", UUID.class),
                rs.getObject("manager_position_id", UUID.class), rs.getString("status"), rs.getInt("depth"),
                rs.getObject("valid_from", LocalDate.class), rs.getObject("valid_to", LocalDate.class));
    }

    private static Set<UUID> ids(Collection<UUID> ids) {
        Set<UUID> out = new LinkedHashSet<>();
        if (ids != null) {
            ids.stream().filter(Objects::nonNull).forEach(out::add);
        }
        return out;
    }

    private static LocalDate date(LocalDate asOf) {
        return Objects.requireNonNull(asOf, "asOf");
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
