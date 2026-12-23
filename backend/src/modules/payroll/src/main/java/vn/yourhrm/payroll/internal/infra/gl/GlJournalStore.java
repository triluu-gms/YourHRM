package vn.yourhrm.payroll.internal.infra.gl;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.JournalLine;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.ResultLine;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of {@code pay.gl_journal} / {@code pay.gl_journal_line} (US-PAY-102) and the result lines a journal posts. */
@Component
public class GlJournalStore {

    public record JournalRow(UUID id, UUID runId, UUID legalEntityId, String journalNo, LocalDate postingDate,
            LocalDate periodMonth, String exportFormat, String status, BigDecimal totalDebit, BigDecimal totalCredit,
            String fileSha256, Instant exportedAt, UUID exportedBy, Instant createdAt, UUID createdBy, int version) {
    }

    private final PayDb db;

    public GlJournalStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    /**
     * The result lines of the run with the employee's default cost centre and org unit; the kind is the one the
     * kernel wrote ({@code source_ref.kind}), else the component type.
     */
    public List<ResultLine> resultLines(UUID runId, LocalDate periodMonth) {
        return db.jdbc().sql("""
                        select l.employment_id, l.component_code,
                               coalesce(l.source_ref ->> 'kind', c.component_type) as kind, l.amount,
                               e.cost_centre_id, e.org_unit_id
                          from pay.result_line l
                          join pay.run_employee e on e.tenant_id = l.tenant_id and e.id = l.run_employee_id
                          join pay.salary_component c on c.tenant_id = l.tenant_id and c.id = l.component_id
                         where l.tenant_id = :t and l.period_month = :pm and l.run_id = :r
                           and e.status <> 'EXCLUDED'
                         order by e.employment_id, l.line_seq""")
                .param("t", tenant()).param("pm", periodMonth).param("r", runId)
                .query((rs, n) -> new ResultLine(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getBigDecimal(4), null, rs.getObject(5, UUID.class), rs.getObject(6, UUID.class)))
                .list();
    }

    public List<JournalRow> journals(UUID runId) {
        return db.jdbc().sql(SELECT + " where tenant_id = :t and run_id = :r order by created_at, id")
                .param("t", tenant()).param("r", runId).query(GlJournalStore::row).list();
    }

    public Optional<JournalRow> journal(UUID id, boolean lock) {
        return db.jdbc().sql(SELECT + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(GlJournalStore::row).optional();
    }

    public UUID insert(UUID runId, UUID legalEntityId, String journalNo, LocalDate postingDate, LocalDate periodMonth,
            BigDecimal debit, BigDecimal credit, List<JournalLine> lines) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.gl_journal (tenant_id, id, run_id, legal_entity_id, journal_no, posting_date,
                               period_month, total_debit, total_credit, created_by, updated_by)
                        values (:t, :id, :r, :le, :no, :d, :pm, :dr, :cr, :by, :by)""")
                .param("t", tenant()).param("id", id).param("r", runId).param("le", legalEntityId)
                .param("no", journalNo).param("d", postingDate).param("pm", periodMonth).param("dr", debit)
                .param("cr", credit).param("by", actor()).update();
        for (JournalLine l : lines) {
            db.jdbc().sql("""
                            insert into pay.gl_journal_line (tenant_id, id, journal_id, line_no, account_code,
                                   debit_amount, credit_amount, cost_centre_id, org_unit_id, component_code,
                                   description, project_id)
                            values (:t, :id, :j, :no, :acc, :dr, :cr, :cc, :ou, :comp, :descr, :proj)""")
                    .param("t", tenant()).param("id", Ids.newId()).param("j", id).param("no", l.lineNo())
                    .param("acc", l.accountCode()).param("dr", l.debit()).param("cr", l.credit())
                    .param("cc", l.costCentreId()).param("ou", l.orgUnitId()).param("comp", l.componentCode())
                    .param("descr", l.description()).param("proj", l.projectId()).update();
        }
        return id;
    }

    public List<JournalLine> lines(UUID journalId) {
        return db.jdbc().sql("""
                        select line_no, account_code, debit_amount, credit_amount, cost_centre_id, org_unit_id,
                               component_code, description, project_id
                          from pay.gl_journal_line where tenant_id = :t and journal_id = :j order by line_no""")
                .param("t", tenant()).param("j", journalId)
                .query((rs, n) -> new JournalLine(rs.getInt(1), rs.getString(2), rs.getBigDecimal(3),
                        rs.getBigDecimal(4), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class),
                        rs.getString(7), rs.getString(8), rs.getObject(9, UUID.class))).list();
    }

    /** Cancels the run's GENERATED journals (replaced by a new one). */
    public int cancelGenerated(UUID runId) {
        return db.jdbc().sql("""
                        update pay.gl_journal set status = 'CANCELLED', updated_by = :by, version = version + 1
                         where tenant_id = :t and run_id = :r and status = 'GENERATED'""")
                .param("t", tenant()).param("r", runId).param("by", actor()).update();
    }

    public int count(UUID runId) {
        return db.jdbc().sql("select count(*) from pay.gl_journal where tenant_id = :t and run_id = :r")
                .param("t", tenant()).param("r", runId).query(Integer.class).single();
    }

    public void exported(UUID id, String format, String sha256) {
        db.jdbc().sql("""
                        update pay.gl_journal
                           set status = 'EXPORTED', export_format = :f, file_sha256 = :sha,
                               exported_at = coalesce(exported_at, now()), exported_by = coalesce(exported_by, :by),
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id).param("f", format).param("sha", sha256).param("by", actor())
                .update();
    }

    private static final String SELECT = """
            select id, run_id, legal_entity_id, journal_no, posting_date, period_month, export_format, status,
                   total_debit, total_credit, file_sha256, exported_at, exported_by, created_at, created_by, version
              from pay.gl_journal""";

    private static JournalRow row(ResultSet rs, int n) throws SQLException {
        return new JournalRow(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getString("journal_no"),
                rs.getObject("posting_date", LocalDate.class), rs.getObject("period_month", LocalDate.class),
                rs.getString("export_format"), rs.getString("status"), rs.getBigDecimal("total_debit"),
                rs.getBigDecimal("total_credit"), rs.getString("file_sha256"), instant(rs, "exported_at"),
                rs.getObject("exported_by", UUID.class), instant(rs, "created_at"),
                rs.getObject("created_by", UUID.class), rs.getInt("version"));
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
