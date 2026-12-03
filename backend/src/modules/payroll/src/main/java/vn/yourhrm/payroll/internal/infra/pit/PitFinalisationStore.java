package vn.yourhrm.payroll.internal.infra.pit;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the year-end PIT finalisation (BR-PAY-057, US-PAY-080): {@code pay.pit_finalisation} and its annex lines
 * {@code pay.pit_finalisation_line}. Runs inside the caller's Payroll transaction.
 */
@Component
public class PitFinalisationStore {

    public record Finalisation(UUID id, UUID legalEntityId, String leTaxCode, String taxAuthorityCode, int taxYear,
            String formVersion, String status, Instant calculatedAt, Instant approvedAt, UUID approvedBy,
            boolean supplementary, int supplementSeq, String xmlSha256, Instant exportedAt, String submissionRef,
            int version) {
    }

    public record Line(UUID id, UUID finalisationId, String annexCode, UUID employmentId, UUID personId,
            UUID casualPayeeId, boolean authorised, BigDecimal taxable, BigDecimal assessable, BigDecimal familyDeduction,
            int selfMonths, int dependantMonths, BigDecimal siDeduction, BigDecimal otherDeduction, BigDecimal pitDue,
            BigDecimal pitWithheld, BigDecimal refund, BigDecimal payable, String detailJson, String adjustmentStatus,
            UUID adjustmentRunId, String adjustmentNote, String employeeNo, String fullName) {
    }

    private final PayDb db;

    public PitFinalisationStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    /** The latest (highest supplement) finalisation of the legal entity and year that is not cancelled. */
    public Optional<Finalisation> latest(UUID legalEntityId, int taxYear, boolean lock) {
        return db.jdbc().sql(SELECT + """
                         where tenant_id = :t and legal_entity_id = :le and tax_year = :y and status <> 'CANCELLED'
                         order by supplement_seq desc limit 1""" + (lock ? " for update" : ""))
                .param("t", tenant()).param("le", legalEntityId).param("y", (short) taxYear)
                .query(PitFinalisationStore::header).optional();
    }

    public Optional<Finalisation> find(UUID id, boolean lock) {
        return db.jdbc().sql(SELECT + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(PitFinalisationStore::header).optional();
    }

    /** Next free supplement number of the legal entity and year (0 for the first finalisation). */
    public int nextSupplement(UUID legalEntityId, int taxYear) {
        return db.jdbc().sql("""
                        select coalesce(max(supplement_seq) + 1, 0) from pay.pit_finalisation
                         where tenant_id = :t and legal_entity_id = :le and tax_year = :y""")
                .param("t", tenant()).param("le", legalEntityId).param("y", (short) taxYear)
                .query(Integer.class).single();
    }

    public UUID insert(UUID legalEntityId, String taxCode, String authority, int taxYear, int supplementSeq) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.pit_finalisation (tenant_id, id, legal_entity_id, le_tax_code,
                               tax_authority_code, tax_year, status, calculated_at, is_supplementary, supplement_seq,
                               created_by, updated_by)
                        values (:t, :id, :le, :tc, :ta, :y, 'CALCULATED', clock_timestamp(), :supp, :seq, :a, :a)""")
                .param("t", tenant()).param("id", id).param("le", legalEntityId).param("tc", taxCode)
                .param("ta", authority).param("y", (short) taxYear).param("supp", supplementSeq > 0)
                .param("seq", (short) supplementSeq).param("a", actor())
                .update();
        return id;
    }

    /** A DRAFT / CALCULATED finalisation recalculated: identifiers refreshed, CALCULATED now. */
    public void recalculated(UUID id, String taxCode, String authority) {
        db.jdbc().sql("""
                        update pay.pit_finalisation
                           set le_tax_code = :tc, tax_authority_code = :ta, status = 'CALCULATED',
                               calculated_at = clock_timestamp(), updated_at = now(), updated_by = :a,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("tc", taxCode).param("ta", authority).param("a", actor()).param("t", tenant())
                .param("id", id).update();
    }

    public void setStatus(UUID id, String from, String to) {
        int n = db.jdbc().sql("""
                        update pay.pit_finalisation
                           set status = :to,
                               approved_at = case when :to = 'APPROVED' then clock_timestamp() else approved_at end,
                               approved_by = case when :to = 'APPROVED' then :a else approved_by end,
                               updated_at = now(), updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id and status = :from""")
                .param("to", to).param("from", from).param("a", actor()).param("t", tenant()).param("id", id)
                .update();
        if (n != 1) {
            throw new IllegalStateException("pit_finalisation " + id + " is not " + from);
        }
    }

    /** Removes the lines of one annex of the authorised employees (they are recalculated). */
    public void deleteAuthorisedLines(UUID finalisationId, String annexCode) {
        db.jdbc().sql("""
                        delete from pay.pit_finalisation_line
                         where tenant_id = :t and finalisation_id = :f and annex_code = :ax and is_authorised""")
                .param("t", tenant()).param("f", finalisationId).param("ax", annexCode).update();
    }

