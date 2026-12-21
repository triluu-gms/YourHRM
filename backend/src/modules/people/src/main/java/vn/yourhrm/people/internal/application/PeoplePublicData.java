package vn.yourhrm.people.internal.application;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.saas.api.PublicDataProvider;
import vn.yourhrm.saas.api.ReportDefinition.Sensitivity;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * People's resources of the public API (BR-SAAS-055): employees (one item per employment, with the primary assignment
 * in force on {@code asOf}), assignments (current knowledge, every period) and labour contracts. No P3 value is ever
 * read (ID number, tax code, SI number, bank account); date of birth, gender and the work e-mail are PII fields that the
 * framework shows only to clients holding {@code personal_data:read}. Salary is not published here (pay data stays with
 * the payroll results).
 */
@Component
class PeoplePublicData implements PublicDataProvider {

    private static final List<Field> EMPLOYEE = List.of(
            Field.of("id", FieldType.UUID, "Employment id"),
            Field.of("personId", FieldType.UUID, "Person id"),
            Field.of("employeeNo", FieldType.STRING, "Employee number"),
            Field.of("fullName", FieldType.STRING, "Full name"),
            new Field("birthDate", FieldType.DATE, Sensitivity.PII, "Date of birth"),
            new Field("gender", FieldType.STRING, Sensitivity.PII, "Gender code"),
            new Field("workEmail", FieldType.STRING, Sensitivity.PII, "Work e-mail"),
            Field.of("status", FieldType.STRING, "Employment status"),
            Field.of("hireDate", FieldType.DATE, "Hire date"),
            Field.of("endDate", FieldType.DATE, "End date"),
            Field.of("legalEntityId", FieldType.UUID, "Legal entity"),
            Field.of("orgUnitId", FieldType.UUID, "Org unit of the primary assignment"),
            Field.of("positionId", FieldType.UUID, "Position of the primary assignment"),
            Field.of("jobTitleId", FieldType.UUID, "Job title of the primary assignment"),
            Field.of("locationId", FieldType.UUID, "Location of the primary assignment"),
            Field.of("managerEmploymentId", FieldType.UUID, "Line manager (employment id)"),
            Field.of("workerCategory", FieldType.STRING, "Worker category"),
            Field.of("employeeCategory", FieldType.STRING, "Employee category"),
            Field.of("updatedAt", FieldType.DATETIME, "Last change of the employment record"));

    private static final List<Field> ASSIGNMENT = List.of(
            Field.of("id", FieldType.UUID, "Assignment line id"),
            Field.of("employmentId", FieldType.UUID, "Employment"),
            Field.of("assignmentType", FieldType.STRING, "PRIMARY, CONCURRENT, ..."),
            Field.of("legalEntityId", FieldType.UUID, "Legal entity"),
            Field.of("orgUnitId", FieldType.UUID, "Org unit"),
            Field.of("positionId", FieldType.UUID, "Position"),
            Field.of("jobTitleId", FieldType.UUID, "Job title"),
            Field.of("gradeId", FieldType.UUID, "Grade"),
            Field.of("managerEmploymentId", FieldType.UUID, "Line manager (employment id)"),
            Field.of("locationId", FieldType.UUID, "Location"),
            Field.of("costCentreId", FieldType.UUID, "Cost centre"),
            Field.of("fte", FieldType.DECIMAL, "Full-time equivalent"),
            Field.of("actionCode", FieldType.STRING, "Action"),
            Field.of("reasonCode", FieldType.STRING, "Reason"),
            Field.of("validFrom", FieldType.DATE, "Valid from"),
            Field.of("validTo", FieldType.DATE, "Valid to (exclusive)"));

    private static final List<Field> CONTRACT = List.of(
            Field.of("id", FieldType.UUID, "Contract id"),
            Field.of("employmentId", FieldType.UUID, "Employment"),
            Field.of("legalEntityId", FieldType.UUID, "Legal entity"),
            Field.of("contractNo", FieldType.STRING, "Contract number"),
            Field.of("contractType", FieldType.STRING, "Contract type code"),
            Field.of("signDate", FieldType.DATE, "Signed on"),
            Field.of("startDate", FieldType.DATE, "Start date"),
            Field.of("endDate", FieldType.DATE, "End date (definite term)"),
            Field.of("probationDays", FieldType.INTEGER, "Probation days"),
            Field.of("status", FieldType.STRING, "Contract status"),
            Field.of("esignStatus", FieldType.STRING, "E-signature status"),
            Field.of("previousContractId", FieldType.UUID, "Previous contract"));

