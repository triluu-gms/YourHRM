package vn.yourhrm.people.internal.application.person;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.saas.api.ReportDefinition;
import vn.yourhrm.saas.api.ReportDefinition.Column;
import vn.yourhrm.saas.api.ReportDefinition.ColumnType;
import vn.yourhrm.saas.api.ReportDefinition.Kind;
import vn.yourhrm.saas.api.ReportDefinition.ParamType;
import vn.yourhrm.saas.api.ReportDefinition.Parameter;
import vn.yourhrm.saas.api.ReportDefinition.Sensitivity;
import vn.yourhrm.saas.api.ReportProvider;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * People's entries in the SaaS report catalogue (BR-SAAS-046, US-SAAS-046 / 049; BR-PPL-152):
 * <ul>
 * <li>{@code hr.employees} (LIST): the export of the employee list screen ({@code GET /api/v1/people/employees}) with
 * the same filters, sort and as-of rule;</li>
 * <li>{@code hr.employee_roster} (REPORT): the roster of employments in force on a date, per legal entity / status.</li>
 * </ul>
 * Rows are limited to the caller's scope of {@code hr.employee.view} (the predicate resolved by the framework) and
 * read through {@code hr.v_person_masked} with the caller's mask level; date of birth and the masked ID number are
 * PII columns the framework hides as well. Downloading needs {@code hr.employee.export}.
 */
@Component
class EmployeeReports implements ReportProvider {

    static final String LIST = "hr.employees";
    static final String ROSTER = "hr.employee_roster";

    private static final List<Column> COLUMNS = List.of(
            Column.of("employeeNo", "Mã nhân viên", "Employee number", ColumnType.TEXT),
            Column.of("fullName", "Họ và tên", "Full name", ColumnType.TEXT),
            new Column("birthDate", "Ngày sinh", "Date of birth", ColumnType.DATE, Sensitivity.PII),
            Column.of("gender", "Giới tính", "Gender", ColumnType.TEXT),
            new Column("nationalIdMasked", "Số CCCD / hộ chiếu", "ID number", ColumnType.TEXT, Sensitivity.PII),
            Column.of("status", "Trạng thái", "Status", ColumnType.TEXT),
            Column.of("hireDate", "Ngày vào làm", "Hire date", ColumnType.DATE),
            Column.of("endDate", "Ngày nghỉ việc", "End date", ColumnType.DATE),
            Column.of("workerCategory", "Loại người lao động", "Worker category", ColumnType.TEXT),
            Column.of("employeeCategory", "Nhóm nhân viên", "Employee category", ColumnType.TEXT),
            Column.of("legalEntityId", "Pháp nhân (ID)", "Legal entity (id)", ColumnType.TEXT),
            Column.of("orgUnitId", "Đơn vị (ID)", "Org unit (id)", ColumnType.TEXT));

    private static final Parameter STATUS = new Parameter("status", ParamType.ENUM, false, "Trạng thái", "Status",
            List.copyOf(new java.util.TreeSet<>(EmployeeDirectoryService.STATUSES)), null);

    private final HrDb db;

