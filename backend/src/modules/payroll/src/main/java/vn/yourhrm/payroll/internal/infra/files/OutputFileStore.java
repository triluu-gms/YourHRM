package vn.yourhrm.payroll.internal.infra.files;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The generated files of Payroll as the SaaS output file centre lists them (US-SAAS-052): bank payment files, GL
 * journals, 05/KK and 05/QTT returns and issued e-PIT certificates with a PDF. Live files only (a cancelled or
 * replaced file is not offered). Row visibility is decided by the caller (legal entity / pay group scope).
 */
@Repository
public class OutputFileStore {

    /** One file: {@code payGroupId} only for run-based files (pay-group visibility). */
    public record Row(String kind, UUID id, UUID legalEntityId, UUID payGroupId, String title, LocalDate period,
            String status, Instant generatedAt, Instant uploadedAt, String sha256, Integer rowCount, String reference,
            int version) {
    }

    private final PayDb db;

    public OutputFileStore(PayDb db) {
        this.db = db;
    }

    public List<Row> bankFiles(UUID le, LocalDate from, LocalDate to, int limit) {
        return db.jdbc().sql("""
                        select 'BANK_PAYMENT_FILE' as kind, f.id, f.legal_entity_id, r.pay_group_id,
                               f.template_code || ' #' || f.file_seq as title, f.payment_date as period, f.status,
                               f.created_at, f.sent_at as uploaded_at, f.file_sha256 as sha256,
                               f.line_count as row_count, r.run_no as reference, f.version
                          from pay.bank_payment_file f join pay.payroll_run r on r.tenant_id = f.tenant_id
                                and r.id = f.run_id
                         where f.tenant_id = :t and f.status <> 'CANCELLED'""" + filters("f.payment_date"))
                .param("t", tenant()).param("le", le).param("from", from).param("to", to).param("limit", limit)
                .query(OutputFileStore::row).list();
    }

    public List<Row> glJournals(UUID le, LocalDate from, LocalDate to, int limit) {
        return db.jdbc().sql("""
                        select 'GL_JOURNAL' as kind, f.id, f.legal_entity_id, r.pay_group_id,
                               f.journal_no as title, f.period_month as period, f.status, f.created_at,
                               f.exported_at as uploaded_at, f.file_sha256 as sha256, null::int as row_count,
                               r.run_no as reference, f.version
                          from pay.gl_journal f join pay.payroll_run r on r.tenant_id = f.tenant_id and r.id = f.run_id
                         where f.tenant_id = :t and f.status <> 'CANCELLED'""" + filters("f.period_month"))
                .param("t", tenant()).param("le", le).param("from", from).param("to", to).param("limit", limit)
                .query(OutputFileStore::row).list();
    }

    public List<Row> pit05kk(UUID le, LocalDate from, LocalDate to, int limit) {
        return db.jdbc().sql("""
                        select 'PIT_05KK_XML' as kind, f.id, f.legal_entity_id, null::uuid as pay_group_id,
                               '05/KK-TNCN ' || f.period_type || ' ' || to_char(f.period_start_month, 'YYYY-MM')
                                 || case when f.is_supplementary then ' BS' || f.supplement_seq else '' end as title,
                               f.period_start_month as period, f.status, f.created_at,
                               case when f.status = 'SUBMITTED' then f.updated_at end as uploaded_at,
                               f.xml_sha256 as sha256, f.headcount as row_count, f.submission_ref as reference,
                               f.version
                          from pay.pit_declaration f
                         where f.tenant_id = :t and f.status in ('GENERATED','EXPORTED','SUBMITTED')"""
                        + filters("f.period_start_month"))
                .param("t", tenant()).param("le", le).param("from", from).param("to", to).param("limit", limit)
                .query(OutputFileStore::row).list();
    }

    public List<Row> pit05qtt(UUID le, LocalDate from, LocalDate to, int limit) {
        return db.jdbc().sql("""
                        select 'PIT_05QTT_XML' as kind, f.id, f.legal_entity_id, null::uuid as pay_group_id,
                               '05/QTT-TNCN ' || f.tax_year
                                 || case when f.is_supplementary then ' BS' || f.supplement_seq else '' end as title,
                               make_date(f.tax_year, 12, 31) as period, f.status, f.created_at,
                               case when f.status = 'SUBMITTED' then f.updated_at end as uploaded_at,
                               f.xml_sha256 as sha256, null::int as row_count, f.submission_ref as reference, f.version
                          from pay.pit_finalisation f
                         where f.tenant_id = :t and f.status in ('APPROVED','EXPORTED','SUBMITTED')"""
                        + filters("make_date(f.tax_year, 12, 31)"))
                .param("t", tenant()).param("le", le).param("from", from).param("to", to).param("limit", limit)
                .query(OutputFileStore::row).list();
    }

    public List<Row> certificates(UUID le, LocalDate from, LocalDate to, int limit) {
        return db.jdbc().sql("""
                        select 'PIT_CERTIFICATE_PDF' as kind, f.id, f.legal_entity_id, null::uuid as pay_group_id,
                               'CTT ' || f.tax_year || ' #' || f.cert_no as title, f.issue_date as period, f.status,
                               f.created_at, null::timestamptz as uploaded_at, f.xml_sha256 as sha256,
                               null::int as row_count, f.signature_status as reference, f.version
                          from pay.pit_certificate f
                         where f.tenant_id = :t and f.status = 'ISSUED' and f.pdf_document_id is not null"""
                        + filters("f.issue_date"))
                .param("t", tenant()).param("le", le).param("from", from).param("to", to).param("limit", limit)
                .query(OutputFileStore::row).list();
    }

    /** The current version of a bank payment file (to mark it sent). */
    public Integer bankFileVersion(UUID id) {
        return db.jdbc().sql("select version from pay.bank_payment_file where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(Integer.class).optional().orElse(null);
    }

    private static String filters(String periodColumn) {
        return " and (cast(:le as uuid) is null or f.legal_entity_id = :le)"
                + " and (cast(:from as date) is null or " + periodColumn + " >= :from)"
                + " and (cast(:to as date) is null or " + periodColumn + " <= :to)"
                + " order by f.created_at desc limit :limit";
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getString("kind"), rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("pay_group_id", UUID.class), rs.getString("title"), rs.getObject("period", LocalDate.class),
                rs.getString("status"), ts(rs.getTimestamp("created_at")), ts(rs.getTimestamp("uploaded_at")),
                rs.getString("sha256"), (Integer) rs.getObject("row_count"), rs.getString("reference"),
                rs.getInt("version"));
    }

    private static Instant ts(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
