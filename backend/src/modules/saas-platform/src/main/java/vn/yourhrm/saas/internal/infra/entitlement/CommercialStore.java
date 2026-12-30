package vn.yourhrm.saas.internal.infra.entitlement;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Subscriptions and entitlements of any tenant, written by the operator back-office ({@code yhrm_platform}, the
 * {@code platform_all} policies of 001_saas.sql). Every write is row-audited under the operator.
 */
@Repository
public class CommercialStore {

    public record Tenant(UUID id, String slug, String name, String state) {
    }

    public record PlanVersion(UUID id, String planCode, int version, String modules, String features, String limits,
            LocalDate validFrom, LocalDate validTo) {
    }

    public record Subscription(UUID id, UUID planVersionId, String planCode, int planVersion, String billingCycle,
            LocalDate startDate, LocalDate endDate, Integer committedSeats, String status) {
    }

    public record Entitlement(UUID id, UUID legalEntityId, String featureKey, boolean enabled, BigDecimal limitValue,
            String source, LocalDate validFrom, LocalDate validTo) {
    }

    /** A module (or add-on) of a subscription, US-SAAS-007; {@code endDate} is the last day included. */
    public record SubscriptionItem(UUID id, UUID subscriptionId, String itemCode, String quantityBasis,
            LocalDate startDate, LocalDate endDate, BigDecimal priceOverrideAmount, String currencyCode,
            Integer committedSeats) {
    }

    private final PlatformDb db;

    public CommercialStore(PlatformDb db) {
        this.db = db;
    }

