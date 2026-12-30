package vn.yourhrm.payroll.internal.infra.payslip;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipComposer.SourceLine;
import vn.yourhrm.payroll.internal.domain.payslip.PayslipContent;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of payslips (US-PAY-093..097): {@code pay.payslip} (content write-once, column-level UPDATE grant) and the reads
 * that build a payslip from the frozen run (result lines with their components' payslip settings, year-to-date
 * balances, the loan ledger as of the approval). Runs inside the caller's Payroll transaction.
 */
@Component
public class PayslipStore {

    /** A payslip with its employee and run number (for lists). */
    public record Payslip(UUID id, UUID runId, String runNo, UUID runEmployeeId, UUID employmentId, UUID personId,
            LocalDate periodMonth, UUID legalEntityId, UUID payGroupId, String runType, LocalDate payDate,
            String templateCode, String contentJson, String contentSha256, UUID documentId, String documentSha256,
            Instant publishAt, Instant publishedAt, String status, Instant firstViewedAt, boolean needsPrint,
            Instant printedAt, UUID supersedesId, Instant withdrawnAt, String employeeNo, String fullName,
            UUID orgUnitId, int version, String runStatus) {

        /** PAY-P2-12 (Dev2 pay-p2): the payslip's run was reversed; the payslip stays, labelled. */
        public boolean runReversed() {
            return "REVERSED".equals(runStatus);
        }
    }

    public record NewPayslip(UUID id, UUID runId, UUID runEmployeeId, UUID employmentId, UUID personId,
            LocalDate periodMonth, UUID legalEntityId, UUID payGroupId, String runType, LocalDate payDate,
            String templateCode, String contentJson, String contentSha256, Instant publishAt, UUID supersedesId) {
    }

    private final PayDb db;