    private static final ScopePredicate.Columns ASSIGNMENT_COLUMNS =
            new ScopePredicate.Columns("a.legal_entity_id", "a.org_unit_id", "a.location_id", "a.employment_id");
    private static final ScopePredicate.Columns CONTRACT_COLUMNS =
            new ScopePredicate.Columns("e.legal_entity_id", null, null, "c.employment_id");

    private final HrDb db;

    PeoplePublicData(HrDb db) {
        this.db = db;
    }

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public List<Resource> resources() {
        Filter employment = new Filter("employmentId", FieldType.UUID, "Only this employment");
        return List.of(
                new Resource("employees", "hr", "employees:read", null, "Employees (one item per employment)",
                        "Nhân viên (mỗi hợp đồng lao động/quan hệ việc làm một dòng)", EMPLOYEE, List.of(
                                new Filter("asOf", FieldType.DATE, "Primary assignment in force on this date"),
                                new Filter("status", FieldType.STRING, "Employment status"),
                                new Filter("orgUnitId", FieldType.UUID, "Org unit of the primary assignment"),
                                new Filter("updatedSince", FieldType.DATETIME, "Changed at or after this instant"))),
                new Resource("assignments", "hr", "assignments:read", null, "Assignments (current knowledge)",
                        "Phân công công việc", ASSIGNMENT, List.of(employment,
                                new Filter("asOf", FieldType.DATE, "Only lines valid on this date"))),
                new Resource("contracts", "hr", "contracts:read", "module.hr", "Labour contracts",
                        "Hợp đồng lao động", CONTRACT, List.of(employment,
                                new Filter("status", FieldType.STRING, "Contract status"))));
    }

    @Override
    @HrTransactional(readOnly = true)
    public List<Map<String, Object>> list(Query q) {
        return switch (q.resource()) {
            case "employees" -> employees(q);
            case "assignments" -> assignments(q);
            case "contracts" -> contracts(q);
            default -> List.of();
        };
    }

    private List<Map<String, Object>> employees(Query q) {
        SqlFragment scope = q.scope().toSql(EmployeeAccess.COLUMNS, "s");
        return db.jdbc().sql("select e.id, e.person_id as \"personId\", e.employee_no as \"employeeNo\","
                        + " p.full_name as \"fullName\", p.birth_date as \"birthDate\", p.gender_code as gender,"
                        + " (select c.contact_value from hr.person_contact c where c.tenant_id = e.tenant_id"
                        + "    and c.person_id = e.person_id and c.contact_type = 'WORK_EMAIL'"
                        + "  order by c.is_primary desc, c.id limit 1) as \"workEmail\","
                        + " e.status, e.hire_date as \"hireDate\", e.end_date as \"endDate\","
                        + " e.legal_entity_id as \"legalEntityId\", pa.org_unit_id as \"orgUnitId\","
                        + " pa.position_id as \"positionId\", pa.job_title_id as \"jobTitleId\","
                        + " pa.location_id as \"locationId\", pa.manager_employment_id as \"managerEmploymentId\","
                        + " e.worker_category_code as \"workerCategory\", e.employee_category_code as \"employeeCategory\","
                        + " e.updated_at as \"updatedAt\""
                        + " from " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN
                        + " join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id"
                        + " where e.tenant_id = :t and " + scope.sql()
                        + " and e.status <> 'CANCELLED'"
                        + " and (cast(:after as uuid) is null or e.id > :after)"
                        + " and (cast(:id as uuid) is null or e.id = :id)"
                        + " and (cast(:le as uuid) is null or e.legal_entity_id = :le)"
                        + " and (cast(:st as text) is null or e.status = :st)"
                        + " and (cast(:ou as uuid) is null or pa.org_unit_id = :ou)"
                        + " and (cast(:since as timestamptz) is null or e.updated_at >= :since)"
                        + " order by e.id limit :n")
                .param("t", TenantContext.current().tenantId()).param("asOf", q.asOf()).param("after", q.after())
                .param("id", q.filter("id")).param("le", q.filter("legalEntityId")).param("st", q.filter("status"))
                .param("ou", q.filter("orgUnitId")).param("since", ts(q.filter("updatedSince")))
                .param("n", q.limit() + 1).params(scope.params())
                .query((rs, n) -> PublicDataProvider.row(rs, EMPLOYEE)).list();
    }

