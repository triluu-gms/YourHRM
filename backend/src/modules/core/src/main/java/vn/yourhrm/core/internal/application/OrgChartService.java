package vn.yourhrm.core.internal.application;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.PositionHolders.Holder;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The interactive org chart (BR-CORE-016; Dev1 core-p2): the units in effect on a date with their manager and seat
 * figures, and optionally the positions with their holders (People's {@code PositionHolders}) and a vacancy flag.
 * Scoped by {@code core.org_chart.view} on the org units. Export to PDF / PNG is done by the client from the rendered
 * chart (no personal data leaves the server beyond what is shown).
 */
@Service
public class OrgChartService {

    private static final ScopePredicate.Columns UNIT_COLUMNS =
            new ScopePredicate.Columns("v.legal_entity_id", "v.org_unit_id", "v.location_id", null);

    private final JdbcClient jdbc;
    private final AuthorizationService authz;
    private final PositionService positions;
    private final BusinessClock clock;

    public OrgChartService(JdbcClient jdbc, AuthorizationService authz, PositionService positions, BusinessClock clock) {
        this.jdbc = jdbc;
        this.authz = authz;
        this.positions = positions;
        this.clock = clock;
    }

    public record OrgChart(LocalDate asOf, boolean withPositions, List<UnitNode> units, List<PositionNode> positions) {
    }

    public record UnitNode(UUID id, String code, String name, String nameEn, UUID parentId, String typeCode,
            String typeName, int depth, UUID managerUserId, String managerName, UUID managerPositionId,
            String managerPositionCode, List<String> managerPositionHolders, int positionCount, BigDecimal fteBudget,
            BigDecimal filledFte, int vacantPositions, int holderCount, int inRecruitment) {
    }

    public record PositionNode(UUID id, String code, String title, UUID orgUnitId, UUID reportsToPositionId,
            String status, boolean critical, BigDecimal fteBudget, BigDecimal filledFte, boolean vacant,
            int inRecruitment, List<HolderNode> holders) {
    }

    public record HolderNode(UUID employmentId, String employeeNo, String displayName, BigDecimal fte,
            UUID photoDocumentId) {
    }

    @Transactional(readOnly = true)
    public OrgChart chart(LocalDate asOf, UUID rootId, boolean withPositions) {
        LocalDate date = asOf == null ? clock.today() : asOf;
        UUID tenant = TenantContext.current().tenantId();
        String rootPath = null;
        if (rootId != null) {
            rootPath = jdbc.sql("""
                            select cast(path as text) from core.org_unit_version
                             where tenant_id = :t and org_unit_id = :id and valid_during @> cast(:d as date)""")
                    .param("t", tenant).param("id", rootId).param("d", date).query(String.class).optional()
                    .orElseThrow(() -> ApiException.notFound("Org unit", rootId));
        }
        SqlFragment scope = authz.scopeFor(CorePermissions.ORG_CHART_VIEW, date).toSql(UNIT_COLUMNS, "s");
        record Unit(UUID id, String code, String name, String nameEn, UUID parentId, String typeCode, String typeName,
                int depth, UUID managerUserId, String managerName, UUID managerPositionId, String managerPositionCode) {
        }
        List<Unit> units = jdbc.sql("""
                        select v.org_unit_id, u.code, v.name_vi, v.name_en, v.parent_id, t.code as type_code,
                               t.name_vi as type_name, v.depth, v.manager_user_id,
                               coalesce(mgr.display_name, mgr.login) as mgr_name, v.manager_position_id,
                               mp.code as mpos_code
                          from core.org_unit_version v
                          join core.org_unit u on u.tenant_id = v.tenant_id and u.id = v.org_unit_id
                          join core.org_unit_type t on t.tenant_id = v.tenant_id and t.id = v.org_unit_type_id
                          left join core.user_account mgr on mgr.tenant_id = v.tenant_id and mgr.id = v.manager_user_id
                          left join core.position mp on mp.tenant_id = v.tenant_id and mp.id = v.manager_position_id
                         where v.tenant_id = :t and v.valid_during @> cast(:d as date) and v.status = 'ACTIVE'
                           and (cast(:root as text) is null or v.path <@ cast(:root as ltree))
                           and\s""" + scope.sql() + " order by v.path, v.sort_order")
                .param("t", tenant).param("d", date).param("root", rootPath).params(scope.params())
                .query((rs, n) -> new Unit(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7), rs.getInt(8),
                        rs.getObject(9, UUID.class), rs.getString(10), rs.getObject(11, UUID.class), rs.getString(12)))
                .list();
        List<UUID> unitIds = units.stream().map(Unit::id).toList();
        record Pos(UUID id, String code, String title, UUID orgUnitId, UUID reportsTo, String status, boolean critical,
                BigDecimal fte) {
        }
        List<Pos> seats = unitIds.isEmpty() ? List.of() : jdbc.sql("""
                        select v.position_id, p.code, coalesce(v.title_override, jt.name_vi), v.org_unit_id,
                               v.reports_to_position_id, v.status, v.is_critical, v.fte_budget
                          from core.position_version v
                          join core.position p on p.tenant_id = v.tenant_id and p.id = v.position_id
                          join core.job_title jt on jt.tenant_id = v.tenant_id and jt.id = v.job_title_id
                         where v.tenant_id = :t and v.valid_during @> cast(:d as date) and v.status <> 'CLOSED'
                           and v.org_unit_id in (:units)
                         order by p.code""")
                .param("t", tenant).param("d", date).param("units", unitIds)
                .query((rs, n) -> new Pos(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getString(6), rs.getBoolean(7),
                        rs.getBigDecimal(8).setScale(2, RoundingMode.HALF_UP)))
                .list();
        List<UUID> seatIds = new ArrayList<>(seats.stream().map(Pos::id).toList());
        units.stream().map(Unit::managerPositionId).filter(java.util.Objects::nonNull)
                .filter(id -> !seatIds.contains(id)).forEach(seatIds::add);
        Map<UUID, List<Holder>> held = positions.holderMap(seatIds, date);
        Map<UUID, Integer> recruiting = positions.recruiting(seatIds);
        Map<UUID, List<Pos>> byUnit = new HashMap<>();
        seats.forEach(s -> byUnit.computeIfAbsent(s.orgUnitId(), k -> new ArrayList<>()).add(s));

        List<UnitNode> unitNodes = new ArrayList<>();
        for (Unit u : units) {
            List<Pos> ps = byUnit.getOrDefault(u.id(), List.of());
            BigDecimal budget = BigDecimal.ZERO;
            BigDecimal filled = BigDecimal.ZERO;
            int vacant = 0;
            int holders = 0;
            int rec = 0;
            for (Pos p : ps) {
                List<Holder> h = held.getOrDefault(p.id(), List.of());
                BigDecimal f = PositionService.sumFte(h);
                budget = budget.add(p.fte());
                filled = filled.add(f);
                holders += h.size();
                rec += recruiting.getOrDefault(p.id(), 0);
                if (f.compareTo(p.fte()) < 0 && "ACTIVE".equals(p.status())) {
                    vacant++;
                }
            }
            List<String> managerHolders = u.managerPositionId() == null ? List.of()
                    : held.getOrDefault(u.managerPositionId(), List.of()).stream().map(Holder::displayName).toList();
            unitNodes.add(new UnitNode(u.id(), u.code(), u.name(), u.nameEn(), u.parentId(), u.typeCode(),
                    u.typeName(), u.depth(), u.managerUserId(), u.managerName(), u.managerPositionId(),
                    u.managerPositionCode(), managerHolders, ps.size(), budget, filled, vacant, holders, rec));
        }
        List<PositionNode> positionNodes = List.of();
        if (withPositions) {
            positionNodes = seats.stream().map(p -> {
                List<Holder> h = held.getOrDefault(p.id(), List.of());
                BigDecimal f = PositionService.sumFte(h);
                return new PositionNode(p.id(), p.code(), p.title(), p.orgUnitId(), p.reportsTo(), p.status(),
                        p.critical(), p.fte(), f, "ACTIVE".equals(p.status()) && f.compareTo(p.fte()) < 0,
                        recruiting.getOrDefault(p.id(), 0),
                        h.stream().map(x -> new HolderNode(x.employmentId(), x.employeeNo(), x.displayName(), x.fte(),
                                x.photoDocumentId())).toList());
            }).toList();
        }
        return new OrgChart(date, withPositions, unitNodes, positionNodes);
    }
}
