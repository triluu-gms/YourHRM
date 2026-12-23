package vn.yourhrm.people.internal.application.position;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.api.PositionDirectory;
import vn.yourhrm.people.api.PositionDirectory.PositionBudget;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Dev1 ppl-p2, BR-PPL-038: who holds which position (people side of position occupancy, BR-CORE-024) and the state
 * of each seat against Core's FTE budget (vacant / partly filled / filled / over budget). Holders are the current
 * assignment versions (any type: a concurrent line holds its seat with its FTE) of employments that are not cancelled
 * or terminated. Also the position-control check of an assignment (BR-CORE-023), applied by
 * {@code AssignmentReferences}: STRICT blocks, SOFT warns, OFF / no budget accepts.
 */
@Service
public class PositionIncumbencyService {

    /** One holder of a seat on the date. */
    public record Holder(UUID employmentId, String employeeNo, String displayName, BigDecimal fte,
            String assignmentType, UUID orgUnitId, LocalDate validFrom, LocalDate validTo, UUID photoDocumentId) {
    }

    /**
     * A seat on the date. {@code state}: VACANT, PARTIALLY_FILLED, FILLED, OVER_BUDGET, or NO_BUDGET when Core's
     * budget is not known. {@code holders} lists only the holders in the caller's scope; the counts cover everyone.
     */
    public record Occupancy(UUID positionId, String code, String title, UUID orgUnitId, BigDecimal fteBudget,
            String positionStatus, BigDecimal filledFte, int headcount, BigDecimal vacantFte, String state,
            List<Holder> holders) {
    }

    /** {@code decision}: OK, WARN (SOFT) or BLOCK (STRICT); reasons {@code position-full}, {@code position-frozen} ... */
    public record ControlResult(String mode, String decision, List<String> reasons, BigDecimal fteBudget,
            BigDecimal filledFte) {

        static final ControlResult OK = new ControlResult("OFF", "OK", List.of(), null, null);
    }

    /** A member of an org unit on a date (Core's reorg mapping list, C-10). */
    public record Member(UUID employmentId, UUID assignmentKey, String employeeNo, String displayName,
            UUID positionId) {
    }

    private final HrDb db;
    private final PositionDirectory directory;
    private final EmployeeAccess access;

    public PositionIncumbencyService(HrDb db, ObjectProvider<PositionDirectory> directory, EmployeeAccess access) {
        this.db = db;
        // CorePositionDirectory (over core.api.Positions); NONE only without Core (no budgets, control OFF)
        this.directory = directory.getIfAvailable(() -> PositionDirectory.NONE);
        this.access = access;
    }