    private List<Map<String, Object>> assignments(Query q) {
        SqlFragment scope = q.scope().toSql(ASSIGNMENT_COLUMNS, "s");
        return db.jdbc().sql("select a.id, a.employment_id as \"employmentId\", a.assignment_type as \"assignmentType\","
                        + " a.legal_entity_id as \"legalEntityId\", a.org_unit_id as \"orgUnitId\","
                        + " a.position_id as \"positionId\", a.job_title_id as \"jobTitleId\", a.grade_id as \"gradeId\","
                        + " a.manager_employment_id as \"managerEmploymentId\", a.location_id as \"locationId\","
                        + " a.cost_centre_id as \"costCentreId\", a.fte, a.action_code as \"actionCode\","
                        + " a.reason_code as \"reasonCode\", a.valid_from as \"validFrom\", a.valid_to as \"validTo\""
                        + " from hr.assignment a"
                        + " where a.tenant_id = :t and a.superseded_at is null and " + scope.sql()
                        + " and (cast(:after as uuid) is null or a.id > :after)"
                        + " and (cast(:id as uuid) is null or a.id = :id)"
                        + " and (cast(:le as uuid) is null or a.legal_entity_id = :le)"
                        + " and (cast(:emp as uuid) is null or a.employment_id = :emp)"
                        + " and (cast(:on as date) is null or a.valid_during @> cast(:on as date))"
                        + " order by a.id limit :n")
                .param("t", TenantContext.current().tenantId()).param("after", q.after())
                .param("id", q.filter("id")).param("le", q.filter("legalEntityId"))
                .param("emp", q.filter("employmentId")).param("on", q.filter("asOf"))
                .param("n", q.limit() + 1).params(scope.params())
                .query((rs, n) -> PublicDataProvider.row(rs, ASSIGNMENT)).list();
    }

    private List<Map<String, Object>> contracts(Query q) {
        SqlFragment scope = q.scope().toSql(CONTRACT_COLUMNS, "s");
        return db.jdbc().sql("select c.id, c.employment_id as \"employmentId\", e.legal_entity_id as \"legalEntityId\","
                        + " c.contract_no as \"contractNo\", c.contract_type_code as \"contractType\","
                        + " c.sign_date as \"signDate\", c.start_date as \"startDate\", c.end_date as \"endDate\","
                        + " c.probation_days as \"probationDays\", c.status, c.esign_status as \"esignStatus\","
                        + " c.previous_contract_id as \"previousContractId\""
                        + " from hr.contract c join hr.employment e on e.tenant_id = c.tenant_id and e.id = c.employment_id"
                        + " where c.tenant_id = :t and " + scope.sql()
                        + " and (cast(:after as uuid) is null or c.id > :after)"
                        + " and (cast(:id as uuid) is null or c.id = :id)"
                        + " and (cast(:le as uuid) is null or e.legal_entity_id = :le)"
                        + " and (cast(:emp as uuid) is null or c.employment_id = :emp)"
                        + " and (cast(:st as text) is null or c.status = :st)"
                        + " order by c.id limit :n")
                .param("t", TenantContext.current().tenantId()).param("after", q.after())
                .param("id", q.filter("id")).param("le", q.filter("legalEntityId"))
                .param("emp", q.filter("employmentId")).param("st", q.filter("status"))
                .param("n", q.limit() + 1).params(scope.params())
                .query((rs, n) -> PublicDataProvider.row(rs, CONTRACT)).list();
    }

    private static java.sql.Timestamp ts(Object instant) {
        return instant instanceof java.time.Instant i ? java.sql.Timestamp.from(i) : null;
    }
}