    EmployeeReports(HrDb db) {
        this.db = db;
    }

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<ReportDefinition> reports() {
        return List.of(
                new ReportDefinition(LIST, "hr", Kind.LIST, "Danh sách nhân viên", "Employee list", null, null,
                        "EMPLOYEE", PeoplePermissions.EMPLOYEE_VIEW, PeoplePermissions.EMPLOYEE_EXPORT, null, "OLTP",
                        List.of(Parameter.of("q", ParamType.TEXT, false, "Tìm kiếm", "Search"),
                                Parameter.of("legalEntityId", ParamType.UUID, false, "Pháp nhân", "Legal entity"),
                                Parameter.of("orgUnitId", ParamType.UUID, false, "Đơn vị", "Org unit"), STATUS,
                                Parameter.of("workerCategoryCode", ParamType.TEXT, false, "Loại người lao động",
                                        "Worker category"),
                                Parameter.of("employeeCategoryCode", ParamType.TEXT, false, "Nhóm nhân viên",
                                        "Employee category"),
                                Parameter.of("asOf", ParamType.DATE, false, "Tại ngày", "As of")),
                        COLUMNS),
                new ReportDefinition(ROSTER, "hr", Kind.REPORT, "Danh sách lao động tại ngày", "Employee roster",
                        "Người lao động đang có quan hệ lao động tại ngày, theo pháp nhân và trạng thái",
                        "Employments in force on a date, by legal entity and status", "HEADCOUNT",
                        PeoplePermissions.EMPLOYEE_VIEW, PeoplePermissions.EMPLOYEE_EXPORT, null, "OLTP",
                        List.of(Parameter.of("asOf", ParamType.DATE, false, "Tại ngày", "As of"),
                                Parameter.of("legalEntityId", ParamType.UUID, false, "Pháp nhân", "Legal entity"),
                                STATUS),
                        COLUMNS));
    }

    @Override
    @HrTransactional(readOnly = true)
    public void run(Query q, RowSink sink) {
        // the masking views read app.mask_level on People's own connection (HrMasking): the caller's level
        db.jdbc().sql("select set_config('app.mask_level', :l, true)").param("l", q.maskLevel().name())
                .query((rs, n) -> 1).single();
        LocalDate asOf = q.asOf();
        SqlFragment scope = q.scope().toSql(EmployeeAccess.COLUMNS, "s");
        String search = q.param("q") instanceof String s && !s.isBlank() ? s.trim() : null;
        db.jdbc().sql("select e.employee_no, p.full_name, p.birth_date, p.gender_code, p.national_id_masked,"
                        + " e.status, e.hire_date, e.end_date, e.worker_category_code, e.employee_category_code,"
                        + " e.legal_entity_id, pa.org_unit_id from " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN
                        + " join hr.v_person_masked p on p.tenant_id = e.tenant_id and p.id = e.person_id"
                        + " join hr.person px on px.tenant_id = e.tenant_id and px.id = e.person_id"
                        + " where e.tenant_id = :t and " + scope.sql()
                        + " and (cast(:q as text) is null or px.full_name_search like '%' || sys.search_key(:q) || '%'"
                        + "      or e.employee_no ilike :q || '%')"
                        + " and (cast(:le as uuid) is null or e.legal_entity_id = :le)"
                        + " and (cast(:ou as uuid) is null or pa.org_unit_id = :ou)"
                        + " and (cast(:wc as text) is null or e.worker_category_code = :wc)"
                        + " and (cast(:ec as text) is null or e.employee_category_code = :ec)"
                        + " and case when cast(:st as text) is not null then e.status = :st"
                        + "      else e.status <> 'CANCELLED' and (e.employment_period @> cast(:asOf as date)"
                        + "           or (e.status = 'PRE_HIRE' and e.hire_date > cast(:asOf as date))) end"
                        + " order by p.full_name collate \"vi-x-icu\", e.employee_no")
                .param("t", TenantContext.current().tenantId()).param("asOf", asOf).param("q", search)
                .param("le", q.param("legalEntityId")).param("ou", q.param("orgUnitId"))
                .param("wc", q.param("workerCategoryCode")).param("ec", q.param("employeeCategoryCode"))
                .param("st", q.param("status")).params(scope.params())
                .query(rs -> {
                    sink.row(rs.getString(1), rs.getString(2), rs.getObject(3, LocalDate.class), rs.getString(4),
                            rs.getString(5), rs.getString(6), rs.getObject(7, LocalDate.class),
                            rs.getObject(8, LocalDate.class), rs.getString(9), rs.getString(10),
                            str(rs.getObject(11, UUID.class)), str(rs.getObject(12, UUID.class)));
                });
    }

    private static String str(UUID id) {
        return id == null ? null : id.toString();
    }
}
