package vn.yourhrm.payroll.internal.application;

import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.saas.api.PublicDataProvider;
import vn.yourhrm.saas.api.ReportDefinition.Sensitivity;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Payroll's resource of the public API (BR-SAAS-055, read only), entitlement {@code module.pay}: the per-employee
 * results of APPROVED, PAID and CLOSED runs (never a draft, calculated or submitted run). Every amount is a PAY field:
 * the framework blanks it unless the client holds {@code pay_data:read}.
 */
@Component
class PayrollPublicData implements PublicDataProvider {

    private static final List<Field> RESULT = List.of(
            Field.of("id", FieldType.UUID, "Result id (run employee)"),
            Field.of("runId", FieldType.UUID, "Payroll run"),
            Field.of("runNo", FieldType.STRING, "Run number"),
            Field.of("runType", FieldType.STRING, "Run type"),
            Field.of("runStatus", FieldType.STRING, "APPROVED, PAID or CLOSED"),
            Field.of("employmentId", FieldType.UUID, "Employment"),
            Field.of("legalEntityId", FieldType.UUID, "Legal entity"),
            Field.of("orgUnitId", FieldType.UUID, "Org unit"),
            Field.of("costCentreId", FieldType.UUID, "Cost centre"),
            Field.of("periodMonth", FieldType.DATE, "Pay period (first day of the month)"),
            Field.of("paymentDate", FieldType.DATE, "Payment date"),
            Field.of("currency", FieldType.STRING, "Currency"),
            new Field("gross", FieldType.DECIMAL, Sensitivity.PAY, "Gross pay"),
            new Field("taxableIncome", FieldType.DECIMAL, Sensitivity.PAY, "Taxable income"),
            new Field("siEmployee", FieldType.DECIMAL, Sensitivity.PAY, "Employee insurance contributions"),
            new Field("siEmployer", FieldType.DECIMAL, Sensitivity.PAY, "Employer insurance contributions"),
            new Field("pit", FieldType.DECIMAL, Sensitivity.PAY, "Personal income tax withheld"),
            new Field("deductions", FieldType.DECIMAL, Sensitivity.PAY, "Other deductions"),
            new Field("net", FieldType.DECIMAL, Sensitivity.PAY, "Net pay"),
            new Field("employerCost", FieldType.DECIMAL, Sensitivity.PAY, "Total employer cost"));

    private static final ScopePredicate.Columns COLUMNS =
            new ScopePredicate.Columns("x.legal_entity_id", "x.org_unit_id", null, "x.employment_id");

    private final PayDb db;

    PayrollPublicData(PayDb db) {
        this.db = db;
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<Resource> resources() {
        return List.of(new Resource("payroll-results", "pay", "payroll:read", "module.pay",
                "Payroll results of approved runs", "Kết quả lương của kỳ đã duyệt", RESULT, List.of(
                        new Filter("employmentId", FieldType.UUID, "Only this employment"),
                        new Filter("runId", FieldType.UUID, "Only this run"),
                        new Filter("periodMonth", FieldType.DATE, "Pay period (first day of the month)"))));
    }

    @Override
    @PayTransactional(readOnly = true)
    public List<Map<String, Object>> list(Query q) {
        if (!"payroll-results".equals(q.resource())) {
            return List.of();
        }
        SqlFragment scope = q.scope().toSql(COLUMNS, "s");
        return db.jdbc().sql("select x.id, x.run_id as \"runId\", r.run_no as \"runNo\", r.run_type as \"runType\","
                        + " r.status as \"runStatus\", x.employment_id as \"employmentId\","
                        + " x.legal_entity_id as \"legalEntityId\", x.org_unit_id as \"orgUnitId\","
                        + " x.cost_centre_id as \"costCentreId\", x.period_month as \"periodMonth\","
                        + " r.payment_date as \"paymentDate\", x.currency_code as currency, x.gross_amount as gross,"
                        + " x.taxable_income_amount as \"taxableIncome\", x.si_ee_amount as \"siEmployee\","
                        + " x.si_er_amount as \"siEmployer\", x.pit_amount as pit, x.deduction_amount as deductions,"
                        + " x.net_amount as net, x.employer_cost_amount as \"employerCost\""
                        + " from pay.run_employee x"
                        + " join pay.payroll_run r on r.tenant_id = x.tenant_id and r.id = x.run_id"
                        + "  and r.status in ('APPROVED', 'PAID', 'CLOSED') and r.calc_seq = x.calc_seq"
                        + " where x.tenant_id = :t and x.status <> 'EXCLUDED' and " + scope.sql()
                        + " and (cast(:after as uuid) is null or x.id > :after)"
                        + " and (cast(:id as uuid) is null or x.id = :id)"
                        + " and (cast(:le as uuid) is null or x.legal_entity_id = :le)"
                        + " and (cast(:emp as uuid) is null or x.employment_id = :emp)"
                        + " and (cast(:run as uuid) is null or x.run_id = :run)"
                        + " and (cast(:month as date) is null or x.period_month = :month)"
                        + " order by x.id limit :n")
                .param("t", TenantContext.current().tenantId()).param("after", q.after())
                .param("id", q.filter("id")).param("le", q.filter("legalEntityId"))
                .param("emp", q.filter("employmentId")).param("run", q.filter("runId"))
                .param("month", q.filter("periodMonth")).param("n", q.limit() + 1).params(scope.params())
                .query((rs, n) -> PublicDataProvider.row(rs, RESULT)).list();
    }
}
