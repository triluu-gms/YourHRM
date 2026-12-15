package vn.yourhrm.attendance.internal.application;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.saas.api.PublicDataProvider;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Time &amp; Attendance resources of the public API (BR-SAAS-055), entitlement {@code module.att}: daily timesheets,
 * leave requests (without the free-text reason and without any social-insurance claim data: health data, P3) and leave
 * balances per employment, leave type and year (sum of the balance ledger; the id is derived from the three keys).
 */
@Component
class AttendancePublicData implements PublicDataProvider {

    private static final List<Field> TIMESHEET = List.of(
            Field.of("id", FieldType.UUID, "Timesheet day id"),
            Field.of("employmentId", FieldType.UUID, "Employment"),
            Field.of("workDate", FieldType.DATE, "Work date"),
            Field.of("legalEntityId", FieldType.UUID, "Legal entity"),
            Field.of("orgUnitId", FieldType.UUID, "Org unit"),
            Field.of("shiftId", FieldType.UUID, "Shift"),
            Field.of("dayType", FieldType.STRING, "Day type (working day, weekend, holiday)"),
            Field.of("dayStatus", FieldType.STRING, "Processing status of the day"),
            Field.of("primaryCode", FieldType.STRING, "Main attendance code"),
            Field.of("firstInAt", FieldType.DATETIME, "First punch in"),
            Field.of("lastOutAt", FieldType.DATETIME, "Last punch out"),
            Field.of("scheduledHours", FieldType.DECIMAL, "Scheduled hours"),
            Field.of("workedHours", FieldType.DECIMAL, "Worked hours"),
            Field.of("lateMinutes", FieldType.INTEGER, "Late minutes"),
            Field.of("earlyMinutes", FieldType.INTEGER, "Early-leave minutes"),
            Field.of("absentHours", FieldType.DECIMAL, "Absent hours"),
            Field.of("nightHours", FieldType.DECIMAL, "Night hours"),
            Field.of("dayValue", FieldType.DECIMAL, "Day value (workday units)"));

    private static final List<Field> LEAVE_REQUEST = List.of(
            Field.of("id", FieldType.UUID, "Leave request id"),
            Field.of("employmentId", FieldType.UUID, "Employment"),
            Field.of("legalEntityId", FieldType.UUID, "Legal entity"),
            Field.of("leaveTypeId", FieldType.UUID, "Leave type"),
            Field.of("leaveTypeCode", FieldType.STRING, "Leave type code"),
            Field.of("startDate", FieldType.DATE, "First day"),
            Field.of("endDate", FieldType.DATE, "Last day"),
            Field.of("startPart", FieldType.STRING, "Part of the first day"),
            Field.of("endPart", FieldType.STRING, "Part of the last day"),
            Field.of("durationDays", FieldType.DECIMAL, "Duration in days"),
            Field.of("durationHours", FieldType.DECIMAL, "Duration in hours (hourly leave)"),
            Field.of("status", FieldType.STRING, "Request status"),
            Field.of("decidedAt", FieldType.DATETIME, "Approved / rejected at"));

    private static final List<Field> LEAVE_BALANCE = List.of(
            Field.of("id", FieldType.UUID, "Stable id of employment + leave type + year"),
            Field.of("employmentId", FieldType.UUID, "Employment"),
            Field.of("legalEntityId", FieldType.UUID, "Legal entity"),
            Field.of("leaveTypeCode", FieldType.STRING, "Leave type code"),
            Field.of("leaveYear", FieldType.INTEGER, "Leave year"),
            Field.of("unit", FieldType.STRING, "Unit (DAY / HOUR)"),
            Field.of("balance", FieldType.DECIMAL, "Balance (sum of the ledger)"),
            Field.of("asOf", FieldType.DATE, "Ledger entries up to this date"));

    private static final ScopePredicate.Columns COLUMNS =
            new ScopePredicate.Columns("x.legal_entity_id", "x.org_unit_id", null, "x.employment_id");

    private final AttDb db;

    AttendancePublicData(AttDb db) {
        this.db = db;
    }

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<Resource> resources() {
        Filter emp = new Filter("employmentId", FieldType.UUID, "Only this employment");
        Filter from = new Filter("from", FieldType.DATE, "From this date");
        Filter to = new Filter("to", FieldType.DATE, "Up to this date");
        return List.of(
                new Resource("daily-timesheets", "att", "attendance:read", "module.att", "Daily timesheets",
                        "Bảng công ngày", TIMESHEET, List.of(emp, from, to)),
                new Resource("leave-requests", "att", "leave:read", "module.att", "Leave requests", "Đơn nghỉ phép",
                        LEAVE_REQUEST, List.of(emp, from, to, new Filter("status", FieldType.STRING, "Status"))),
                new Resource("leave-balances", "att", "leave:read", "module.att",
                        "Leave balances per employment, type and year", "Số dư phép", LEAVE_BALANCE, List.of(emp,
                                new Filter("leaveYear", FieldType.INTEGER, "Leave year"),
                                new Filter("asOf", FieldType.DATE, "Ledger entries up to this date (default today)"))));
    }

    @Override
    @AttTransactional(readOnly = true)
    public List<Map<String, Object>> list(Query q) {
        return switch (q.resource()) {
            case "daily-timesheets" -> timesheets(q);
            case "leave-requests" -> leaveRequests(q);
            case "leave-balances" -> balances(q);
            default -> List.of();
        };
    }

