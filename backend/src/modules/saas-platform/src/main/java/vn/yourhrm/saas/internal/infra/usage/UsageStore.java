package vn.yourhrm.saas.internal.infra.usage;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * Usage metering rows ({@code saas.usage_record}, BR-SAAS-013): written by the SaaS runtime under the tenant's RLS,
 * read across tenants by the operator back-office. Frozen rows are immutable (trigger).
 */
@Repository
public class UsageStore {

    public record UsageRow(UUID tenantId, LocalDate usageMonth, LocalDate measuredOn, String metric, String module,
            UUID legalEntityId, BigDecimal quantity, String source, String sourceRef, String detail, boolean frozen) {
    }

    private final SaasDb db;
    private final PlatformDb platform;

    public UsageStore(SaasDb db, PlatformDb platform) {
        this.db = db;
        this.platform = platform;
    }

    /**
     * The billable persons of one legal entity × module measured on a day (snapshot job source): inserted, or the
     * quantity replaced when People re-took the snapshot of that day; a frozen row refuses the change.
     */
    public void upsertBillable(UUID tenantId, LocalDate measuredOn, String module, UUID legalEntityId, long quantity,
            String sourceRef, String detailJson) {
        db.jdbc().sql("""
                        insert into saas.usage_record (tenant_id, usage_month, measured_on, metric_code, module_code,
                               legal_entity_id, quantity, source, source_ref, detail)
                        values (:t, date_trunc('month', cast(:d as date))::date, :d, 'BILLABLE_PERSON', :m, :le, :q,
                                'SNAPSHOT_JOB', :ref, cast(:detail as jsonb))
                        on conflict on constraint usage_record_uq do update
                           set quantity = excluded.quantity, source_ref = excluded.source_ref, detail = excluded.detail
                         where saas.usage_record.quantity is distinct from excluded.quantity
                            or saas.usage_record.detail is distinct from excluded.detail""")
                .param("t", tenantId).param("d", measuredOn).param("m", module).param("le", legalEntityId)
                .param("q", quantity).param("ref", sourceRef).param("detail", detailJson)
                .update();
    }

    /** Every usage row of a tenant in a month (operator back-office). */
    public List<UsageRow> month(UUID tenantId, LocalDate usageMonth) {
        return platform.jdbc().sql("""
                        select tenant_id, usage_month, measured_on, metric_code, module_code, legal_entity_id, quantity,
                               source, source_ref, detail::text, is_frozen
                          from saas.usage_record where tenant_id = :t and usage_month = :m
                         order by metric_code, module_code, legal_entity_id, measured_on""")
                .param("t", tenantId).param("m", usageMonth)
                .query((rs, n) -> new UsageRow(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class),
                        rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5),
                        rs.getObject(6, UUID.class), rs.getBigDecimal(7), rs.getString(8), rs.getString(9),
                        rs.getString(10), rs.getBoolean(11)))
                .list();
    }

    /**
     * A metered value of the bound tenant (BR-SAAS-013, daily metering job): inserted, or replaced when the day is
     * measured again; a frozen (invoiced) row is left as it is.
     */
    public void upsertMetric(UUID tenantId, LocalDate measuredOn, String metric, String module, UUID legalEntityId,
            BigDecimal quantity, String sourceRef, String detailJson) {
        db.jdbc().sql("""
                        insert into saas.usage_record (tenant_id, usage_month, measured_on, metric_code, module_code,
                               legal_entity_id, quantity, source, source_ref, detail)
                        values (:t, date_trunc('month', cast(:d as date))::date, :d, :metric, :m, :le, :q,
                                'SNAPSHOT_JOB', :ref, cast(:detail as jsonb))
                        on conflict on constraint usage_record_uq do update
                           set quantity = excluded.quantity, source_ref = excluded.source_ref, detail = excluded.detail
                         where not saas.usage_record.is_frozen
                           and (saas.usage_record.quantity is distinct from excluded.quantity
                                or saas.usage_record.detail is distinct from excluded.detail)""")
                .param("t", tenantId).param("d", measuredOn).param("metric", metric).param("m", module)
                .param("le", legalEntityId).param("q", quantity).param("ref", sourceRef).param("detail", detailJson)
                .update();
    }

    /** Every usage row of the bound tenant in a month (tenant view, under RLS). */
    public List<UsageRow> ownMonth(LocalDate usageMonth) {
        return db.jdbc().sql("""
                        select tenant_id, usage_month, measured_on, metric_code, module_code, legal_entity_id, quantity,
                               source, source_ref, detail::text, is_frozen
                          from saas.usage_record where usage_month = :m
                         order by metric_code, module_code, legal_entity_id, measured_on""")
                .param("m", usageMonth)
                .query((rs, n) -> new UsageRow(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class),
                        rs.getObject(3, LocalDate.class), rs.getString(4), rs.getString(5),
                        rs.getObject(6, UUID.class), rs.getBigDecimal(7), rs.getString(8), rs.getString(9),
                        rs.getString(10), rs.getBoolean(11)))
                .list();
    }

    /** E-mails of the bound tenant sent (or bounced after sending) on {@code day}, VN time (EMAIL_SENT). */
    public long emailsSent(LocalDate day) {
        return db.jdbc().sql("""
                        select count(*) from saas.mail_message
                         where status in ('SENT', 'BOUNCED')
                           and sent_at >= (cast(:d as date)::timestamp at time zone 'Asia/Ho_Chi_Minh')
                           and sent_at < ((cast(:d as date) + 1)::timestamp at time zone 'Asia/Ho_Chi_Minh')""")
                .param("d", day).query(Long.class).single();
    }

    /** API_CALL: the public API requests the tenant's clients made on {@code day} (429 answers not counted). */
    public long apiCalls(LocalDate day) {
        return db.jdbc().sql("select coalesce(sum(requests), 0) from saas.api_usage where usage_date = :d")
                .param("d", day).query(Long.class).single();
    }

    /**
     * SMS_SENT / ZNS_SENT: the messages of {@code channel} (SMS, ZALO_ZNS) handed to the provider on {@code day}
     * (SENT or DELIVERED; queued, suppressed and failed ones are not billed).
     */
    public long messagesSent(String channel, LocalDate day) {
        return db.jdbc().sql("""
                        select count(*) from saas.message
                         where channel = :c and status in ('SENT', 'DELIVERED')
                           and sent_at >= (cast(:d as date)::timestamp at time zone 'Asia/Ho_Chi_Minh')
                           and sent_at < ((cast(:d as date) + 1)::timestamp at time zone 'Asia/Ho_Chi_Minh')""")
                .param("c", channel).param("d", day).query(Long.class).single();
    }

    /** Tenants the metering job measures: TRIAL, ACTIVE, SUSPENDED (platform pool). */
    public List<UUID> liveTenants() {
        return platform.jdbc().sql("select id from saas.tenant where state in ('TRIAL', 'ACTIVE', 'SUSPENDED') order by id")
                .query(UUID.class).list();
    }

    /** Freezes the open rows of a tenant's months once invoiced (P4; corrections become MANUAL_ADJUSTMENT rows). */
    public int freeze(UUID tenantId, LocalDate fromMonth, LocalDate toMonth, UUID invoiceId) {
        return platform.jdbc().sql("""
                        update saas.usage_record set is_frozen = true, frozen_at = now(), invoice_id = :inv
                         where tenant_id = :t and usage_month between :from and :to and not is_frozen""")
                .param("t", tenantId).param("from", fromMonth).param("to", toMonth).param("inv", invoiceId)
                .update();
    }
}
