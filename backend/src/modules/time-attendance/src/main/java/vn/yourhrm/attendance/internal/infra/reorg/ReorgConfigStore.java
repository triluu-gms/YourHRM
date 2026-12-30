package vn.yourhrm.attendance.internal.infra.reorg;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * ATT-P2C-07: what T&amp;A configures on an org unit itself on a date: the policy kinds with an ORG_UNIT assignment
 * ({@code att.policy_assignment} to an ACTIVE set) and whether an ACTIVE schedule rule names the unit
 * ({@code att.schedule_assignment_rule}). Both resolvers match the exact unit (no inheritance), so a unit without
 * such a row falls back to the employee-group / legal-entity / tenant defaults.
 */
@Component
public class ReorgConfigStore {

    /** Pseudo kind of the schedule rule in {@link #ownConfig}. */
    public static final String SCHEDULE = "SCHEDULE";

    private final AttDb db;

    public ReorgConfigStore(AttDb db) {
        this.db = db;
    }

    /** Per unit, the policy kinds (TOLERANCE, OT_DETECTION, TOIL) and {@link #SCHEDULE} it has itself on {@code day}. */
    public Map<UUID, Set<String>> ownConfig(Collection<UUID> orgUnitIds, LocalDate day) {
        Map<UUID, Set<String>> out = new HashMap<>();
        if (orgUnitIds.isEmpty()) {
            return out;
        }
        List<UUID> ids = List.copyOf(orgUnitIds);
        List<Object[]> rows = db.jdbc().sql("""
                        select a.org_unit_id, a.policy_kind
                          from att.policy_assignment a
                          join att.policy_set s on s.tenant_id = a.tenant_id and s.id = a.policy_set_id
                         where a.tenant_id = :t and a.target_type = 'ORG_UNIT' and a.org_unit_id in (:ids)
                           and a.valid_during @> cast(:d as date) and s.status = 'ACTIVE'
                        union
                        select r.org_unit_id, 'SCHEDULE'
                          from att.schedule_assignment_rule r
                         where r.tenant_id = :t and r.org_unit_id in (:ids) and r.status = 'ACTIVE'
                           and r.valid_during @> cast(:d as date)""")
                .param("t", TenantContext.current().tenantId()).param("ids", ids).param("d", day)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getString(2)}).list();
        for (Object[] r : rows) {
            out.computeIfAbsent((UUID) r[0], k -> new TreeSet<>()).add((String) r[1]);
        }
        return out;
    }
}
