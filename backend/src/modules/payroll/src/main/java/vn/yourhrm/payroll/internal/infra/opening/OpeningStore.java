package vn.yourhrm.payroll.internal.infra.opening;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the payroll opening balances (ADR-0037, US-PAY-103/106/107): the {@code OPENING} rows of
 * {@code pay.ytd_balance}, the opening rows of the SI history and the loans for the reconciliation report, the
 * customer's sign-off {@code pay.opening_balance_signoff}, and the lock (the first approved REGULAR run of a legal
 * entity). Runs inside the caller's Payroll transaction.
 */
@Component
public class OpeningStore {

    /** Run statuses after which the opening balances of a legal entity are locked (US-PAY-107). */
    public static final List<String> APPROVED = List.of("APPROVED", "PAID", "CLOSED");

    /** One opening YTD amount. */
    public record Ytd(UUID employmentId, UUID legalEntityId, LocalDate month, String code, BigDecimal amount,
            UUID importJobId) {
    }

    /** One opening amount by employee for the report: {@code source} YTD, SI or LOAN. */
    public record EmployeeAmount(UUID employmentId, String employeeNo, String fullName, LocalDate hireDate,
            LocalDate month, String source, String code, BigDecimal amount) {
    }

    public record Signoff(UUID id, UUID legalEntityId, int taxYear, LocalDate goLiveMonth, String totalsJson,
            String totalsSha256, int issueCount, String note, String status, UUID signedBy, Instant signedAt) {
    }

    private final PayDb db;

    public OpeningStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ==================================================================================================== lock

    /** The period of the first REGULAR run of the legal entity that was approved (APPROVED, PAID or CLOSED). */
    public Optional<LocalDate> firstApprovedRegular(UUID legalEntityId) {
        return db.jdbc().sql("""
                        select period_month from pay.payroll_run
                         where tenant_id = :t and legal_entity_id = :le and run_type = 'REGULAR' and status in (:st)
                         order by period_month limit 1""")
                .param("t", tenant()).param("le", legalEntityId).param("st", APPROVED)
                .query(LocalDate.class).optional();
    }

    // ===================================================================================================== YTD

    public void insertYtd(Ytd y) {
        db.jdbc().sql("""
                        insert into pay.ytd_balance (tenant_id, id, employment_id, legal_entity_id, tax_year,
                               balance_month, balance_code, amount, source, import_job_id, created_by)
                        values (:t, :id, :emp, :le, :y, :m, :code, :amount, 'OPENING', :job, :by)""")
                .param("t", tenant()).param("id", Ids.newId()).param("emp", y.employmentId())
                .param("le", y.legalEntityId()).param("y", (short) y.month().getYear()).param("m", y.month())
                .param("code", y.code()).param("amount", y.amount()).param("job", y.importJobId())
                .param("by", actor()).update();
    }

    /** The OPENING amounts of an employment's month, by code. */
    public java.util.Map<String, BigDecimal> ytdOfMonth(UUID employmentId, LocalDate month) {
        java.util.Map<String, BigDecimal> out = new java.util.TreeMap<>();
        db.jdbc().sql("""
                        select balance_code, amount from pay.ytd_balance
                         where tenant_id = :t and employment_id = :emp and balance_month = :m and source = 'OPENING'""")
                .param("t", tenant()).param("emp", employmentId).param("m", month)
                .query((rs, n) -> out.put(rs.getString("balance_code"), rs.getBigDecimal("amount"))).list();
        return out;
    }

    /** Σ by month and code of what an import job loaded. */
    public List<Ytd> ytdOfJob(UUID jobId) {
        return db.jdbc().sql("""
                        select null::uuid as employment_id, null::uuid as legal_entity_id, balance_month, balance_code,
                               sum(amount) as amount
                          from pay.ytd_balance where tenant_id = :t and import_job_id = :j and source = 'OPENING'
                         group by balance_month, balance_code order by balance_month, balance_code""")
                .param("t", tenant()).param("j", jobId)
                .query((rs, n) -> new Ytd(null, null, rs.getObject("balance_month", LocalDate.class),
                        rs.getString("balance_code"), rs.getBigDecimal("amount"), jobId)).list();
    }

    public int deleteYtdOfJob(UUID jobId) {
        return db.jdbc().sql("delete from pay.ytd_balance where tenant_id = :t and import_job_id = :j and source = 'OPENING'")
                .param("t", tenant()).param("j", jobId).update();
    }

    /** The SI-history employee amount (OPENING, current) of a month and insurance type, if loaded. */
    public Optional<BigDecimal> siOpeningEe(UUID employmentId, LocalDate month, String type) {
        return db.jdbc().sql("""
                        select ee_amount from pay.si_contribution
                         where tenant_id = :t and employment_id = :emp and contribution_month = :m
                           and insurance_type = :type and source = 'OPENING' and superseded_at is null""")
                .param("t", tenant()).param("emp", employmentId).param("m", month).param("type", type)
                .query(BigDecimal.class).optional();
    }

    // ================================================================================================== report

