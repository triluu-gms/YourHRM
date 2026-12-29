package vn.yourhrm.saas.internal.infra.billing;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;

/** Payments ({@code saas.payment}) and bank statement lines ({@code saas.bank_statement_line}), BR-SAAS-016. */
@Repository("saasPaymentStore")
public class PaymentStore {

    public record PaymentRow(UUID tenantId, UUID id, UUID invoiceId, String invoiceNo, String method,
            String provider, String providerTxnId, BigDecimal amount, String status, String checkoutUrl,
            UUID statementLineId, String reference, String failure, Instant createdAt, Instant paidAt) {
    }

    public record StatementLine(UUID id, String statementRef, String bankTxnRef, LocalDate valueDate,
            BigDecimal amount, String content, String status, UUID tenantId, UUID invoiceId, UUID paymentId,
            String note, Instant matchedAt, Instant createdAt) {
    }

    private static final String P_COLS = """
            p.tenant_id, p.id, p.invoice_id, i.invoice_no, p.method, p.provider, p.provider_txn_id, p.amount,
            p.status, p.checkout_url, p.statement_line_id, p.reference, p.failure, p.created_at, p.paid_at
              from saas.payment p join saas.invoice i on i.tenant_id = p.tenant_id and i.id = p.invoice_id""";

    private static final String L_COLS = """
            id, statement_ref, bank_txn_ref, value_date, amount, content, status, tenant_id, invoice_id, payment_id,
            note, matched_at, created_at from saas.bank_statement_line""";

    private final PlatformDb db;
    private final SaasDb saas;

    public PaymentStore(PlatformDb db, SaasDb saas) {
        this.db = db;
        this.saas = saas;
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static PaymentRow payment(ResultSet rs, int n) throws SQLException {
        return new PaymentRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getBigDecimal(8),
                rs.getString(9), rs.getString(10), rs.getObject(11, UUID.class), rs.getString(12), rs.getString(13),
                instant(rs.getTimestamp(14)), instant(rs.getTimestamp(15)));
    }

    private static StatementLine line(ResultSet rs, int n) throws SQLException {
        return new StatementLine(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                rs.getObject(4, LocalDate.class), rs.getBigDecimal(5), rs.getString(6), rs.getString(7),
                rs.getObject(8, UUID.class), rs.getObject(9, UUID.class), rs.getObject(10, UUID.class),
                rs.getString(11), instant(rs.getTimestamp(12)), instant(rs.getTimestamp(13)));
    }

    public UUID insert(UUID tenantId, UUID id, UUID invoiceId, String method, String provider, BigDecimal amount,
            String status, String reference, UUID statementLineId, UUID by) {
        db.jdbc().sql("""
                        insert into saas.payment (tenant_id, id, invoice_id, method, provider, amount, status,
                               reference, statement_line_id, created_by, paid_at)
                        values (:t, :id, :inv, :m, :p, :a, :s, :ref, :line, :by,
                                case when :s = 'SUCCEEDED' then now() end)""")
                .param("t", tenantId).param("id", id).param("inv", invoiceId).param("m", method).param("p", provider)
                .param("a", amount).param("s", status).param("ref", reference).param("line", statementLineId)
                .param("by", by).update();
        return id;
    }

    public void setCheckout(UUID tenantId, UUID id, String txn, String url) {
        db.jdbc().sql("update saas.payment set provider_txn_id = :txn, checkout_url = :url where tenant_id = :t and id = :id")
                .param("txn", txn).param("url", url).param("t", tenantId).param("id", id).update();
    }

    public Optional<PaymentRow> lockByTxn(String provider, String txn) {
        Optional<UUID[]> key = db.jdbc().sql("""
                        select tenant_id, id from saas.payment where provider = :p and provider_txn_id = :txn for update""")
                .param("p", provider).param("txn", txn)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).optional();
        return key.flatMap(k -> payment(k[0], k[1]));
    }

    public Optional<PaymentRow> payment(UUID tenantId, UUID id) {
        return db.jdbc().sql("select " + P_COLS + " where p.tenant_id = :t and p.id = :id")
                .param("t", tenantId).param("id", id).query(PaymentStore::payment).optional();
    }

    public void setStatus(UUID tenantId, UUID id, String status, String failure) {
        db.jdbc().sql("""
                        update saas.payment set status = :s, failure = :f,
                               paid_at = case when :s = 'SUCCEEDED' then now() end
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("f", failure).param("t", tenantId).param("id", id).update();
    }

    public List<PaymentRow> list(UUID tenantId, String status, int limit) {
        return db.jdbc().sql("select " + P_COLS + " " + """
                         where (cast(:t as uuid) is null or p.tenant_id = :t)
                           and (cast(:s as text) is null or p.status = :s)
                         order by p.created_at desc limit :lim""")
                .param("t", tenantId).param("s", status).param("lim", limit).query(PaymentStore::payment).list();
    }

    public List<PaymentRow> own(int limit) {
        return saas.jdbc().sql("select " + P_COLS + " order by p.created_at desc limit :lim")
                .param("lim", limit).query(PaymentStore::payment).list();
    }

    // ------------------------------------------------------------------------------------------------ statements

    /** Inserts a line; false when the bank reference was imported before. */
    public boolean insertLine(UUID id, String statementRef, String bankRef, LocalDate valueDate, BigDecimal amount,
            String content, UUID by) {
        return db.jdbc().sql("""
                        insert into saas.bank_statement_line (id, statement_ref, bank_txn_ref, value_date, amount,
                               content, created_by)
                        values (:id, :s, :ref, :d, :a, :c, :by) on conflict (bank_txn_ref) do nothing""")
                .param("id", id).param("s", statementRef).param("ref", bankRef).param("d", valueDate)
                .param("a", amount).param("c", content).param("by", by).update() == 1;
    }

    public Optional<StatementLine> lockLine(UUID id) {
        return db.jdbc().sql("select " + L_COLS + " where id = :id for update").param("id", id)
                .query(PaymentStore::line).optional();
    }

    public void matchLine(UUID id, UUID tenantId, UUID invoiceId, UUID paymentId, String note, UUID by) {
        db.jdbc().sql("""
                        update saas.bank_statement_line set status = 'MATCHED', tenant_id = :t, invoice_id = :i,
                               payment_id = :p, note = :note, matched_by = :by, matched_at = now()
                         where id = :id""")
                .param("t", tenantId).param("i", invoiceId).param("p", paymentId).param("note", note)
                .param("by", by).param("id", id).update();
    }

    public void ignoreLine(UUID id, String note, UUID by) {
        db.jdbc().sql("""
                        update saas.bank_statement_line set status = 'IGNORED', note = :note, matched_by = :by,
                               matched_at = now()
                         where id = :id and status = 'UNMATCHED'""")
                .param("note", note).param("by", by).param("id", id).update();
    }

    public List<StatementLine> lines(String status, int limit) {
        return db.jdbc().sql("select " + L_COLS + " " + """
                         where cast(:s as text) is null or status = :s
                         order by value_date desc, created_at desc limit :lim""")
                .param("s", status).param("lim", limit).query(PaymentStore::line).list();
    }
}
