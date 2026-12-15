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
import vn.yourhrm.shared.common.id.Ids;

/**
 * Subscription invoices ({@code saas.invoice}, {@code saas.invoice_line}, BR-SAAS-014/015) and the tenant billing
 * profile: written by the operator back-office and the billing jobs ({@code yhrm_platform}), read by the Tenant Owner
 * under RLS ({@code yhrm_app_saas}). An issued invoice is immutable (trigger of migration {@code V202612301000}).
 */
@Repository
public class InvoiceStore {

    public record InvoiceRow(UUID tenantId, UUID id, String invoiceNo, String kind, UUID adjustsInvoiceId,
            UUID replacesInvoiceId, UUID subscriptionId, UUID billingPartyId, String billingCycle, LocalDate issueDate,
            LocalDate periodFrom, LocalDate periodTo, BigDecimal subtotal, BigDecimal vat, BigDecimal total,
            String currency, String status, String buyerTaxCode, String buyerName, String buyerAddress,
            String buyerEmail, String vatCategory, LocalDate dueDate, String paymentRef, BigDecimal paidAmount,
            BigDecimal adjustedAmount, Instant paidAt, String reason, Instant issuedAt, String einvoiceStatus,
            String einvoiceProvider, String einvoiceSeries, String einvoiceNo, String einvoiceCode, String lookupCode,
            String einvoiceError, String warnings, Instant createdAt) {

        /** What is still owed: total + adjustments − paid (negative = credit). */
        public BigDecimal balance() {
            return total.add(adjustedAmount).subtract(paidAmount);
        }
    }

    public record LineRow(int lineNo, String itemCode, String description, BigDecimal quantity, BigDecimal unitPrice,
            BigDecimal amount, BigDecimal vatRate, String vatCategory, BigDecimal vatAmount, String serviceMonth) {
    }

    /** A new invoice; amounts in VND. */
    public record NewInvoice(UUID tenantId, String invoiceNo, String kind, UUID adjustsInvoiceId,
            UUID replacesInvoiceId, UUID subscriptionId, UUID billingPartyId, String billingCycle, LocalDate issueDate,
            LocalDate periodFrom, LocalDate periodTo, BigDecimal subtotal, BigDecimal vat, BigDecimal total,
            String buyerTaxCode, String buyerName, String buyerAddress, String buyerEmail, String vatCategory,
            String reason, String warningsJson, UUID by) {
    }

    public record Profile(Integer paymentTermsDays, String dunningSteps, Instant dunningSuspendedAt) {
    }

    private static final String COLS = """
            i.tenant_id, i.id, i.invoice_no, i.kind, i.adjusts_invoice_id, i.replaces_invoice_id, i.subscription_id,
            i.billing_party_id, i.billing_cycle, i.issue_date, i.period_from, i.period_to, i.subtotal_amount,
            i.vat_amount, i.total_amount, i.currency_code, i.status, i.buyer_tax_code, i.buyer_name, i.buyer_address,
            i.buyer_email, i.vat_category, i.due_date, i.payment_ref, i.paid_amount, i.adjusted_amount, i.paid_at,
            i.reason, i.issued_at, i.einvoice_status, i.einvoice_provider, i.einvoice_series, i.einvoice_no,
            i.einvoice_code, i.lookup_code, i.einvoice_error, i.warnings::text, i.created_at""";

    private static final String LINE_COLS = """
            line_no, item_code, description, quantity, unit_price_amount, line_amount, vat_rate, vat_category,
            vat_amount, service_month""";

    private final PlatformDb db;
    private final SaasDb saas;

    public InvoiceStore(PlatformDb db, SaasDb saas) {
        this.db = db;
        this.saas = saas;
    }