    /**
     * Holders by position on {@code asOf}, system-to-system (no permission check), current tenant. Shape of Core's
     * {@code PositionHolders} SPI (implemented by {@code PeoplePositionHolders}).
     */
    @HrTransactional(readOnly = true)
    public Map<UUID, List<Holder>> holders(Collection<UUID> positionIds, LocalDate asOf) {
        Map<UUID, List<Holder>> out = new LinkedHashMap<>();
        if (positionIds.isEmpty()) {
            return out;
        }
        db.jdbc().sql("""
                        select a.position_id, a.employment_id, e.employee_no, p.full_name, a.fte, a.assignment_type,
                               a.org_unit_id, a.valid_from, a.valid_to, p.photo_document_id
                          from hr.assignment a
                          join hr.employment e on e.tenant_id = a.tenant_id and e.id = a.employment_id
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                         where a.tenant_id = :t and a.position_id in (:ids) and a.superseded_at is null
                           and a.valid_during @> cast(:d as date)
                           and e.status not in ('CANCELLED', 'TERMINATED')
                         order by a.position_id, a.assignment_type desc, e.employee_no""")
                .param("t", TenantContext.current().tenantId()).param("ids", Set.copyOf(positionIds))
                .param("d", asOf)
                .query((rs, n) -> out.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>())
                        .add(new Holder(rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                                rs.getBigDecimal(5), rs.getString(6), rs.getObject(7, UUID.class),
                                rs.getObject(8, LocalDate.class), rs.getObject(9, LocalDate.class),
                                rs.getObject(10, UUID.class))))
                .list();
        return out;
    }

    /**
     * Employees with an active assignment in {@code orgUnitId} on {@code on} (any type), system-to-system. Core's
     * {@code OrgUnitMembers} SPI (implemented by {@code PeoplePositionHolders}).
     */
    @HrTransactional(readOnly = true)
    public List<Member> members(UUID orgUnitId, LocalDate on) {
        return db.jdbc().sql("""
                        select a.employment_id, a.assignment_key, e.employee_no, p.full_name, a.position_id
                          from hr.assignment a
                          join hr.employment e on e.tenant_id = a.tenant_id and e.id = a.employment_id
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                         where a.tenant_id = :t and a.org_unit_id = :ou and a.superseded_at is null
                           and a.valid_during @> cast(:d as date) and e.status not in ('CANCELLED', 'TERMINATED')
                         order by e.employee_no""")
                .param("t", TenantContext.current().tenantId()).param("ou", orgUnitId).param("d", on)
                .query((rs, n) -> new Member(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class)))
                .list();
    }

    /**
     * The seats of an org unit (Core's positions of the unit plus any position held there) or of the given positions,
     * with their occupancy on {@code asOf}.
     */
    @HrTransactional(readOnly = true)
    public List<Occupancy> occupancy(UUID orgUnitId, Collection<UUID> positionIds, LocalDate asOf) {
        Set<UUID> ids = new LinkedHashSet<>(positionIds == null ? List.of() : positionIds);
        Map<UUID, PositionBudget> budgets = new LinkedHashMap<>();
        if (orgUnitId != null) {
            directory.ofOrgUnit(orgUnitId, asOf).forEach(b -> {
                budgets.put(b.positionId(), b);
                ids.add(b.positionId());
            });
            ids.addAll(db.jdbc().sql("""
                            select distinct a.position_id from hr.assignment a
                             where a.tenant_id = :t and a.org_unit_id = :ou and a.position_id is not null
                               and a.superseded_at is null and a.valid_during @> cast(:d as date)""")
                    .param("t", TenantContext.current().tenantId()).param("ou", orgUnitId).param("d", asOf)
                    .query(UUID.class).list());
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        budgets.putAll(directory.budgets(ids, asOf));
        Map<UUID, List<Holder>> held = holders(ids, asOf);
        List<Occupancy> out = new ArrayList<>();
        for (UUID id : ids) {
            List<Holder> hs = held.getOrDefault(id, List.of());
            PositionBudget b = budgets.get(id);
            BigDecimal filled = hs.stream().map(Holder::fte).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal budget = b == null ? null : b.fteBudget();
            List<Holder> visible = hs.stream()
                    .filter(h -> access.can(PeoplePermissions.POSITION_INCUMBENCY_VIEW, h.employmentId(), asOf))
                    .toList();
            out.add(new Occupancy(id, b == null ? null : b.code(), b == null ? null : b.title(),
                    b != null ? b.orgUnitId() : hs.isEmpty() ? null : hs.getFirst().orgUnitId(), budget,
                    b == null ? null : b.status(), filled, hs.size(),
                    budget == null ? null : budget.subtract(filled).max(BigDecimal.ZERO), state(budget, filled),
                    visible));
        }
        return out;
    }

    /** VACANT / PARTIALLY_FILLED / FILLED / OVER_BUDGET against the budget, NO_BUDGET without one. */
    public static String state(BigDecimal budget, BigDecimal filled) {
        if (budget == null) {
            return "NO_BUDGET";
        }
        if (filled.signum() == 0) {
            return "VACANT";
        }
        int c = filled.compareTo(budget);
        return c < 0 ? "PARTIALLY_FILLED" : c == 0 ? "FILLED" : "OVER_BUDGET";
    }

    /**
     * Position control for assigning {@code fte} of {@code excludingEmploymentId} to {@code positionId} from
     * {@code from} (BR-CORE-023): the employee's own current holding is not counted.
     */
    @HrTransactional(readOnly = true)
    public ControlResult check(UUID positionId, BigDecimal fte, LocalDate from, UUID excludingEmploymentId) {
        if (positionId == null) {
            return ControlResult.OK;
        }
        PositionBudget b = directory.budgets(List.of(positionId), from).get(positionId);
        if (b == null || b.controlMode() == null || "OFF".equals(b.controlMode())) {
            return ControlResult.OK;
        }
        BigDecimal filled = holders(List.of(positionId), from).getOrDefault(positionId, List.of()).stream()
                .filter(h -> !h.employmentId().equals(excludingEmploymentId))
                .map(Holder::fte).reduce(BigDecimal.ZERO, BigDecimal::add);
        return decide(b, filled, fte == null ? BigDecimal.ONE : fte);
    }

    /** The pure rule (unit-tested). */
    public static ControlResult decide(PositionBudget b, BigDecimal filledByOthers, BigDecimal fte) {
        List<String> reasons = new ArrayList<>();
        if ("FROZEN".equals(b.status())) {
            reasons.add("position-frozen");
        } else if (b.status() != null && !"ACTIVE".equals(b.status())) {
            reasons.add("position-not-active");
        }
        if (b.fteBudget() != null && filledByOthers.add(fte).compareTo(b.fteBudget()) > 0) {
            reasons.add("position-full");
        }
        String decision = reasons.isEmpty() ? "OK" : "STRICT".equals(b.controlMode()) ? "BLOCK" : "WARN";
        return new ControlResult(b.controlMode(), decision, List.copyOf(reasons), b.fteBudget(), filledByOthers);
    }
}
