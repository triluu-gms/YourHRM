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
 * SQL of casual income (US-PAY-075/076): {@code pay.casual_payee} (P3 columns encrypted by the caller),
 * {@code pay.casual_payment} and the 08/CK-TNCN commitments {@code pay.pit_commitment} of employees and casual payees.
 * Runs inside the caller's Payroll transaction; optimistic locking on {@code version}.
 */
@Component
public class CasualStore {

    /** A payee row; P3 values sealed ({@code *_enc}) with their blind index and last four characters. */
    public record Payee(UUID id, String fullName, String idDocType, byte[] nationalIdEnc, byte[] nationalIdBidx,
            String nationalIdLast4, byte[] taxCodeEnc, byte[] taxCodeBidx, String taxCodeLast4, String residency,
            String address, String email, String bankCode, byte[] accountNoEnc, byte[] accountNoBidx,
            String accountNoLast4, int keyVersion, UUID hrPersonId, String status, int version) {
    }

    public record Payment(UUID id, UUID casualPayeeId, UUID legalEntityId, UUID runId, LocalDate paymentDate,
            LocalDate taxMonth, String contractRef, String description, BigDecimal grossAmount,
            String withholdingMethod, BigDecimal withholdingRate, BigDecimal pitAmount, BigDecimal netAmount,
            UUID commitmentId, UUID costCentreId, Long legalPackVersion, String status, Instant approvedAt,
            UUID approvedBy, Instant paidAt, UUID createdBy, int version) {
    }

    public record Commitment(UUID id, String payeeKind, UUID employmentId, UUID casualPayeeId, int taxYear,
            BigDecimal estimatedIncome, boolean hasTaxCode, String status, String submittedVia, Instant submittedAt,
            String stepUpRef, Instant exceededAt, int version) {
    }

    private final PayDb db;

    public CasualStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ------------------------------------------------------------------------------------------ payees

    private static final String PAYEE = """
            select id, full_name, id_doc_type, national_id_enc, national_id_bidx, national_id_last4, tax_code_enc,
                   tax_code_bidx, tax_code_last4, residency, address, email, bank_code, account_no_enc,
                   account_no_bidx, account_no_last4, subject_key_version, hr_person_id, status, version
              from pay.casual_payee""";