    public UUID insertLine(Line l) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.pit_finalisation_line (tenant_id, id, finalisation_id, annex_code,
                               employment_id, person_id, casual_payee_id, is_authorised, taxable_income_amount,
                               assessable_income_amount, family_deduction_amount, self_deduction_months,
                               dependant_months, si_deduction_amount, other_deduction_amount, pit_due_amount,
                               pit_withheld_amount, pit_refund_amount, pit_payable_amount, detail, created_by)
                        values (:t, :id, :f, :ax, :emp, :p, :payee, :auth, :taxable, :assessable, :family, :selfm, :depm,
                                :si, :other, :due, :withheld, :refund, :payable, cast(:detail as jsonb), :a)""")
                .param("t", tenant()).param("id", id).param("f", l.finalisationId()).param("ax", l.annexCode())
                .param("emp", l.employmentId()).param("p", l.personId()).param("payee", l.casualPayeeId())
                .param("auth", l.authorised())
                .param("taxable", l.taxable()).param("assessable", l.assessable())
                .param("family", l.familyDeduction()).param("selfm", (short) l.selfMonths())
                .param("depm", (short) l.dependantMonths()).param("si", l.siDeduction())
                .param("other", l.otherDeduction()).param("due", l.pitDue()).param("withheld", l.pitWithheld())
                .param("refund", l.refund()).param("payable", l.payable()).param("detail", l.detailJson())
                .param("a", actor())
                .update();
        return id;
    }

    public List<Line> lines(UUID finalisationId) {
        return db.jdbc().sql(LINE + """
                         where l.tenant_id = :t and l.finalisation_id = :f
                         order by l.annex_code, p.employee_no, l.id""")
                .param("t", tenant()).param("f", finalisationId).query(PitFinalisationStore::line).list();
    }

    public Optional<Line> line(UUID lineId, boolean lock) {
        return db.jdbc().sql(LINE + " where l.tenant_id = :t and l.id = :id" + (lock ? " for update of l" : ""))
                .param("t", tenant()).param("id", lineId).query(PitFinalisationStore::line).optional();
    }

    /**
     * On approval: authorised lines whose net refund / extra withholding differs from the same employment's line in
     * {@code previousId} (the exported finalisation a supplementary one corrects; none for the original, i.e. zero)
     * become PENDING (paid / withheld in a run, or settled). For a supplementary finalisation the amount to settle is
     * the difference (US-PAY-081).
     */
    public int markAdjustmentsPending(UUID finalisationId, UUID previousId) {
        return db.jdbc().sql("""
                        update pay.pit_finalisation_line l
                           set adjustment_status = 'PENDING'
                         where l.tenant_id = :t and l.finalisation_id = :f and l.is_authorised and l.annex_code = '05_1'
                           and coalesce(l.pit_refund_amount, 0) - coalesce(l.pit_payable_amount, 0) <>
                               coalesce((select coalesce(p.pit_refund_amount, 0) - coalesce(p.pit_payable_amount, 0)
                                           from pay.pit_finalisation_line p
                                          where p.tenant_id = l.tenant_id and p.finalisation_id = cast(:prev as uuid)
                                            and p.annex_code = '05_1' and p.is_authorised
                                            and p.employment_id = l.employment_id
                                          limit 1), 0)""")
                .param("t", tenant()).param("f", finalisationId).param("prev", previousId).update();
    }

    /** The exported (or submitted) finalisation of the legal entity and year a supplement {@code seq} corrects. */
    public Optional<Finalisation> previousExported(UUID legalEntityId, int taxYear, int seq) {
        return db.jdbc().sql(SELECT + """
                         where tenant_id = :t and legal_entity_id = :le and tax_year = :y and supplement_seq < :seq
                           and status in ('EXPORTED', 'SUBMITTED')
                         order by supplement_seq desc limit 1""")
                .param("t", tenant()).param("le", legalEntityId).param("y", (short) taxYear)
                .param("seq", (short) seq).query(PitFinalisationStore::header).optional();
    }

    /** Removes the derived annex lines (05-1 of employees who did not authorise, 05-2, 05-3); rebuilt on calculation. */
    public void deleteDerivedLines(UUID finalisationId) {
        db.jdbc().sql("""
                        delete from pay.pit_finalisation_line
                         where tenant_id = :t and finalisation_id = :f and not (annex_code = '05_1' and is_authorised)""")
                .param("t", tenant()).param("f", finalisationId).update();
    }

    /** APPROVED / EXPORTED → EXPORTED with the form version and the hash of the XML (US-PAY-081). */
    public void markExported(UUID id, String formVersion, String sha256) {
        int n = db.jdbc().sql("""
                        update pay.pit_finalisation
                           set status = 'EXPORTED', form_version = :fv, xml_sha256 = :sha, exported_at = clock_timestamp(),
                               updated_at = now(), updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id and status in ('APPROVED', 'EXPORTED')""")
                .param("fv", formVersion).param("sha", sha256).param("a", actor()).param("t", tenant())
                .param("id", id).update();
        if (n != 1) {
            throw new IllegalStateException("pit_finalisation " + id + " is not APPROVED / EXPORTED");
        }
    }

    /** EXPORTED → SUBMITTED with the eTax reference. */
    public void markSubmitted(UUID id, String submissionRef) {
        int n = db.jdbc().sql("""
                        update pay.pit_finalisation
                           set status = 'SUBMITTED', submission_ref = :ref, updated_at = now(), updated_by = :a,
                               version = version + 1
                         where tenant_id = :t and id = :id and status = 'EXPORTED'""")
                .param("ref", submissionRef).param("a", actor()).param("t", tenant()).param("id", id).update();
        if (n != 1) {
            throw new IllegalStateException("pit_finalisation " + id + " is not EXPORTED");
        }
    }

    /** The authorised 05-1 line of an employment in the latest approved (or later) finalisation of the year. */
    public Optional<Line> settledLine(UUID employmentId, int taxYear) {
        return db.jdbc().sql(LINE + """
                          join pay.pit_finalisation f on f.tenant_id = l.tenant_id and f.id = l.finalisation_id
                         where l.tenant_id = :t and l.employment_id = :emp and l.annex_code = '05_1' and l.is_authorised
                           and f.tax_year = :y and f.status in ('APPROVED', 'EXPORTED', 'SUBMITTED')
                         order by f.supplement_seq desc limit 1""")
                .param("t", tenant()).param("emp", employmentId).param("y", (short) taxYear)
                .query(PitFinalisationStore::line).optional();
    }

    public void setAdjustment(UUID lineId, String status, UUID runId, String note) {
        db.jdbc().sql("""
                        update pay.pit_finalisation_line
                           set adjustment_status = :st, adjustment_run_id = :run, adjustment_note = :note
                         where tenant_id = :t and id = :id""")
                .param("st", status).param("run", runId).param("note", note).param("t", tenant())
                .param("id", lineId).update();
    }

    /** PENDING adjustments of an employment (approved finalisations), for the run that pays or withholds them. */
    public List<Line> pendingAdjustments(UUID employmentId) {
        return db.jdbc().sql(LINE + """
                          join pay.pit_finalisation f on f.tenant_id = l.tenant_id and f.id = l.finalisation_id
                         where l.tenant_id = :t and l.employment_id = :emp and l.adjustment_status = 'PENDING'
                           and f.status in ('APPROVED', 'EXPORTED', 'SUBMITTED')
                         order by f.tax_year, l.id""")
                .param("t", tenant()).param("emp", employmentId).query(PitFinalisationStore::line).list();
    }

    private static final String SELECT = "select * from pay.pit_finalisation\n";

    private static final String LINE = """
            select l.*, p.employee_no, p.full_name
              from pay.pit_finalisation_line l
              left join pay.employee_pay_profile p on p.tenant_id = l.tenant_id and p.employment_id = l.employment_id
            """;

    private static Finalisation header(ResultSet rs, int n) throws SQLException {
        return new Finalisation(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("le_tax_code"), rs.getString("tax_authority_code"), rs.getInt("tax_year"),
                rs.getString("form_version"), rs.getString("status"), instant(rs, "calculated_at"),
                instant(rs, "approved_at"), rs.getObject("approved_by", UUID.class),
                rs.getBoolean("is_supplementary"), rs.getInt("supplement_seq"), rs.getString("xml_sha256"),
                instant(rs, "exported_at"), rs.getString("submission_ref"), rs.getInt("version"));
    }

    private static Line line(ResultSet rs, int n) throws SQLException {
        return new Line(rs.getObject("id", UUID.class), rs.getObject("finalisation_id", UUID.class),
                rs.getString("annex_code"), rs.getObject("employment_id", UUID.class),
                rs.getObject("person_id", UUID.class), rs.getObject("casual_payee_id", UUID.class),
                rs.getBoolean("is_authorised"),
                rs.getBigDecimal("taxable_income_amount"), rs.getBigDecimal("assessable_income_amount"),
                rs.getBigDecimal("family_deduction_amount"), rs.getInt("self_deduction_months"),
                rs.getInt("dependant_months"), rs.getBigDecimal("si_deduction_amount"),
                rs.getBigDecimal("other_deduction_amount"), rs.getBigDecimal("pit_due_amount"),
                rs.getBigDecimal("pit_withheld_amount"), rs.getBigDecimal("pit_refund_amount"),
                rs.getBigDecimal("pit_payable_amount"), rs.getString("detail"), rs.getString("adjustment_status"),
                rs.getObject("adjustment_run_id", UUID.class), rs.getString("adjustment_note"),
                rs.getString("employee_no"), rs.getString("full_name"));
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