    public Optional<Tenant> tenant(UUID id) {
        return db.jdbc().sql("select id, slug, name, state from saas.tenant where id = :id")
                .param("id", id)
                .query((rs, n) -> new Tenant(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4)))
                .optional();
    }

    public List<PlanVersion> planVersions() {
        return db.jdbc().sql("""
                        select pv.id, p.code, pv.plan_version, pv.modules::text, pv.features::text, pv.limits::text,
                               pv.valid_from, pv.valid_to
                          from saas.plan_version pv join saas.plan p on p.id = pv.plan_id
                         where p.is_active and pv.status = 'PUBLISHED' order by p.code, pv.plan_version""")
                .query((rs, n) -> new PlanVersion(rs.getObject(1, UUID.class), rs.getString(2), rs.getInt(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getObject(7, LocalDate.class),
                        rs.getObject(8, LocalDate.class)))
                .list();
    }

    public Optional<PlanVersion> planVersion(UUID id) {
        return planVersions().stream().filter(p -> p.id().equals(id)).findFirst();
    }

    public List<Subscription> subscriptions(UUID tenantId, boolean forUpdate) {
        return db.jdbc().sql("""
                        select s.id, s.plan_version_id, p.code, pv.plan_version, s.billing_cycle, s.start_date,
                               s.end_date, s.committed_seats, s.status
                          from saas.subscription s
                          join saas.plan_version pv on pv.id = s.plan_version_id
                          join saas.plan p on p.id = pv.plan_id
                         where s.tenant_id = :t order by s.start_date desc""" + (forUpdate ? " for update of s" : ""))
                .param("t", tenantId)
                .query((rs, n) -> new Subscription(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getInt(4), rs.getString(5), rs.getObject(6, LocalDate.class),
                        rs.getObject(7, LocalDate.class), (Integer) rs.getObject(8), rs.getString(9)))
                .list();
    }

    public UUID insertSubscription(UUID tenantId, UUID planVersionId, String cycle, LocalDate start, LocalDate end,
            Integer seats, String status, UUID by) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.subscription (tenant_id, id, plan_version_id, billing_cycle, start_date,
                               end_date, committed_seats, status, created_by)
                        values (:t, :id, :pv, :c, :s, :e, :seats, :st, :by)""")
                .param("t", tenantId).param("id", id).param("pv", planVersionId).param("c", cycle)
                .param("s", start).param("e", end).param("seats", seats).param("st", status).param("by", by)
                .update();
        return id;
    }

    /** Ends a running subscription on {@code lastDay} (inclusive), or cancels one that has not started yet. */
    public void endSubscription(UUID tenantId, UUID id, LocalDate lastDay, boolean cancel, UUID by) {
        db.jdbc().sql("""
                        update saas.subscription
                           set end_date = :e, status = case when :cancel then 'CANCELLED' else status end,
                               updated_by = :by
                         where tenant_id = :t and id = :id""")
                .param("e", lastDay).param("cancel", cancel).param("by", by).param("t", tenantId).param("id", id)
                .update();
    }

    public List<Entitlement> entitlements(UUID tenantId) {
        return db.jdbc().sql("""
                        select id, legal_entity_id, feature_key, is_enabled, limit_value, source, valid_from, valid_to
                          from saas.entitlement where tenant_id = :t
                         order by feature_key, legal_entity_id nulls first, valid_from""")
                .param("t", tenantId)
                .query((rs, n) -> new Entitlement(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getBoolean(4), rs.getBigDecimal(5), rs.getString(6),
                        rs.getObject(7, LocalDate.class), rs.getObject(8, LocalDate.class)))
                .list();
    }

    public UUID insertEntitlement(UUID tenantId, Entitlement e, UUID by) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.entitlement (tenant_id, id, legal_entity_id, feature_key, is_enabled,
                               limit_value, source, valid_from, valid_to, created_by)
                        values (:t, :id, :le, :k, :on, :lim, :src, :from, :to, :by)""")
                .param("t", tenantId).param("id", id).param("le", e.legalEntityId()).param("k", e.featureKey())
                .param("on", e.enabled()).param("lim", e.limitValue()).param("src", e.source())
                .param("from", e.validFrom()).param("to", e.validTo()).param("by", by)
                .update();
        return id;
    }

    /** Sets the end (exclusive) of an entitlement. */
    public int endEntitlement(UUID tenantId, UUID id, LocalDate validTo) {
        return db.jdbc().sql("update saas.entitlement set valid_to = :to where tenant_id = :t and id = :id")
                .param("to", validTo).param("t", tenantId).param("id", id).update();
    }

    public boolean isBaseline(String featureKey, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select exists (select 1 from saas.baseline_capability
                                        where feature_key = :k
                                          and daterange(valid_from, valid_to, '[)') && daterange(:from, :to, '[)'))""")
                .param("k", featureKey).param("from", from).param("to", to).query(Boolean.class).single();
    }

    public List<SubscriptionItem> items(UUID tenantId) {
        return db.jdbc().sql("""
                        select id, subscription_id, item_code, quantity_basis, start_date, end_date,
                               price_override_amount, currency_code, committed_seats
                          from saas.subscription_item where tenant_id = :t
                         order by item_code, start_date""")
                .param("t", tenantId)
                .query((rs, n) -> new SubscriptionItem(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getObject(5, LocalDate.class),
                        rs.getObject(6, LocalDate.class), rs.getBigDecimal(7), rs.getString(8).strip(),
                        (Integer) rs.getObject(9)))
                .list();
    }

    public UUID insertItem(UUID tenantId, SubscriptionItem item, UUID by) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.subscription_item (tenant_id, id, subscription_id, item_code, quantity_basis,
                               start_date, end_date, price_override_amount, currency_code, committed_seats, created_by)
                        values (:t, :id, :s, :code, :basis, :from, :to, :price, :cur, :seats, :by)""")
                .param("t", tenantId).param("id", id).param("s", item.subscriptionId()).param("code", item.itemCode())
                .param("basis", item.quantityBasis()).param("from", item.startDate()).param("to", item.endDate())
                .param("price", item.priceOverrideAmount()).param("cur", item.currencyCode())
                .param("seats", item.committedSeats()).param("by", by)
                .update();
        return id;
    }

    /** Sets the last day (inclusive) of a module item. */
    public int endItem(UUID tenantId, UUID id, LocalDate lastDay) {
        return db.jdbc().sql("update saas.subscription_item set end_date = :e where tenant_id = :t and id = :id")
                .param("e", lastDay).param("t", tenantId).param("id", id).update();
    }

    /** The price book of a subscription (BR-SAAS-010); null = the default book. */
    public UUID priceBookOf(UUID tenantId, UUID subscriptionId) {
        return db.jdbc().sql("select price_book_id from saas.subscription where tenant_id = :t and id = :id")
                .param("t", tenantId).param("id", subscriptionId).query(UUID.class).optional().orElse(null);
    }

    public void setPriceBook(UUID tenantId, UUID subscriptionId, UUID priceBookId) {
        db.jdbc().sql("update saas.subscription set price_book_id = :b where tenant_id = :t and id = :id")
                .param("b", priceBookId).param("t", tenantId).param("id", subscriptionId).update();
    }
}