    private static InvoiceRow row(ResultSet rs, int n) throws SQLException {
        return new InvoiceRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class), rs.getObject(7, UUID.class),
                rs.getObject(8, UUID.class), rs.getString(9), rs.getObject(10, LocalDate.class),
                rs.getObject(11, LocalDate.class), rs.getObject(12, LocalDate.class), rs.getBigDecimal(13),
                rs.getBigDecimal(14), rs.getBigDecimal(15), rs.getString(16).strip(), rs.getString(17),
                rs.getString(18), rs.getString(19), rs.getString(20), rs.getString(21), rs.getString(22),
                rs.getObject(23, LocalDate.class), rs.getString(24), rs.getBigDecimal(25), rs.getBigDecimal(26),
                instant(rs.getTimestamp(27)), rs.getString(28), instant(rs.getTimestamp(29)), rs.getString(30),
                rs.getString(31), rs.getString(32), rs.getString(33), rs.getString(34), rs.getString(35),
                rs.getString(36), rs.getString(37), instant(rs.getTimestamp(38)));
    }

    private static LineRow line(ResultSet rs, int n) throws SQLException {
        return new LineRow(rs.getInt(1), rs.getString(2), rs.getString(3), rs.getBigDecimal(4), rs.getBigDecimal(5),
                rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getString(8), rs.getBigDecimal(9), rs.getString(10));
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    // ------------------------------------------------------------------------------------------------ platform

    public String nextInvoiceNo(LocalDate periodFrom) {
        long n = db.jdbc().sql("select nextval('saas.invoice_no_seq')").query(Long.class).single();
        return String.format("YHRM-%04d%02d-%06d", periodFrom.getYear(), periodFrom.getMonthValue(), n);
    }

    public UUID insert(NewInvoice in) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.invoice (tenant_id, id, invoice_no, kind, adjusts_invoice_id,
                               replaces_invoice_id, subscription_id, billing_party_id, billing_cycle, issue_date,
                               period_from, period_to, subtotal_amount, vat_amount, total_amount, status,
                               buyer_tax_code, buyer_name, buyer_address, buyer_email, vat_category, reason, warnings,
                               created_by)
                        values (:t, :id, :no, :kind, :adj, :rep, :sub, :bp, :cycle, :issue, :from, :to, :sub_amt,
                                :vat, :total, 'DRAFT', :tax, :name, :addr, :email, :vc, :reason,
                                cast(:warn as jsonb), :by)""")
                .param("t", in.tenantId()).param("id", id).param("no", in.invoiceNo()).param("kind", in.kind())
                .param("adj", in.adjustsInvoiceId()).param("rep", in.replacesInvoiceId())
                .param("sub", in.subscriptionId()).param("bp", in.billingPartyId()).param("cycle", in.billingCycle())
                .param("issue", in.issueDate()).param("from", in.periodFrom()).param("to", in.periodTo())
                .param("sub_amt", in.subtotal()).param("vat", in.vat()).param("total", in.total())
                .param("tax", in.buyerTaxCode()).param("name", in.buyerName()).param("addr", in.buyerAddress())
                .param("email", in.buyerEmail()).param("vc", in.vatCategory()).param("reason", in.reason())
                .param("warn", in.warningsJson() == null ? "[]" : in.warningsJson()).param("by", in.by())
                .update();
        return id;
    }

    public void insertLine(UUID tenantId, UUID invoiceId, LineRow l) {
        db.jdbc().sql("""
                        insert into saas.invoice_line (tenant_id, invoice_id, line_no, item_code, description, quantity,
                               unit_price_amount, line_amount, vat_rate, vat_category, vat_amount, service_month)
                        values (:t, :inv, :no, :item, :desc, :q, :price, :amt, :rate, :vc, :vat, :month)""")
                .param("t", tenantId).param("inv", invoiceId).param("no", l.lineNo()).param("item", l.itemCode())
                .param("desc", l.description()).param("q", l.quantity()).param("price", l.unitPrice())
                .param("amt", l.amount()).param("rate", l.vatRate()).param("vc", l.vatCategory())
                .param("vat", l.vatAmount()).param("month", l.serviceMonth())
                .update();
    }

    public void deleteDraft(UUID tenantId, UUID invoiceId) {
        db.jdbc().sql("delete from saas.invoice_line where tenant_id = :t and invoice_id = :id")
                .param("t", tenantId).param("id", invoiceId).update();
        db.jdbc().sql("delete from saas.invoice where tenant_id = :t and id = :id and status = 'DRAFT'")
                .param("t", tenantId).param("id", invoiceId).update();
    }

    public Optional<InvoiceRow> invoice(UUID tenantId, UUID id) {
        return db.jdbc().sql("select " + COLS + " from saas.invoice i where i.tenant_id = :t and i.id = :id")
                .param("t", tenantId).param("id", id).query(InvoiceStore::row).optional();
    }

    public Optional<InvoiceRow> lock(UUID tenantId, UUID id) {
        return db.jdbc().sql("select " + COLS + " from saas.invoice i where i.tenant_id = :t and i.id = :id for update")
                .param("t", tenantId).param("id", id).query(InvoiceStore::row).optional();
    }

    public Optional<InvoiceRow> byPaymentRef(String ref) {
        return db.jdbc().sql("select " + COLS + " from saas.invoice i where i.payment_ref = :ref for update")
                .param("ref", ref).query(InvoiceStore::row).optional();
    }

    /** The ORIGINAL (not cancelled) invoice of a tenant's period, if any. */
    public Optional<InvoiceRow> original(UUID tenantId, LocalDate periodFrom) {
        return db.jdbc().sql("select " + COLS + " " + """
                         from saas.invoice i
                        where i.tenant_id = :t and i.period_from = :from and i.kind = 'ORIGINAL'
                          and i.status <> 'CANCELLED' for update""")
                .param("t", tenantId).param("from", periodFrom).query(InvoiceStore::row).optional();
    }

    public List<LineRow> lines(UUID tenantId, UUID invoiceId) {
        return db.jdbc().sql("select " + LINE_COLS
                        + " from saas.invoice_line where tenant_id = :t and invoice_id = :id order by line_no")
                .param("t", tenantId).param("id", invoiceId).query(InvoiceStore::line).list();
    }

    /** Invoices of every tenant (or one), newest first. */
    public List<InvoiceRow> list(UUID tenantId, String status, int limit) {
        return db.jdbc().sql("select " + COLS + " " + """
                         from saas.invoice i
                        where (cast(:t as uuid) is null or i.tenant_id = :t)
                          and (cast(:s as text) is null or i.status = :s)
                        order by i.period_from desc, i.created_at desc limit :lim""")
                .param("t", tenantId).param("s", status).param("lim", limit).query(InvoiceStore::row).list();
    }

    /** Issued invoices still owing money (dunning, BR-SAAS-017). */
    public List<InvoiceRow> unpaid(UUID tenantId) {
        return db.jdbc().sql("select " + COLS + " " + """
                         from saas.invoice i
                        where i.tenant_id = :t and i.status in ('ISSUED', 'SENT') and i.due_date is not null
                          and i.total_amount + i.adjusted_amount - i.paid_amount > 0
                        order by i.due_date""")
                .param("t", tenantId).query(InvoiceStore::row).list();
    }

    /** Tenants with an issued invoice past its due date on {@code day}. */
    public List<UUID> tenantsOverdue(LocalDate day) {
        return db.jdbc().sql("""
                        select distinct tenant_id from saas.invoice
                         where status in ('ISSUED', 'SENT') and due_date < :d
                           and total_amount + adjusted_amount - paid_amount > 0""")
                .param("d", day).query(UUID.class).list();
    }

    public void markIssued(UUID tenantId, UUID id, LocalDate issueDate, LocalDate dueDate, String paymentRef,
            String provider, String series, String number, String code, String lookup, UUID by) {
        db.jdbc().sql("""
                        update saas.invoice
                           set status = 'ISSUED', issue_date = :issue, due_date = :due, payment_ref = :ref,
                               issued_at = now(), issued_by = :by, einvoice_status = 'ISSUED',
                               einvoice_provider = :p, einvoice_series = :s, einvoice_no = :no, einvoice_code = :code,
                               lookup_code = :lookup, einvoice_issued_at = now(), einvoice_error = null,
                               updated_by = :by
                         where tenant_id = :t and id = :id and status = 'DRAFT'""")
                .param("issue", issueDate).param("due", dueDate).param("ref", paymentRef).param("by", by)
                .param("p", provider).param("s", series).param("no", number).param("code", code)
                .param("lookup", lookup).param("t", tenantId).param("id", id)
                .update();
    }

    /** Approved: the dispatcher calls the provider (D-dev1-10). */
    public void markPending(UUID tenantId, UUID id, String provider) {
        db.jdbc().sql("""
                        update saas.invoice set einvoice_status = 'PENDING', einvoice_provider = :p, einvoice_error = null,
                               einvoice_attempts = 0, einvoice_next_attempt_at = now()
                         where tenant_id = :t and id = :id and status = 'DRAFT'""")
                .param("p", provider).param("t", tenantId).param("id", id).update();
    }

    public void attemptFailed(UUID tenantId, UUID id, String error, java.time.Instant next) {
        db.jdbc().sql("""
                        update saas.invoice set einvoice_attempts = einvoice_attempts + 1, einvoice_error = :e,
                               einvoice_next_attempt_at = :n
                         where tenant_id = :t and id = :id and status = 'DRAFT' and einvoice_status = 'PENDING'""")
                .param("e", error).param("n", java.sql.Timestamp.from(next)).param("t", tenantId).param("id", id)
                .update();
    }

    public int attempts(UUID tenantId, UUID id) {
        return db.jdbc().sql("select einvoice_attempts from saas.invoice where tenant_id = :t and id = :id")
                .param("t", tenantId).param("id", id).query(Integer.class).single();
    }

    /** {tenant, invoice} pairs of pending issues due on {@code now}, all tenants (platform pool). */
    public List<UUID[]> pendingDue(java.time.Instant now, int limit) {
        return db.jdbc().sql("""
                        select tenant_id, id from saas.invoice
                         where einvoice_status = 'PENDING' and status = 'DRAFT' and einvoice_next_attempt_at <= :now
                         order by einvoice_next_attempt_at limit :lim""")
                .param("now", java.sql.Timestamp.from(now)).param("lim", limit)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).list();
    }

    public void markEinvoiceFailed(UUID tenantId, UUID id, String provider, String error) {
        db.jdbc().sql("""
                        update saas.invoice set einvoice_status = 'FAILED', einvoice_provider = :p, einvoice_error = :e,
                               einvoice_next_attempt_at = null
                         where tenant_id = :t and id = :id and status = 'DRAFT'""")
                .param("p", provider).param("e", error).param("t", tenantId).param("id", id).update();
    }

    public void setStatus(UUID tenantId, UUID id, String status) {
        db.jdbc().sql("update saas.invoice set status = :s, paid_at = case when :s = 'PAID' then now() else null end"
                        + " where tenant_id = :t and id = :id")
                .param("s", status).param("t", tenantId).param("id", id).update();
    }

    public void addAdjustment(UUID tenantId, UUID id, BigDecimal amount) {
        db.jdbc().sql("update saas.invoice set adjusted_amount = adjusted_amount + :a where tenant_id = :t and id = :id")
                .param("a", amount).param("t", tenantId).param("id", id).update();
    }

    public void addPaid(UUID tenantId, UUID id, BigDecimal amount) {
        db.jdbc().sql("update saas.invoice set paid_amount = paid_amount + :a where tenant_id = :t and id = :id")
                .param("a", amount).param("t", tenantId).param("id", id).update();
    }

    public Optional<Profile> profile(UUID tenantId) {
        return db.jdbc().sql("""
                        select payment_terms_days, dunning_steps::text, dunning_suspended_at
                          from saas.tenant_billing_profile where tenant_id = :t""")
                .param("t", tenantId)
                .query((rs, n) -> new Profile((Integer) rs.getObject(1), rs.getString(2),
                        instant(rs.getTimestamp(3))))
                .optional();
    }

    public void upsertProfile(UUID tenantId, Integer terms, String dunningStepsJson, UUID by) {
        db.jdbc().sql("""
                        insert into saas.tenant_billing_profile (tenant_id, payment_terms_days, dunning_steps, updated_by)
                        values (:t, :terms, cast(:steps as jsonb), :by)
                        on conflict (tenant_id) do update
                           set payment_terms_days = excluded.payment_terms_days,
                               dunning_steps = excluded.dunning_steps, updated_at = now(), updated_by = excluded.updated_by""")
                .param("t", tenantId).param("terms", terms).param("steps", dunningStepsJson).param("by", by)
                .update();
    }

    public void setDunningSuspended(UUID tenantId, boolean suspended) {
        db.jdbc().sql("""
                        insert into saas.tenant_billing_profile (tenant_id, dunning_suspended_at)
                        values (:t, case when :s then now() end)
                        on conflict (tenant_id) do update
                           set dunning_suspended_at = case when :s then now() end, updated_at = now()""")
                .param("t", tenantId).param("s", suspended).update();
    }

    /** Tenants with a subscription (not a trial, not cancelled) running at some point in {@code from..to}. */
    public List<UUID> billableTenants(LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select distinct s.tenant_id from saas.subscription s join saas.tenant t on t.id = s.tenant_id
                         where s.status not in ('TRIAL', 'CANCELLED') and s.start_date <= :to
                           and (s.end_date is null or s.end_date >= :from)
                           and t.state in ('ACTIVE', 'SUSPENDED', 'TERMINATING')""")
                .param("from", from).param("to", to).query(UUID.class).list();
    }

    // ------------------------------------------------------------------------------------------------ tenant (RLS)

    public List<InvoiceRow> own(int limit) {
        return saas.jdbc().sql("select " + COLS + " " + """
                         from saas.invoice i where i.status <> 'DRAFT' and i.status <> 'CANCELLED'
                        order by i.period_from desc, i.created_at desc limit :lim""")
                .param("lim", limit).query(InvoiceStore::row).list();
    }

    public Optional<InvoiceRow> ownInvoice(UUID id) {
        return saas.jdbc().sql("select " + COLS + " from saas.invoice i where i.id = :id and i.status <> 'DRAFT'")
                .param("id", id).query(InvoiceStore::row).optional();
    }

    public List<LineRow> ownLines(UUID invoiceId) {
        return saas.jdbc().sql("select " + LINE_COLS + " from saas.invoice_line where invoice_id = :id order by line_no")
                .param("id", invoiceId).query(InvoiceStore::line).list();
    }
}