    public Optional<Payee> payee(UUID id) {
        return db.jdbc().sql(PAYEE + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query(CasualStore::payee).optional();
    }

    public Optional<Payee> payeeByNationalId(byte[] bidx) {
        return db.jdbc().sql(PAYEE + " where tenant_id = :t and national_id_bidx = :b").param("t", tenant())
                .param("b", bidx).query(CasualStore::payee).optional();
    }

    /** Payees by name (contains, case-insensitive) or exact national id / tax code blind index. */
    public List<Payee> payees(String name, byte[] idBidx, String status) {
        return db.jdbc().sql(PAYEE + " " + """
                         where tenant_id = :t
                           and (cast(:name as text) is null or full_name ilike '%' || :name || '%')
                           and (cast(:b as bytea) is null or national_id_bidx = :b or tax_code_bidx = :b)
                           and (cast(:st as text) is null or status = :st)
                         order by full_name, id limit 500""")
                .param("t", tenant()).param("name", name).param("b", idBidx).param("st", status)
                .query(CasualStore::payee).list();
    }

    public void insertPayee(Payee p) {
        db.jdbc().sql("""
                        insert into pay.casual_payee (tenant_id, id, full_name, id_doc_type, national_id_enc,
                               national_id_bidx, national_id_last4, tax_code_enc, tax_code_bidx, tax_code_last4,
                               residency, address, email, bank_code, account_no_enc, account_no_bidx,
                               account_no_last4, subject_key_version, hr_person_id, status, created_by, updated_by)
                        values (:t, :id, :name, :doc, :nid, :nidb, :nid4, :tax, :taxb, :tax4, :res, :addr, :email,
                                :bank, :acc, :accb, :acc4, :kv, :hr, 'ACTIVE', :by, :by)""")
                .params(payeeParams(p)).param("by", actor()).update();
    }

    public boolean updatePayee(Payee p) {
        return db.jdbc().sql("""
                        update pay.casual_payee set full_name = :name, id_doc_type = :doc, national_id_enc = :nid,
                               national_id_bidx = :nidb, national_id_last4 = :nid4, tax_code_enc = :tax,
                               tax_code_bidx = :taxb, tax_code_last4 = :tax4, residency = :res, address = :addr,
                               email = :email, bank_code = :bank, account_no_enc = :acc, account_no_bidx = :accb,
                               account_no_last4 = :acc4, subject_key_version = :kv, hr_person_id = :hr,
                               status = :st, version = version + 1, updated_at = now(), updated_by = :by
                         where tenant_id = :t and id = :id and version = :v""")
                .params(payeeParams(p)).param("st", p.status()).param("v", p.version()).param("by", actor())
                .update() == 1;
    }

    private static java.util.Map<String, Object> payeeParams(Payee p) {
        java.util.Map<String, Object> m = new java.util.HashMap<>();
        m.put("t", tenant());
        m.put("id", p.id());
        m.put("name", p.fullName());
        m.put("doc", p.idDocType());
        m.put("nid", p.nationalIdEnc());
        m.put("nidb", p.nationalIdBidx());
        m.put("nid4", p.nationalIdLast4());
        m.put("tax", p.taxCodeEnc());
        m.put("taxb", p.taxCodeBidx());
        m.put("tax4", p.taxCodeLast4());
        m.put("res", p.residency());
        m.put("addr", p.address());
        m.put("email", p.email());
        m.put("bank", p.bankCode());
        m.put("acc", p.accountNoEnc());
        m.put("accb", p.accountNoBidx());
        m.put("acc4", p.accountNoLast4());
        m.put("kv", p.keyVersion());
        m.put("hr", p.hrPersonId());
        return m;
    }

    // ------------------------------------------------------------------------------------------ payments

    private static final String PAYMENT = """
            select id, casual_payee_id, legal_entity_id, run_id, payment_date, tax_month, contract_ref, description,
                   gross_amount, withholding_method, withholding_rate, pit_amount, net_amount, commitment_id,
                   cost_centre_id, legal_pack_version, status, approved_at, approved_by, paid_at, created_by, version
              from pay.casual_payment""";

    public Optional<Payment> payment(UUID id) {
        return db.jdbc().sql(PAYMENT + " where tenant_id = :t and id = :id for update").param("t", tenant())
                .param("id", id).query(CasualStore::payment).optional();
    }

    public List<Payment> payments(UUID payeeId, UUID legalEntityId, LocalDate fromMonth, LocalDate toMonthExclusive) {
        return db.jdbc().sql(PAYMENT + " " + """
                         where tenant_id = :t
                           and (cast(:p as uuid) is null or casual_payee_id = :p)
                           and (cast(:le as uuid) is null or legal_entity_id = :le)
                           and (cast(:from as date) is null or tax_month >= :from)
                           and (cast(:to as date) is null or tax_month < :to)
                         order by payment_date, id""")
                .param("t", tenant()).param("p", payeeId).param("le", legalEntityId).param("from", fromMonth)
                .param("to", toMonthExclusive).query(CasualStore::payment).list();
    }

    /** Gross of the payee's payments of the tax year that are not cancelled, except {@code excludeId}. */
    public BigDecimal yearGross(UUID payeeId, int taxYear, UUID excludeId) {
        return db.jdbc().sql("""
                        select coalesce(sum(gross_amount), 0) from pay.casual_payment
                         where tenant_id = :t and casual_payee_id = :p and status <> 'CANCELLED'
                           and tax_month >= :from and tax_month < :to
                           and (cast(:ex as uuid) is null or id <> :ex)""")
                .param("t", tenant()).param("p", payeeId).param("from", LocalDate.of(taxYear, 1, 1))
                .param("to", LocalDate.of(taxYear + 1, 1, 1)).param("ex", excludeId)
                .query(BigDecimal.class).single();
    }

    public void insertPayment(Payment p) {
        db.jdbc().sql("""
                        insert into pay.casual_payment (tenant_id, id, casual_payee_id, legal_entity_id, payment_date,
                               tax_month, contract_ref, description, gross_amount, withholding_method,
                               withholding_rate, pit_amount, net_amount, commitment_id, cost_centre_id,
                               legal_pack_version, status, created_by, updated_by)
                        values (:t, :id, :p, :le, :d, :m, :ref, :desc, :gross, :method, :rate, :pit, :net, :c, :cc,
                                :pack, 'DRAFT', :by, :by)""")
                .params(paymentParams(p)).param("by", actor()).update();
    }

    public boolean updatePayment(Payment p) {
        return db.jdbc().sql("""
                        update pay.casual_payment set payment_date = :d, tax_month = :m, contract_ref = :ref,
                               description = :desc, gross_amount = :gross, withholding_method = :method,
                               withholding_rate = :rate, pit_amount = :pit, net_amount = :net, commitment_id = :c,
                               cost_centre_id = :cc, legal_pack_version = :pack, status = :st,
                               approved_at = :aat, approved_by = :aby, paid_at = :pat,
                               version = version + 1, updated_at = now(), updated_by = :by
                         where tenant_id = :t and id = :id and version = :v""")
                .params(paymentParams(p)).param("st", p.status())
                .param("aat", p.approvedAt() == null ? null : OffsetDateTime.ofInstant(p.approvedAt(),
                        java.time.ZoneOffset.UTC))
                .param("aby", p.approvedBy())
                .param("pat", p.paidAt() == null ? null : OffsetDateTime.ofInstant(p.paidAt(), java.time.ZoneOffset.UTC))
                .param("v", p.version()).param("by", actor()).update() == 1;
    }

    private static java.util.Map<String, Object> paymentParams(Payment p) {
        java.util.Map<String, Object> m = new java.util.HashMap<>();
        m.put("t", tenant());
        m.put("id", p.id());
        m.put("p", p.casualPayeeId());
        m.put("le", p.legalEntityId());
        m.put("d", p.paymentDate());
        m.put("m", p.taxMonth());
        m.put("ref", p.contractRef());
        m.put("desc", p.description());
        m.put("gross", p.grossAmount());
        m.put("method", p.withholdingMethod());
        m.put("rate", p.withholdingRate());
        m.put("pit", p.pitAmount());
        m.put("net", p.netAmount());
        m.put("c", p.commitmentId());
        m.put("cc", p.costCentreId());
        m.put("pack", p.legalPackVersion());
        return m;
    }

    // ------------------------------------------------------------------------------------------ commitments

    private static final String COMMITMENT = """
            select id, payee_kind, employment_id, casual_payee_id, tax_year, estimated_income_amount, has_tax_code,
                   status, submitted_via, submitted_at, step_up_ref, exceeded_at, version
              from pay.pit_commitment""";

    public Optional<Commitment> commitment(UUID id) {
        return db.jdbc().sql(COMMITMENT + " where tenant_id = :t and id = :id for update").param("t", tenant())
                .param("id", id).query(CasualStore::commitment).optional();
    }

    /** The VALID commitment of an employment or a casual payee for the tax year. */
    public Optional<Commitment> validCommitment(UUID employmentId, UUID casualPayeeId, int taxYear) {
        return db.jdbc().sql(COMMITMENT + " " + """
                         where tenant_id = :t and tax_year = :y and status = 'VALID'
                           and ((cast(:e as uuid) is not null and employment_id = :e)
                             or (cast(:p as uuid) is not null and casual_payee_id = :p))""")
                .param("t", tenant()).param("y", (short) taxYear).param("e", employmentId).param("p", casualPayeeId)
                .query(CasualStore::commitment).optional();
    }

    public List<Commitment> commitments(UUID employmentId, UUID casualPayeeId, Integer taxYear) {
        return db.jdbc().sql(COMMITMENT + " " + """
                         where tenant_id = :t
                           and (cast(:y as smallint) is null or tax_year = :y)
                           and (cast(:e as uuid) is null or employment_id = :e)
                           and (cast(:p as uuid) is null or casual_payee_id = :p)
                         order by tax_year desc, submitted_at desc""")
                .param("t", tenant()).param("y", taxYear == null ? null : taxYear.shortValue())
                .param("e", employmentId).param("p", casualPayeeId).query(CasualStore::commitment).list();
    }

    public void insertCommitment(Commitment c) {
        db.jdbc().sql("""
                        insert into pay.pit_commitment (tenant_id, id, payee_kind, employment_id, casual_payee_id,
                               tax_year, estimated_income_amount, has_tax_code, status, submitted_via, step_up_ref,
                               created_by, updated_by)
                        values (:t, :id, :kind, :e, :p, :y, :est, :tax, 'VALID', :via, :ref, :by, :by)""")
                .param("t", tenant()).param("id", c.id()).param("kind", c.payeeKind()).param("e", c.employmentId())
                .param("p", c.casualPayeeId()).param("y", (short) c.taxYear()).param("est", c.estimatedIncome())
                .param("tax", c.hasTaxCode()).param("via", c.submittedVia()).param("ref", c.stepUpRef())
                .param("by", actor()).update();
    }

    public boolean setCommitmentStatus(UUID id, String status, boolean exceeded) {
        return db.jdbc().sql("""
                        update pay.pit_commitment set status = :st,
                               exceeded_at = case when :ex then now() else exceeded_at end,
                               version = version + 1, updated_at = now(), updated_by = :by
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id).param("st", status).param("ex", exceeded)
                .param("by", actor()).update() == 1;
    }

    // ------------------------------------------------------------------------------------------ mapping

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    private static Payee payee(ResultSet rs, int n) throws SQLException {
        return new Payee(rs.getObject("id", UUID.class), rs.getString("full_name"), rs.getString("id_doc_type"),
                rs.getBytes("national_id_enc"), rs.getBytes("national_id_bidx"), rs.getString("national_id_last4"),
                rs.getBytes("tax_code_enc"), rs.getBytes("tax_code_bidx"), rs.getString("tax_code_last4"),
                rs.getString("residency"), rs.getString("address"), rs.getString("email"),
                rs.getString("bank_code"), rs.getBytes("account_no_enc"), rs.getBytes("account_no_bidx"),
                rs.getString("account_no_last4"), rs.getInt("subject_key_version"),
                rs.getObject("hr_person_id", UUID.class), rs.getString("status"), rs.getInt("version"));
    }

    private static Payment payment(ResultSet rs, int n) throws SQLException {
        long pack = rs.getLong("legal_pack_version");
        return new Payment(rs.getObject("id", UUID.class), rs.getObject("casual_payee_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("run_id", UUID.class),
                rs.getObject("payment_date", LocalDate.class), rs.getObject("tax_month", LocalDate.class),
                rs.getString("contract_ref"), rs.getString("description"), rs.getBigDecimal("gross_amount"),
                rs.getString("withholding_method"), rs.getBigDecimal("withholding_rate"),
                rs.getBigDecimal("pit_amount"), rs.getBigDecimal("net_amount"),
                rs.getObject("commitment_id", UUID.class), rs.getObject("cost_centre_id", UUID.class),
                rs.wasNull() ? null : pack, rs.getString("status"), instant(rs, "approved_at"),
                rs.getObject("approved_by", UUID.class), instant(rs, "paid_at"),
                rs.getObject("created_by", UUID.class), rs.getInt("version"));
    }

    private static Commitment commitment(ResultSet rs, int n) throws SQLException {
        return new Commitment(rs.getObject("id", UUID.class), rs.getString("payee_kind"),
                rs.getObject("employment_id", UUID.class), rs.getObject("casual_payee_id", UUID.class),
                rs.getInt("tax_year"), rs.getBigDecimal("estimated_income_amount"), rs.getBoolean("has_tax_code"),
                rs.getString("status"), rs.getString("submitted_via"), instant(rs, "submitted_at"),
                rs.getString("step_up_ref"), instant(rs, "exceeded_at"), rs.getInt("version"));
    }
}
