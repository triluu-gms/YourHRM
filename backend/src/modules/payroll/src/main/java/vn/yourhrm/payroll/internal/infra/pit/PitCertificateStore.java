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
 * SQL of the PIT withholding certificates (BR-PAY-059, US-PAY-082): {@code pay.pit_certificate_series} (one number
 * series per legal entity × symbol, numbers drawn under the row lock of {@code UPDATE ... RETURNING}, so a rolled-back
 * issue gives its number back and the series stays gap-free) and {@code pay.pit_certificate} (write-once except the
 * lifecycle and document columns). Runs inside the caller's Payroll transaction.
 */
@Component
public class PitCertificateStore {

    public record Series(UUID id, UUID legalEntityId, String templateCode, String symbol, int lastNo, String status,
            int version) {
    }

    public record Certificate(UUID id, UUID seriesId, int certNo, UUID legalEntityId, LocalDate issueDate,
            String recipientKind, UUID employmentId, UUID personId, UUID casualPayeeId, int taxYear,
            LocalDate fromMonth, LocalDate toMonth, BigDecimal taxable, BigDecimal pitWithheld,
            BigDecimal siDeduction, String residency, String xmlSha256, UUID pdfDocumentId, String signatureStatus,
            String status, UUID replacesId, String cancelReason, Instant cancelledAt, String templateCode,
            String symbol, Instant createdAt, int version) {
    }

    private final PayDb db;

    public PitCertificateStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ------------------------------------------------------------------------------------------ series

