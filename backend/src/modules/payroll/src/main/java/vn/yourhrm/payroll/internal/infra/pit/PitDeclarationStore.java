package vn.yourhrm.payroll.internal.infra.pit;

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
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the 05/KK-TNCN returns (US-PAY-078): {@code pay.pit_declaration} and its indicator lines
 * {@code pay.pit_declaration_line}. Runs inside the caller's Payroll transaction.
 */
@Component
public class PitDeclarationStore {

    public record Declaration(UUID id, UUID legalEntityId, String leTaxCode, String taxAuthorityCode, String formCode,
            String formVersion, String periodType, LocalDate periodStart, boolean supplementary, int supplementSeq,
            String status, Integer headcount, BigDecimal taxableTotal, BigDecimal pitTotal, String xmlSha256,
            Instant exportedAt, String submissionRef, Instant createdAt, int version) {
    }

    /** One indicator: {@code count} for headcounts, {@code amount} otherwise. */
    public record Line(String indicatorCode, BigDecimal amount, Integer count) {
    }

    private final PayDb db;

    public PitDeclarationStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    public Optional<Declaration> find(UUID id, boolean lock) {
        return db.jdbc().sql("select * from pay.pit_declaration where tenant_id = :t and id = :id"
                        + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(PitDeclarationStore::row).optional();
    }

    /** The latest (highest supplement) return of the period that is not cancelled, locked. */
    public Optional<Declaration> latest(UUID legalEntityId, String formCode, LocalDate periodStart) {
        return db.jdbc().sql("""
                        select * from pay.pit_declaration
                         where tenant_id = :t and legal_entity_id = :le and form_code = :f
                           and period_start_month = :m and status <> 'CANCELLED'
                         order by supplement_seq desc limit 1 for update""")
                .param("t", tenant()).param("le", legalEntityId).param("f", formCode).param("m", periodStart)
                .query(PitDeclarationStore::row).optional();
    }

    public int nextSupplement(UUID legalEntityId, String formCode, LocalDate periodStart) {
        return db.jdbc().sql("""
                        select coalesce(max(supplement_seq) + 1, 0) from pay.pit_declaration
                         where tenant_id = :t and legal_entity_id = :le and form_code = :f
                           and period_start_month = :m""")
                .param("t", tenant()).param("le", legalEntityId).param("f", formCode).param("m", periodStart)
                .query(Integer.class).single();
    }

    /** Returns of the legal entity whose period starts in the tax year (all when null). */
    public List<Declaration> list(UUID legalEntityId, Integer taxYear) {
        return db.jdbc().sql("""
                        select * from pay.pit_declaration
                         where tenant_id = :t and legal_entity_id = :le
                           and (cast(:from as date) is null or period_start_month >= :from)
                           and (cast(:to as date) is null or period_start_month < :to)
                         order by period_start_month, supplement_seq""")
                .param("t", tenant()).param("le", legalEntityId)
                .param("from", taxYear == null ? null : LocalDate.of(taxYear, 1, 1))
                .param("to", taxYear == null ? null : LocalDate.of(taxYear + 1, 1, 1))
                .query(PitDeclarationStore::row).list();
    }

    public UUID insert(Declaration d) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.pit_declaration (tenant_id, id, legal_entity_id, le_tax_code,
                               tax_authority_code, form_code, form_version, period_type, period_start_month,
                               is_supplementary, supplement_seq, status, headcount, taxable_income_total, pit_total,
                               created_by, updated_by)
                        values (:t, :id, :le, :mst, :cqt, :f, :v, :pt, :m, :sup, :seq, 'GENERATED', :hc, :tx, :pit,
                                :a, :a)""")
                .param("t", tenant()).param("id", id).param("le", d.legalEntityId()).param("mst", d.leTaxCode())
                .param("cqt", d.taxAuthorityCode()).param("f", d.formCode()).param("v", d.formVersion())
                .param("pt", d.periodType()).param("m", d.periodStart()).param("sup", d.supplementSeq() > 0)
                .param("seq", d.supplementSeq()).param("hc", d.headcount()).param("tx", d.taxableTotal())
                .param("pit", d.pitTotal()).param("a", actor())
                .update();
        return id;
    }

    /** Regenerates a GENERATED return in place: header values. */
    public void regenerate(UUID id, Declaration d) {
        db.jdbc().sql("""
                        update pay.pit_declaration
                           set le_tax_code = :mst, tax_authority_code = :cqt, form_version = :v, period_type = :pt,
                               headcount = :hc, taxable_income_total = :tx, pit_total = :pit, updated_by = :a,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("mst", d.leTaxCode()).param("cqt", d.taxAuthorityCode()).param("v", d.formVersion())
                .param("pt", d.periodType()).param("hc", d.headcount()).param("tx", d.taxableTotal())
                .param("pit", d.pitTotal()).param("a", actor()).param("t", tenant()).param("id", id)
                .update();
    }

