package vn.yourhrm.attendance.internal.application.schedule;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The published roster lines that override an employment's pattern days (BR-ATT-017): the line of a PUBLISHED roster
 * for the employment and date; when two published rosters cover the date (publishing refuses it, but a later
 * correction may), the most recently published one wins. Lines of DRAFT or CANCELLED rosters never reach the plan.
 */
@Component
public class PlanOverlays {

    /** A roster day: {@code dayKind} WORK / REST / OFF, {@code shiftId} only for WORK. */
    public record RosterDay(String dayKind, UUID shiftId, UUID rosterId, UUID lineId) {
    }

    private final AttDb db;

    PlanOverlays(AttDb db) {
        this.db = db;
    }

    public Map<LocalDate, RosterDay> publishedRoster(UUID employmentId, LocalDate from, LocalDate to) {
        Map<LocalDate, RosterDay> out = new HashMap<>();
        db.jdbc().sql("""
                        select distinct on (l.work_date) l.work_date, l.day_kind, l.shift_id, r.id, l.id
                          from att.roster_line l
                          join att.roster r on r.tenant_id = l.tenant_id and r.id = l.roster_id
                         where l.tenant_id = :t and l.employment_id = :e and r.status = 'PUBLISHED'
                           and l.work_date between :f and :to
                         order by l.work_date, r.published_at desc, r.id desc""")
                .param("t", TenantContext.current().tenantId()).param("e", employmentId).param("f", from)
                .param("to", to)
                .query((rs, n) -> {
                    out.put(rs.getObject(1, LocalDate.class), new RosterDay(rs.getString(2),
                            rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class)));
                    return 1;
                }).list();
        return out;
    }
}
