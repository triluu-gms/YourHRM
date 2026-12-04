package vn.yourhrm.payroll.internal.infra.payslip;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.payslip_delivery} (US-PAY-096/097): one row per e-mail attempt or print of a payslip, with the
 * Core notification and the encrypted attachment it carried (never the password). Runs inside the caller's Payroll
 * transaction.
 */
@Component
public class PayslipDeliveryStore {

    public record Delivery(UUID id, UUID payslipId, String channel, int attemptNo, String attachmentSha256,
            Instant passwordSetAtUsed, UUID attachmentDocumentId, UUID notificationId, String status, Instant sentAt,
            String errorCode, Instant createdAt, UUID createdBy) {
    }

    public record NewDelivery(UUID payslipId, String channel, String attachmentSha256, Instant passwordSetAtUsed,
            UUID attachmentDocumentId, UUID notificationId, String status, String errorCode) {
    }

    private final PayDb db;

    public PayslipDeliveryStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    /** Records an attempt (its number is the next of the payslip and channel); returns the id. */
    public UUID insert(NewDelivery d) {
        return db.jdbc().sql("""
                        insert into pay.payslip_delivery (tenant_id, payslip_id, channel, attempt_no, attachment_sha256,
                               password_set_at_used, attachment_document_id, notification_id, status, sent_at,
                               error_code, created_by, updated_by)
                        select :t, :p, :c, coalesce(max(attempt_no), 0) + 1, :sha, :pwd, :doc, :n, :s,
                               case when :s in ('QUEUED','PRINTED') then now() end, :err, :by, :by
                          from pay.payslip_delivery where tenant_id = :t and payslip_id = :p and channel = :c
                        returning id""")
                .param("t", tenant()).param("p", d.payslipId()).param("c", d.channel())
                .param("sha", d.attachmentSha256()).param("pwd", PayslipStore.ts(d.passwordSetAtUsed()))
                .param("doc", d.attachmentDocumentId()).param("n", d.notificationId()).param("s", d.status())
                .param("err", d.errorCode()).param("by", TenantContext.current().userAccountId())
                .query(UUID.class).single();
    }

    /** Number of e-mail attempts of the payslip (any channel but PRINT). */
    public int emailAttempts(UUID payslipId) {
        return db.jdbc().sql("""
                        select count(*) from pay.payslip_delivery
                         where tenant_id = :t and payslip_id = :p and channel <> 'PRINT'""")
                .param("t", tenant()).param("p", payslipId).query(Integer.class).single();
    }

    public List<Delivery> ofPayslip(UUID payslipId) {
        return db.jdbc().sql("""
                        select * from pay.payslip_delivery where tenant_id = :t and payslip_id = :p
                         order by created_at, channel, attempt_no""")
                .param("t", tenant()).param("p", payslipId)
                .query((rs, n) -> new Delivery(rs.getObject("id", UUID.class), rs.getObject("payslip_id", UUID.class),
                        rs.getString("channel"), rs.getInt("attempt_no"), rs.getString("attachment_sha256"),
                        instant(rs.getObject("password_set_at_used", OffsetDateTime.class)),
                        rs.getObject("attachment_document_id", UUID.class), rs.getObject("notification_id", UUID.class),
                        rs.getString("status"), instant(rs.getObject("sent_at", OffsetDateTime.class)),
                        rs.getString("error_code"), instant(rs.getObject("created_at", OffsetDateTime.class)),
                        rs.getObject("created_by", UUID.class)))
                .list();
    }

    private static Instant instant(OffsetDateTime t) {
        return t == null ? null : t.toInstant();
    }
}
