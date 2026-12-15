package vn.yourhrm.saas.internal.infra.billing;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.id.Ids;

/** The credit balance ledger {@code saas.billing_credit} (D-dev1-09/14), append-only. */
@Repository
public class CreditStore {

    public record CreditEntry(UUID tenantId, UUID id, String entryType, String source, BigDecimal amount,
            UUID invoiceId, String invoiceNo, UUID paymentId, String note, Instant createdAt) {
    }

    private static final String COLS = """
            c.tenant_id, c.id, c.entry_type, c.source, c.amount, c.invoice_id, i.invoice_no, c.payment_id, c.note,
            c.created_at
              from saas.billing_credit c
              left join saas.invoice i on i.tenant_id = c.tenant_id and i.id = c.invoice_id""";

    private static final String BALANCE = """
            select coalesce(sum(case when entry_type = 'CREDIT' then amount else -amount end), 0)
              from saas.billing_credit where tenant_id = :t""";

    private final PlatformDb db;
    private final SaasDb saas;

    public CreditStore(PlatformDb db, SaasDb saas) {
        this.db = db;
        this.saas = saas;
    }

    public UUID insert(UUID tenantId, UUID billingPartyId, String type, String source, BigDecimal amount,
            UUID invoiceId, UUID paymentId, String note, UUID by) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.billing_credit (tenant_id, id, billing_party_id, entry_type, source, amount,
                               invoice_id, payment_id, note, created_by)
                        values (:t, :id, :bp, :type, :src, :a, :inv, :pay, :note, :by)""")
                .param("t", tenantId).param("id", id).param("bp", billingPartyId).param("type", type)
                .param("src", source).param("a", amount).param("inv", invoiceId).param("pay", paymentId)
                .param("note", note).param("by", by).update();
        return id;
    }

    /** The balance, serialising concurrent allocations of the tenant (advisory lock for the transaction). */
    public BigDecimal lockBalance(UUID tenantId) {
        db.jdbc().sql("select pg_advisory_xact_lock(hashtextextended('saas.billing_credit:' || :t, 0))")
                .param("t", tenantId.toString()).query(Object.class).optional();
        return db.jdbc().sql(BALANCE).param("t", tenantId).query(BigDecimal.class).single();
    }

    public BigDecimal balance(UUID tenantId) {
        return db.jdbc().sql(BALANCE).param("t", tenantId).query(BigDecimal.class).single();
    }

    public List<CreditEntry> entries(UUID tenantId) {
        return db.jdbc().sql("select " + COLS + " where c.tenant_id = :t order by c.created_at desc, c.id desc")
                .param("t", tenantId).query(CreditStore::entry).list();
    }

    /** The bound tenant's ledger (tenant pool, RLS). */
    public List<CreditEntry> own() {
        return saas.jdbc().sql("select " + COLS + " order by c.created_at desc, c.id desc").query(CreditStore::entry)
                .list();
    }

    public BigDecimal ownBalance() {
        return saas.jdbc().sql("""
                        select coalesce(sum(case when entry_type = 'CREDIT' then amount else -amount end), 0)
                          from saas.billing_credit""").query(BigDecimal.class).single();
    }

    private static CreditEntry entry(ResultSet rs, int n) throws SQLException {
        return new CreditEntry(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getBigDecimal(5), rs.getObject(6, UUID.class), rs.getString(7),
                rs.getObject(8, UUID.class), rs.getString(9), rs.getTimestamp(10).toInstant());
    }
}