    public UUID insertSeries(UUID legalEntityId, String templateCode, String symbol) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.pit_certificate_series (tenant_id, id, legal_entity_id, template_code, symbol,
                               created_by, updated_by)
                        values (:t, :id, :le, :tc, :sy, :a, :a)""")
                .param("t", tenant()).param("id", id).param("le", legalEntityId).param("tc", templateCode)
                .param("sy", symbol).param("a", actor()).update();
        return id;
    }

    public boolean seriesExists(UUID legalEntityId, String symbol) {
        return db.jdbc().sql("""
                        select exists (select 1 from pay.pit_certificate_series
                                        where tenant_id = :t and legal_entity_id = :le and symbol = :sy)""")
                .param("t", tenant()).param("le", legalEntityId).param("sy", symbol).query(Boolean.class).single();
    }

    public Optional<Series> series(UUID id) {
        return db.jdbc().sql("select * from pay.pit_certificate_series where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(PitCertificateStore::series).optional();
    }

    public List<Series> seriesOf(UUID legalEntityId) {
        return db.jdbc().sql("""
                        select * from pay.pit_certificate_series where tenant_id = :t and legal_entity_id = :le
                         order by symbol""")
                .param("t", tenant()).param("le", legalEntityId).query(PitCertificateStore::series).list();
    }

    public void closeSeries(UUID id) {
        db.jdbc().sql("""
                        update pay.pit_certificate_series
                           set status = 'CLOSED', updated_at = now(), updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("a", actor()).param("t", tenant()).param("id", id).update();
    }

    /**
     * The next number of an ACTIVE series, drawn under the row lock; empty when the series is closed. The number is
     * only consumed when the caller's transaction commits.
     */
    public Optional<Integer> allocate(UUID seriesId) {
        return db.jdbc().sql("""
                        update pay.pit_certificate_series
                           set last_no = last_no + 1, updated_at = now(), updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id and status = 'ACTIVE'
                        returning last_no""")
                .param("a", actor()).param("t", tenant()).param("id", seriesId).query(Integer.class).optional();
    }

    // ------------------------------------------------------------------------------------------ certificates

    public void insert(Certificate c) {
        db.jdbc().sql("""
                        insert into pay.pit_certificate (tenant_id, id, series_id, cert_no, legal_entity_id, issue_date,
                               recipient_kind, employment_id, person_id, casual_payee_id, tax_year, from_month, to_month,
                               taxable_income_amount, pit_withheld_amount, si_deduction_amount, residency, xml_sha256,
                               signature_status, status, replaces_id, created_by, updated_by)
                        values (:t, :id, :s, :no, :le, :d, :kind, :emp, :p, :payee, :y, :from, :to, :taxable, :pit,
                                :si, :res, :sha, 'UNSIGNED', 'ISSUED', :rep, :a, :a)""")
                .param("t", tenant()).param("id", c.id()).param("s", c.seriesId()).param("no", c.certNo())
                .param("le", c.legalEntityId()).param("d", c.issueDate()).param("kind", c.recipientKind())
                .param("emp", c.employmentId()).param("p", c.personId()).param("payee", c.casualPayeeId())
                .param("y", (short) c.taxYear()).param("from", c.fromMonth()).param("to", c.toMonth())
                .param("taxable", c.taxable()).param("pit", c.pitWithheld()).param("si", c.siDeduction())
                .param("res", c.residency()).param("sha", c.xmlSha256()).param("rep", c.replacesId())
                .param("a", actor()).update();
    }

    public Optional<Certificate> find(UUID id, boolean lock) {
        return db.jdbc().sql(SELECT + " where c.tenant_id = :t and c.id = :id" + (lock ? " for update of c" : ""))
                .param("t", tenant()).param("id", id).query(PitCertificateStore::row).optional();
    }

    /** Certificates of a legal entity, optionally of a year / employment / casual payee, by series and number. */
    public List<Certificate> list(UUID legalEntityId, Integer taxYear, UUID employmentId, UUID casualPayeeId) {
        return db.jdbc().sql(SELECT + """
                         where c.tenant_id = :t and (cast(:le as uuid) is null or c.legal_entity_id = :le)
                           and (cast(:y as smallint) is null or c.tax_year = :y)
                           and (cast(:emp as uuid) is null or c.employment_id = :emp)
                           and (cast(:payee as uuid) is null or c.casual_payee_id = :payee)
                         order by c.tax_year, s.symbol, c.cert_no""")
                .param("t", tenant()).param("le", legalEntityId)
                .param("y", taxYear == null ? null : taxYear.shortValue()).param("emp", employmentId)
                .param("payee", casualPayeeId).query(PitCertificateStore::row).list();
    }

    /** ISSUED → CANCELLED (with the reason) or REPLACED; the number stays used. */
    public void close(UUID id, String status, String reason) {
        int n = db.jdbc().sql("""
                        update pay.pit_certificate
                           set status = :st, cancel_reason = :r,
                               cancelled_at = case when :st = 'CANCELLED' then clock_timestamp() end,
                               cancelled_by = case when :st = 'CANCELLED' then cast(:a as uuid) end,
                               updated_at = now(), updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id and status = 'ISSUED'""")
                .param("st", status).param("r", reason).param("a", actor()).param("t", tenant()).param("id", id)
                .update();
        if (n != 1) {
            throw new IllegalStateException("pit_certificate " + id + " is not ISSUED");
        }
    }

    public void setPdf(UUID id, UUID documentId) {
        db.jdbc().sql("""
                        update pay.pit_certificate
                           set pdf_document_id = :d, updated_at = now(), updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("d", documentId).param("a", actor()).param("t", tenant()).param("id", id).update();
    }

    private static final String SELECT = """
            select c.*, s.template_code, s.symbol
              from pay.pit_certificate c
              join pay.pit_certificate_series s on s.tenant_id = c.tenant_id and s.id = c.series_id
            """;

    private static Series series(ResultSet rs, int n) throws SQLException {
        return new Series(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("template_code"), rs.getString("symbol"), rs.getInt("last_no"), rs.getString("status"),
                rs.getInt("version"));
    }

    private static Certificate row(ResultSet rs, int n) throws SQLException {
        return new Certificate(rs.getObject("id", UUID.class), rs.getObject("series_id", UUID.class),
                rs.getInt("cert_no"), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("issue_date", LocalDate.class), rs.getString("recipient_kind"),
                rs.getObject("employment_id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getObject("casual_payee_id", UUID.class), rs.getInt("tax_year"),
                rs.getObject("from_month", LocalDate.class), rs.getObject("to_month", LocalDate.class),
                rs.getBigDecimal("taxable_income_amount"), rs.getBigDecimal("pit_withheld_amount"),
                rs.getBigDecimal("si_deduction_amount"), rs.getString("residency"), rs.getString("xml_sha256"),
                rs.getObject("pdf_document_id", UUID.class), rs.getString("signature_status"),
                rs.getString("status"), rs.getObject("replaces_id", UUID.class), rs.getString("cancel_reason"),
                instant(rs, "cancelled_at"), rs.getString("template_code"), rs.getString("symbol"),
                instant(rs, "created_at"), rs.getInt("version"));
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