    public PayslipStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    static OffsetDateTime ts(Instant i) {
        return i == null ? null : OffsetDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    // ============================================================================================== payslips

    private static final String SELECT = """
            select s.*, r.run_no, r.status as run_status, p.employee_no, p.full_name, p.org_unit_id
              from pay.payslip s
              join pay.payroll_run r on r.tenant_id = s.tenant_id and r.id = s.run_id
              left join pay.employee_pay_profile p on p.tenant_id = s.tenant_id and p.employment_id = s.employment_id
            """;

    public void insert(NewPayslip p) {
        db.jdbc().sql("""
                        insert into pay.payslip (tenant_id, id, run_id, run_employee_id, employment_id, person_id,
                               period_month, legal_entity_id, pay_group_id, run_type, pay_date, template_code, content,
                               content_sha256, publish_at, status, supersedes_payslip_id, created_by)
                        values (:t, :id, :run, :re, :e, :p, :pm, :le, :g, :type, :pd, :tpl, cast(:c as jsonb), :sha,
                                :at, 'PENDING', :sup, :by)""")
                .param("t", tenant()).param("id", p.id()).param("run", p.runId()).param("re", p.runEmployeeId())
                .param("e", p.employmentId()).param("p", p.personId()).param("pm", p.periodMonth())
                .param("le", p.legalEntityId()).param("g", p.payGroupId()).param("type", p.runType())
                .param("pd", p.payDate()).param("tpl", p.templateCode()).param("c", p.contentJson())
                .param("sha", p.contentSha256()).param("at", ts(p.publishAt())).param("sup", p.supersedesId())
                .param("by", actor()).update();
    }

    public Optional<Payslip> find(UUID id, boolean forUpdate) {
        return db.jdbc().sql(SELECT + " where s.tenant_id = :t and s.id = :id" + (forUpdate ? " for update of s" : ""))
                .param("t", tenant()).param("id", id).query(PayslipStore::map).optional();
    }

    /** Every payslip of a run (all statuses), by employee number. */
    public List<Payslip> ofRun(UUID runId) {
        return db.jdbc().sql(SELECT + " where s.tenant_id = :t and s.run_id = :r order by p.employee_no, s.created_at")
                .param("t", tenant()).param("r", runId).query(PayslipStore::map).list();
    }

    /** The current (PENDING / PUBLISHED) payslips of a run. */
    public List<Payslip> currentOfRun(UUID runId) {
        return db.jdbc().sql(SELECT + " where s.tenant_id = :t and s.run_id = :r and s.status in ('PENDING', 'PUBLISHED')"
                        + " order by p.employee_no")
                .param("t", tenant()).param("r", runId).query(PayslipStore::map).list();
    }

    /** The payslips of an employment in the given statuses, newest period first. */
    public List<Payslip> ofEmployment(UUID employmentId, List<String> statuses) {
        return db.jdbc().sql(SELECT + """
                         where s.tenant_id = :t and s.employment_id = :e and s.status in (:st)
                         order by s.period_month desc, s.published_at desc nulls last, s.created_at desc""")
                .param("t", tenant()).param("e", employmentId).param("st", statuses).query(PayslipStore::map).list();
    }

    /** PENDING payslips due by {@code now} of runs still approved (or paid / closed). */
    public List<Payslip> due(Instant now) {
        return db.jdbc().sql(SELECT + """
                         where s.tenant_id = :t and s.status = 'PENDING' and s.publish_at <= :now
                           and r.status in ('APPROVED', 'PAID', 'CLOSED')
                         order by s.publish_at, s.run_id, p.employee_no""")
                .param("t", tenant()).param("now", ts(now)).query(PayslipStore::map).list();
    }

    /** Approved (or later) runs that have no payslip at all (the issue after approval did not happen). */
    public List<UUID> approvedRunsWithoutPayslips() {
        return db.jdbc().sql("""
                        select r.id from pay.payroll_run r
                         where r.tenant_id = :t and r.status in ('APPROVED', 'PAID', 'CLOSED')
                           and r.run_type <> 'COMPARISON'
                           and r.run_subtype_code is distinct from 'REVERSAL'   -- PAY-P2-12: no payslip
                           and not exists (select 1 from pay.payslip s where s.tenant_id = r.tenant_id and s.run_id = r.id)
                         order by r.approved_at""")
                .param("t", tenant()).query(UUID.class).list();
    }

    public void status(UUID id, String status) {
        db.jdbc().sql("""
                        update pay.payslip set status = :s,
                               withdrawn_at = case when :s in ('WITHDRAWN', 'SUPERSEDED') then now() else withdrawn_at end,
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("by", actor()).param("t", tenant()).param("id", id).update();
    }

    /** Marks a PENDING payslip published; 0 when it no longer is (another run of the job got there first). */
    public int published(UUID id, Instant at) {
        return db.jdbc().sql("""
                        update pay.payslip set status = 'PUBLISHED', published_at = :at, updated_by = :by,
                               version = version + 1
                         where tenant_id = :t and id = :id and status = 'PENDING'""")
                .param("at", ts(at)).param("by", actor()).param("t", tenant()).param("id", id).update();
    }

    public void document(UUID id, UUID documentId, String sha256) {
        db.jdbc().sql("""
                        update pay.payslip set document_id = :d, document_sha256 = :sha, updated_by = :by,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("d", documentId).param("sha", sha256).param("by", actor()).param("t", tenant())
                .param("id", id).update();
    }

    public void firstViewed(UUID id) {
        db.jdbc().sql("""
                        update pay.payslip set first_viewed_at = now()
                         where tenant_id = :t and id = :id and first_viewed_at is null""")
                .param("t", tenant()).param("id", id).update();
    }

    public void needsPrint(UUID id, boolean needsPrint) {
        db.jdbc().sql("""
                        update pay.payslip set needs_print = :n, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and needs_print <> :n""")
                .param("n", needsPrint).param("by", actor()).param("t", tenant()).param("id", id).update();
    }

    public void printed(UUID id) {
        db.jdbc().sql("""
                        update pay.payslip set printed_at = now(), updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("by", actor()).param("t", tenant()).param("id", id).update();
    }

    // ============================================================================================ run reads

    /** The result lines of one employee of a run with the component's names and payslip settings. */
    public List<SourceLine> lines(UUID runId, LocalDate periodMonth, UUID runEmployeeId) {
        return db.jdbc().sql("""
                        select l.component_code, c.name, c.name_en, c.component_type, l.source_ref ->> 'detail',
                               l.qty, l.rate, l.amount, l.retro_of_period, coalesce(v.show_on_payslip, true),
                               v.payslip_group, coalesce(v.display_order, 0), l.line_seq
                          from pay.result_line l
                          join pay.salary_component c on c.tenant_id = l.tenant_id and c.id = l.component_id
                          left join lateral (
                                select x.show_on_payslip, x.payslip_group, x.display_order
                                  from pay.component_version x
                                 where x.tenant_id = l.tenant_id and x.component_id = l.component_id
                                   and x.status <> 'DRAFT'
                                   and x.valid_during @> coalesce(l.segment_from, l.period_month)
                                 order by x.valid_from desc limit 1) v on true
                         where l.tenant_id = :t and l.period_month = :pm and l.run_id = :r and l.run_employee_id = :re
                         order by l.line_seq""")
                .param("t", tenant()).param("pm", periodMonth).param("r", runId).param("re", runEmployeeId)
                .query((rs, n) -> new SourceLine(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBigDecimal(8),
                        rs.getObject(9, LocalDate.class), rs.getBoolean(10), rs.getString(11), rs.getInt(12),
                        rs.getInt(13)))
                .list();
    }

    /** Year-to-date balances of the employment by code, months of {@code taxYear} up to {@code month}. */
    public Map<String, BigDecimal> ytd(UUID employmentId, int taxYear, LocalDate month) {
        Map<String, BigDecimal> out = new HashMap<>();
        db.jdbc().sql("""
                        select balance_code, sum(amount) from pay.ytd_balance
                         where tenant_id = :t and employment_id = :e and tax_year = :y and balance_month <= :m
                         group by balance_code""")
                .param("t", tenant()).param("e", employmentId).param("y", taxYear).param("m", month)
                .query((rs, n) -> out.put(rs.getString(1), rs.getBigDecimal(2))).list();
        return out;
    }

    /**
     * The loans and advances of the employment from the ledger as of {@code cut} (the run's approval): the balance after
     * the last movement recorded by then and what the run recovered. Loans without a movement yet are left out.
     */
    public List<PayslipContent.Loan> loans(UUID employmentId, UUID runId, Instant cut) {
        return db.jdbc().sql("""
                        select l.loan_no, l.loan_type,
                               (select coalesce(sum(x.amount), 0) from pay.loan_transaction x
                                 where x.tenant_id = l.tenant_id and x.loan_id = l.id and x.run_id = :r
                                   and x.txn_type = 'PAYROLL') as recovered,
                               (select x.outstanding_after from pay.loan_transaction x
                                 where x.tenant_id = l.tenant_id and x.loan_id = l.id and x.created_at <= :cut
                                 order by x.created_at desc, x.id desc limit 1) as outstanding
                          from pay.loan l
                         where l.tenant_id = :t and l.employment_id = :e
                           and l.status not in ('DRAFT', 'PENDING_APPROVAL', 'CANCELLED')
                         order by l.loan_no""")
                .param("r", runId).param("cut", ts(cut)).param("t", tenant()).param("e", employmentId)
                .query((rs, n) -> new PayslipContent.Loan(rs.getString(1), rs.getString(2), rs.getBigDecimal(3),
                        rs.getBigDecimal(4)))
                .list().stream()
                .filter(l -> l.outstanding() != null
                        && (l.outstanding().signum() != 0 || l.recovered().signum() != 0))
                .toList();
    }

    /** The pay date of a pay period. */
    public Optional<LocalDate> payDate(UUID payPeriodId) {
        return db.jdbc().sql("select pay_date from pay.pay_period where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", payPeriodId).query(LocalDate.class).optional();
    }

    /** The payslip template code configured on the pay group, null when none. */
    public Optional<String> templateCode(UUID payGroupId) {
        return db.jdbc().sql("select payslip_template_code from pay.pay_group where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", payGroupId).query((rs, n) -> rs.getString(1)).optional();
    }

    // ================================================================================================ mapping

    static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static Payslip map(ResultSet rs, int n) throws SQLException {
        return new Payslip(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class), rs.getString("run_no"),
                rs.getObject("run_employee_id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("person_id", UUID.class), rs.getObject("period_month", LocalDate.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("pay_group_id", UUID.class),
                rs.getString("run_type"), rs.getObject("pay_date", LocalDate.class), rs.getString("template_code"),
                rs.getString("content"), rs.getString("content_sha256"), rs.getObject("document_id", UUID.class),
                rs.getString("document_sha256"), instant(rs, "publish_at"), instant(rs, "published_at"),
                rs.getString("status"), instant(rs, "first_viewed_at"), rs.getBoolean("needs_print"),
                instant(rs, "printed_at"), rs.getObject("supersedes_payslip_id", UUID.class),
                instant(rs, "withdrawn_at"), rs.getString("employee_no"), rs.getString("full_name"),
                rs.getObject("org_unit_id", UUID.class), rs.getInt("version"), rs.getString("run_status"));
    }

    /** A fresh payslip id. */
    public static UUID newId() {
        return Ids.newId();
    }
}
