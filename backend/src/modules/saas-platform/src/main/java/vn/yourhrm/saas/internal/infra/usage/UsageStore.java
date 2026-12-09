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
}
