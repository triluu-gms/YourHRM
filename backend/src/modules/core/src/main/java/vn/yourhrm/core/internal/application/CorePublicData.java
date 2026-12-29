package vn.yourhrm.core.internal.application;

import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.saas.api.PublicDataProvider;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Core's resources of the public API (BR-SAAS-055): organisation units and positions, each as its version in force on
 * {@code asOf} (default today). Read-only, own transaction, limited to the API client's legal entities.
 */
@Component
class CorePublicData implements PublicDataProvider {

    private static final List<Field> ORG_UNIT = List.of(
            Field.of("id", FieldType.UUID, "Org unit id"),
            Field.of("code", FieldType.STRING, "Org unit code"),
            Field.of("name", FieldType.STRING, "Name (Vietnamese)"),
            Field.of("nameEn", FieldType.STRING, "Name (English)"),
            Field.of("parentId", FieldType.UUID, "Parent org unit"),
            Field.of("orgUnitTypeId", FieldType.UUID, "Org unit type"),
            Field.of("legalEntityId", FieldType.UUID, "Legal entity"),
            Field.of("locationId", FieldType.UUID, "Location"),
            Field.of("costCentreId", FieldType.UUID, "Cost centre"),
            Field.of("managerPositionId", FieldType.UUID, "Manager position"),
            Field.of("status", FieldType.STRING, "Status"),
            Field.of("validFrom", FieldType.DATE, "Version valid from"),
            Field.of("validTo", FieldType.DATE, "Version valid to (exclusive)"));

    private static final List<Field> POSITION = List.of(
            Field.of("id", FieldType.UUID, "Position id"),
            Field.of("code", FieldType.STRING, "Position code"),
            Field.of("title", FieldType.STRING, "Title override"),
            Field.of("jobTitleId", FieldType.UUID, "Job title"),
            Field.of("orgUnitId", FieldType.UUID, "Org unit"),
            Field.of("legalEntityId", FieldType.UUID, "Legal entity"),
            Field.of("locationId", FieldType.UUID, "Location"),
            Field.of("reportsToPositionId", FieldType.UUID, "Reports to position"),
            Field.of("fteBudget", FieldType.DECIMAL, "Budgeted FTE"),
            Field.of("status", FieldType.STRING, "Status"),
            Field.of("critical", FieldType.BOOLEAN, "Critical position"),
            Field.of("validFrom", FieldType.DATE, "Version valid from"),
            Field.of("validTo", FieldType.DATE, "Version valid to (exclusive)"));

    private static final Filter AS_OF = new Filter("asOf", FieldType.DATE, "Version in force on this date (default today)");

    private final JdbcClient jdbc;

    CorePublicData(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String module() {
        return "core";
    }

    @Override
    public List<Resource> resources() {
        return List.of(
                new Resource("org-units", "core", "org_units:read", null, "Organisation units",
                        "Đơn vị tổ chức", ORG_UNIT,
                        List.of(AS_OF, new Filter("parentId", FieldType.UUID, "Children of this org unit"))),
                new Resource("positions", "core", "positions:read", null, "Positions", "Vị trí", POSITION,
                        List.of(AS_OF, new Filter("orgUnitId", FieldType.UUID, "Positions of this org unit"))));
    }

    @Override
    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(Query q) {
        return switch (q.resource()) {
            case "org-units" -> orgUnits(q);
            case "positions" -> positions(q);
            default -> List.of();
        };
    }

    private List<Map<String, Object>> orgUnits(Query q) {
        SqlFragment scope = q.scope().toSql(new ScopePredicate.Columns("v.legal_entity_id", null, null, null), "s");
        return jdbc.sql("""
                        select o.id, o.code, v.name_vi as name, v.name_en as "nameEn", v.parent_id as "parentId",
                               v.org_unit_type_id as "orgUnitTypeId", v.legal_entity_id as "legalEntityId",
                               v.location_id as "locationId", v.cost_centre_id as "costCentreId",
                               v.manager_position_id as "managerPositionId", v.status, v.valid_from as "validFrom",
                               v.valid_to as "validTo"
                          from core.org_unit o
                          join core.org_unit_version v on v.tenant_id = o.tenant_id and v.org_unit_id = o.id
                                                     and v.valid_during @> cast(:asOf as date)
                         where o.tenant_id = :t and""" + " " + scope.sql() + """
                           and (cast(:after as uuid) is null or o.id > :after)
                           and (cast(:id as uuid) is null or o.id = :id)
                           and (cast(:le as uuid) is null or v.legal_entity_id = :le)
                           and (cast(:parent as uuid) is null or v.parent_id = :parent)
                         order by o.id limit :n""")
                .param("t", TenantContext.current().tenantId()).param("asOf", q.asOf()).param("after", q.after())
                .param("id", q.filter("id")).param("le", q.filter("legalEntityId"))
                .param("parent", q.filter("parentId")).param("n", q.limit() + 1).params(scope.params())
                .query((rs, n) -> PublicDataProvider.row(rs, ORG_UNIT)).list();
    }

    private List<Map<String, Object>> positions(Query q) {
        SqlFragment scope = q.scope().toSql(new ScopePredicate.Columns("v.legal_entity_id", null, null, null), "s");
        return jdbc.sql("""
                        select p.id, p.code, v.title_override as title, v.job_title_id as "jobTitleId",
                               v.org_unit_id as "orgUnitId", v.legal_entity_id as "legalEntityId",
                               v.location_id as "locationId", v.reports_to_position_id as "reportsToPositionId",
                               v.fte_budget as "fteBudget", v.status, v.is_critical as critical,
                               v.valid_from as "validFrom", v.valid_to as "validTo"
                          from core.position p
                          join core.position_version v on v.tenant_id = p.tenant_id and v.position_id = p.id
                                                     and v.valid_during @> cast(:asOf as date)
                         where p.tenant_id = :t and""" + " " + scope.sql() + """
                           and (cast(:after as uuid) is null or p.id > :after)
                           and (cast(:id as uuid) is null or p.id = :id)
                           and (cast(:le as uuid) is null or v.legal_entity_id = :le)
                           and (cast(:ou as uuid) is null or v.org_unit_id = :ou)
                         order by p.id limit :n""")
                .param("t", TenantContext.current().tenantId()).param("asOf", q.asOf()).param("after", q.after())
                .param("id", q.filter("id")).param("le", q.filter("legalEntityId"))
                .param("ou", q.filter("orgUnitId")).param("n", q.limit() + 1).params(scope.params())
                .query((rs, n) -> PublicDataProvider.row(rs, POSITION)).list();
    }
}