    /**
     * Every opening amount of the legal entity's tax year before the go-live month: YTD by code, SI history employee
     * and employer amounts by type ({@code SI:<type>_EE/_ER}), outstanding loans ({@code LOAN:OUTSTANDING}, month =
     * next instalment).
     */
    public List<EmployeeAmount> amounts(UUID legalEntityId, int taxYear, LocalDate goLiveMonth) {
        return db.jdbc().sql("""
                        select p.employment_id, p.employee_no, p.full_name, p.hire_date, x.month, x.source, x.code,
                               x.amount
                          from (select b.employment_id, b.balance_month as month, 'YTD' as source, b.balance_code as code,
                                       sum(b.amount) as amount
                                  from pay.ytd_balance b
                                 where b.tenant_id = :t and b.legal_entity_id = :le and b.tax_year = :y
                                   and b.source = 'OPENING' and b.balance_month < :g
                                 group by b.employment_id, b.balance_month, b.balance_code
                                union all
                                select c.employment_id, c.contribution_month, 'SI', c.insurance_type || '_EE', c.ee_amount
                                  from pay.si_contribution c
                                 where c.tenant_id = :t and c.legal_entity_id = :le and c.source = 'OPENING'
                                   and c.superseded_at is null and c.contribution_month >= :y0 and c.contribution_month < :g
                                union all
                                select c.employment_id, c.contribution_month, 'SI', c.insurance_type || '_ER', c.er_amount
                                  from pay.si_contribution c
                                 where c.tenant_id = :t and c.legal_entity_id = :le and c.source = 'OPENING'
                                   and c.superseded_at is null and c.contribution_month >= :y0 and c.contribution_month < :g
                                union all
                                select l.employment_id, l.start_month, 'LOAN', 'OUTSTANDING', l.outstanding_amount
                                  from pay.loan l
                                 where l.tenant_id = :t and l.legal_entity_id = :le and l.source = 'OPENING'
                                   and l.status in ('ACTIVE', 'PAUSED', 'SETTLED')) x
                          join pay.employee_pay_profile p on p.tenant_id = :t and p.employment_id = x.employment_id
                         order by p.employee_no, x.month, x.source, x.code""")
                .param("t", tenant()).param("le", legalEntityId).param("y", (short) taxYear)
                .param("y0", LocalDate.of(taxYear, 1, 1)).param("g", goLiveMonth)
                .query((rs, n) -> new EmployeeAmount(rs.getObject("employment_id", UUID.class),
                        rs.getString("employee_no"), rs.getString("full_name"),
                        rs.getObject("hire_date", LocalDate.class), rs.getObject("month", LocalDate.class),
                        rs.getString("source"), rs.getString("code"), rs.getBigDecimal("amount")))
                .list();
    }

    /** Employments of the legal entity employed before the go-live month (expected to have opening months). */
    public List<Object[]> employedBefore(UUID legalEntityId, LocalDate yearStart, LocalDate goLiveMonth) {
        return db.jdbc().sql("""
                        select employment_id, employee_no, full_name, hire_date, end_date from pay.employee_pay_profile
                         where tenant_id = :t and legal_entity_id = :le and hire_date < :g
                           and (end_date is null or end_date >= :y0)
                           and employment_status not in ('CANCELLED', 'PRE_HIRE')
                         order by employee_no""")
                .param("t", tenant()).param("le", legalEntityId).param("g", goLiveMonth).param("y0", yearStart)
                .query((rs, n) -> new Object[] {rs.getObject("employment_id", UUID.class),
                        rs.getString("employee_no"), rs.getString("full_name"),
                        rs.getObject("hire_date", LocalDate.class), rs.getObject("end_date", LocalDate.class)})
                .list();
    }

    // ================================================================================================= sign-off

    public Optional<Signoff> currentSignoff(UUID legalEntityId, int taxYear) {
        return db.jdbc().sql("""
                        select id, legal_entity_id, tax_year, go_live_month, totals::text as totals, totals_sha256,
                               issue_count, note, status, signed_by, signed_at
                          from pay.opening_balance_signoff
                         where tenant_id = :t and legal_entity_id = :le and tax_year = :y and status = 'SIGNED'""")
                .param("t", tenant()).param("le", legalEntityId).param("y", (short) taxYear)
                .query((rs, n) -> new Signoff(rs.getObject("id", UUID.class),
                        rs.getObject("legal_entity_id", UUID.class), rs.getInt("tax_year"),
                        rs.getObject("go_live_month", LocalDate.class), rs.getString("totals"),
                        rs.getString("totals_sha256"), rs.getInt("issue_count"), rs.getString("note"),
                        rs.getString("status"), rs.getObject("signed_by", UUID.class),
                        rs.getObject("signed_at", OffsetDateTime.class).toInstant()))
                .optional();
    }

    public UUID insertSignoff(UUID legalEntityId, int taxYear, LocalDate goLiveMonth, String totalsJson,
            String sha256, int issues, String note) {
        db.jdbc().sql("""
                        update pay.opening_balance_signoff set status = 'SUPERSEDED', updated_by = :by,
                               version = version + 1
                         where tenant_id = :t and legal_entity_id = :le and tax_year = :y and status = 'SIGNED'""")
                .param("by", actor()).param("t", tenant()).param("le", legalEntityId).param("y", (short) taxYear)
                .update();
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.opening_balance_signoff (tenant_id, id, legal_entity_id, tax_year,
                               go_live_month, totals, totals_sha256, issue_count, note, signed_by, created_by,
                               updated_by)
                        values (:t, :id, :le, :y, :g, cast(:totals as jsonb), :sha, :issues, :note, :by, :by, :by)""")
                .param("t", tenant()).param("id", id).param("le", legalEntityId).param("y", (short) taxYear)
                .param("g", goLiveMonth).param("totals", totalsJson).param("sha", sha256).param("issues", issues)
                .param("note", note).param("by", actor()).update();
        return id;
    }
}