    public void replaceLines(UUID declarationId, List<Line> lines) {
        db.jdbc().sql("delete from pay.pit_declaration_line where tenant_id = :t and declaration_id = :d")
                .param("t", tenant()).param("d", declarationId).update();
        for (Line l : lines) {
            db.jdbc().sql("""
                            insert into pay.pit_declaration_line (tenant_id, declaration_id, indicator_code,
                                   value_amount, value_count, created_by)
                            values (:t, :d, :c, :amt, :cnt, :a)""")
                    .param("t", tenant()).param("d", declarationId).param("c", l.indicatorCode())
                    .param("amt", l.amount()).param("cnt", l.count()).param("a", actor())
                    .update();
        }
    }

    public List<Line> lines(UUID declarationId) {
        return db.jdbc().sql("""
                        select indicator_code, value_amount, value_count from pay.pit_declaration_line
                         where tenant_id = :t and declaration_id = :d
                         order by length(indicator_code), indicator_code""")
                .param("t", tenant()).param("d", declarationId)
                .query((rs, n) -> {
                    int c = rs.getInt("value_count");
                    Integer count = rs.wasNull() ? null : c;
                    return new Line(rs.getString("indicator_code"), rs.getBigDecimal("value_amount"), count);
                })
                .list();
    }

    public void markExported(UUID id, String sha256) {
        db.jdbc().sql("""
                        update pay.pit_declaration
                           set status = case when status in ('GENERATED', 'DRAFT') then 'EXPORTED' else status end,
                               exported_at = now(), exported_by = :a, xml_sha256 = :sha, updated_by = :a,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("a", actor()).param("sha", sha256).param("t", tenant()).param("id", id).update();
    }

    public void setStatus(UUID id, String status, String submissionRef) {
        db.jdbc().sql("""
                        update pay.pit_declaration
                           set status = :st, submission_ref = coalesce(:ref, submission_ref), updated_by = :a,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("st", status).param("ref", submissionRef).param("a", actor()).param("t", tenant())
                .param("id", id).update();
    }

    /** Why a return exists (PAY-P2-18): MANUAL, or PIT_RETRO with the paying run that generated it. */
    public record Trigger(String source, UUID runId) {
    }

    public Trigger trigger(UUID id) {
        return db.jdbc().sql("""
                        select trigger_source, trigger_run_id from pay.pit_declaration
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id)
                .query((rs, n) -> new Trigger(rs.getString("trigger_source"), rs.getObject("trigger_run_id", UUID.class)))
                .optional().orElse(new Trigger("MANUAL", null));
    }

    /**
     * PAY-P2-18: a return generated by the approval of a paying run whose retro was taxed in the period (DRAFT for C&amp;B
     * to review and file; {@code draft = false} keeps the status of a regenerated GENERATED return).
     */
    public void markRetro(UUID id, UUID runId, boolean draft) {
        db.jdbc().sql("""
                        update pay.pit_declaration
                           set status = case when :draft then 'DRAFT' else status end, trigger_source = 'PIT_RETRO',
                               trigger_run_id = :r, updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("draft", draft).param("r", runId).param("a", actor()).param("t", tenant()).param("id", id)
                .update();
    }

    private static Declaration row(ResultSet rs, int n) throws SQLException {
        int hc = rs.getInt("headcount");
        Integer headcount = rs.wasNull() ? null : hc;
        return new Declaration(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("le_tax_code"), rs.getString("tax_authority_code"), rs.getString("form_code"),
                rs.getString("form_version"), rs.getString("period_type"),
                rs.getObject("period_start_month", LocalDate.class), rs.getBoolean("is_supplementary"),
                rs.getInt("supplement_seq"), rs.getString("status"), headcount,
                rs.getBigDecimal("taxable_income_total"), rs.getBigDecimal("pit_total"), rs.getString("xml_sha256"),
                instant(rs, "exported_at"), rs.getString("submission_ref"), instant(rs, "created_at"),
                rs.getInt("version"));
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