    private List<Map<String, Object>> timesheets(Query q) {
        SqlFragment scope = q.scope().toSql(COLUMNS, "s");
        return db.jdbc().sql("select x.id, x.employment_id as \"employmentId\", x.work_date as \"workDate\","
                        + " x.legal_entity_id as \"legalEntityId\", x.org_unit_id as \"orgUnitId\", x.shift_id as \"shiftId\","
                        + " x.day_type as \"dayType\", x.day_status as \"dayStatus\", x.primary_code as \"primaryCode\","
                        + " x.first_in_at as \"firstInAt\", x.last_out_at as \"lastOutAt\","
                        + " x.scheduled_hours as \"scheduledHours\", x.worked_hours as \"workedHours\","
                        + " x.late_min as \"lateMinutes\", x.early_min as \"earlyMinutes\", x.absent_hours as \"absentHours\","
                        + " x.night_hours as \"nightHours\", x.day_value as \"dayValue\""
                        + " from att.daily_timesheet x where x.tenant_id = :t and " + scope.sql()
                        + " and (cast(:after as uuid) is null or x.id > :after)"
                        + " and (cast(:id as uuid) is null or x.id = :id)"
                        + " and (cast(:le as uuid) is null or x.legal_entity_id = :le)"
                        + " and (cast(:emp as uuid) is null or x.employment_id = :emp)"
                        + " and (cast(:from as date) is null or x.work_date >= :from)"
                        + " and (cast(:to as date) is null or x.work_date <= :to)"
                        + " order by x.id limit :n")
                .param("t", TenantContext.current().tenantId()).param("after", q.after())
                .param("id", q.filter("id")).param("le", q.filter("legalEntityId"))
                .param("emp", q.filter("employmentId")).param("from", q.filter("from")).param("to", q.filter("to"))
                .param("n", q.limit() + 1).params(scope.params())
                .query((rs, n) -> PublicDataProvider.row(rs, TIMESHEET)).list();
    }

    private List<Map<String, Object>> leaveRequests(Query q) {
        SqlFragment scope = q.scope().toSql(COLUMNS, "s");
        return db.jdbc().sql("select x.id, x.employment_id as \"employmentId\", x.legal_entity_id as \"legalEntityId\","
                        + " x.leave_type_id as \"leaveTypeId\", lt.code as \"leaveTypeCode\","
                        + " x.start_date as \"startDate\", x.end_date as \"endDate\", x.start_part as \"startPart\","
                        + " x.end_part as \"endPart\", x.duration_days as \"durationDays\","
                        + " x.duration_hours as \"durationHours\", x.status, x.decided_at as \"decidedAt\""
                        + " from att.leave_request x"
                        + " left join att.leave_type lt on lt.tenant_id = x.tenant_id and lt.id = x.leave_type_id"
                        + " where x.tenant_id = :t and " + scope.sql()
                        + " and (cast(:after as uuid) is null or x.id > :after)"
                        + " and (cast(:id as uuid) is null or x.id = :id)"
                        + " and (cast(:le as uuid) is null or x.legal_entity_id = :le)"
                        + " and (cast(:emp as uuid) is null or x.employment_id = :emp)"
                        + " and (cast(:from as date) is null or x.end_date >= :from)"
                        + " and (cast(:to as date) is null or x.start_date <= :to)"
                        + " and (cast(:st as text) is null or x.status = :st)"
                        + " order by x.id limit :n")
                .param("t", TenantContext.current().tenantId()).param("after", q.after())
                .param("id", q.filter("id")).param("le", q.filter("legalEntityId"))
                .param("emp", q.filter("employmentId")).param("from", q.filter("from")).param("to", q.filter("to"))
                .param("st", q.filter("status")).param("n", q.limit() + 1).params(scope.params())
                .query((rs, n) -> PublicDataProvider.row(rs, LEAVE_REQUEST)).list();
    }

    private List<Map<String, Object>> balances(Query q) {
        SqlFragment scope = q.scope().toSql(COLUMNS, "s");
        Object year = q.filter("leaveYear");
        return db.jdbc().sql("select * from (select md5(x.employment_id::text || '|' || x.leave_type_code || '|'"
                        + "   || x.leave_year)::uuid as id, x.employment_id as \"employmentId\","
                        + "   min(x.legal_entity_id::text)::uuid as \"legalEntityId\", x.leave_type_code as \"leaveTypeCode\","
                        + "   x.leave_year as \"leaveYear\", min(x.unit) as unit, sum(x.quantity) as balance,"
                        + "   cast(:asOf as date) as \"asOf\""
                        + "  from att.leave_balance_ledger x where x.tenant_id = :t and " + scope.sql()
                        + "   and x.txn_date <= :asOf"
                        + "   and (cast(:le as uuid) is null or x.legal_entity_id = :le)"
                        + "   and (cast(:emp as uuid) is null or x.employment_id = :emp)"
                        + "   and (cast(:yr as int) is null or x.leave_year = :yr)"
                        + "  group by x.employment_id, x.leave_type_code, x.leave_year) b"
                        + " where (cast(:after as uuid) is null or b.id > :after)"
                        + " and (cast(:id as uuid) is null or b.id = :id)"
                        + " order by b.id limit :n")
                .param("t", TenantContext.current().tenantId()).param("asOf", q.asOf()).param("after", q.after())
                .param("id", q.filter("id")).param("le", q.filter("legalEntityId"))
                .param("emp", q.filter("employmentId"))
                .param("yr", year == null ? null : ((Long) year).intValue())
                .param("n", q.limit() + 1).params(scope.params())
                .query((rs, n) -> PublicDataProvider.row(rs, LEAVE_BALANCE)).list();
    }
}
