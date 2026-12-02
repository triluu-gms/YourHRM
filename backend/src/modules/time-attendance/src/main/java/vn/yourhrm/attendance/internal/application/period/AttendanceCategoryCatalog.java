package vn.yourhrm.attendance.internal.application.period;

import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendanceCategories;
import vn.yourhrm.attendance.internal.domain.period.ResultLines;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@link AttendanceCategories}: the category names {@link ResultLines} writes, as a set Payroll can check formulas
 * against. Keep {@link #FIXED} in step with {@code ResultLines} when a rule version adds a category.
 */
@Service
class AttendanceCategoryCatalog implements AttendanceCategories {

    /** Categories every tenant's results can carry (ResultLines rule version ATT-RESULT-2). */
    static final List<String> FIXED = List.of("STD_DAYS", "STD_HOURS", "WFH_DAYS", "SI_NONWORK_DAYS",
            "MEAL_ELIGIBLE_DAYS", "NIGHT_HOURS", "LATE_MIN", "EARLY_MIN", "LATE_COUNT", "EARLY_COUNT",
            "MISSING_PUNCH_COUNT", "TRIP_DAYS." + ResultLines.TRIP_DOMESTIC, "TRIP_DAYS." + ResultLines.TRIP_OVERSEAS,
            "PAID_LEAVE_DAYS", "SI_LEAVE_DAYS", "UNPAID_DAYS");

    /** Overtime categories ({@code att.overtime_result.ot_category}). */
    static final List<String> OVERTIME = List.of("OT-WD", "OT-RD", "OT-PH", "OT-WD-N", "OT-RD-N", "OT-PH-N");

    private static final Set<String> TYPED = Set.of("PAID_LEAVE_DAYS", "SI_LEAVE_DAYS", "UNPAID_DAYS");
    private static final Pattern SUB = Pattern.compile("[A-Za-z0-9_-]+");

    private final AttDb db;

    AttendanceCategoryCatalog(AttDb db) {
        this.db = db;
    }

    @Override
    @AttTransactional(readOnly = true)
    public SortedSet<String> categories() {
        SortedSet<String> out = new TreeSet<>(FIXED);
        OVERTIME.forEach(c -> out.add("OT_HOURS." + c));
        var t = TenantContext.current().tenantId();
        db.jdbc().sql("""
                        select distinct payroll_category, payroll_sub_code from att.attendance_code
                         where tenant_id in (:t, sys.global_tenant_id()) and payroll_category is not null""")
                .param("t", t)
                .query((rs, n) -> {
                    String category = rs.getString("payroll_category");
                    String sub = rs.getString("payroll_sub_code");
                    return TYPED.contains(category) && sub != null && SUB.matcher(sub).matches()
                            ? category + "." + sub : category;
                })
                .list().forEach(out::add);
        db.jdbc().sql("""
                        select distinct shift_group_code from att.shift_definition
                         where tenant_id in (:t, sys.global_tenant_id()) and shift_group_code is not null""")
                .param("t", t).query(String.class).list().forEach(g -> out.add("SHIFT_COUNT." + g));
        return out;
    }
}
