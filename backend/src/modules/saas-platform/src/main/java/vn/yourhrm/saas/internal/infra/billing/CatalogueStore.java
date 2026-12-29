package vn.yourhrm.saas.internal.infra.billing;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.domain.billing.Pricing.Tier;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.shared.common.id.Ids;

/**
 * The commercial catalogue (BR-SAAS-006/010): plans and their versions, price books with entries and tiers, promotion
 * codes and their redemptions. Platform tables, written by the operator back-office ({@code yhrm_platform}); the
 * published rows are immutable (triggers of migration {@code V202612300900}).
 */
@Repository
public class CatalogueStore {

    public record Plan(UUID id, String code, String nameVi, String nameEn, String description, boolean active) {
    }

    public record PlanVersionRow(UUID id, UUID planId, String planCode, int version, String status, String modules,
            String features, String limits, String supportLevel, String notes, LocalDate validFrom, LocalDate validTo,
            java.time.Instant publishedAt, UUID publishedBy, long subscriptions) {
    }

    public record PriceBook(UUID id, String code, String name, String currency, String vatCategory, BigDecimal vatRate,
            BigDecimal quarterlyDiscountRate, BigDecimal annualDiscountRate, boolean isDefault, String status,
            LocalDate validFrom, LocalDate validTo, java.time.Instant publishedAt) {
    }

    public record Entry(UUID id, UUID priceBookId, String itemCode, String planCode, String pricingModel,
            BigDecimal unitPrice, BigDecimal minimumMonthly, List<Tier> tiers) {
    }

    public record PromoCode(UUID id, String code, String description, String discountType, BigDecimal discountValue,
            List<String> appliesTo, Integer durationMonths, Integer maxRedemptions, LocalDate validFrom,
            LocalDate validTo, boolean active, long redemptions, boolean stackable) {
    }

    public record Redemption(UUID tenantId, UUID id, UUID promoCodeId, String code, UUID subscriptionId,
            LocalDate validFrom, LocalDate validTo, String discountType, BigDecimal discountValue,
            List<String> appliesTo, boolean stackable) {
    }

    private final PlatformDb db;

    public CatalogueStore(PlatformDb db) {
        this.db = db;
    }

    // ------------------------------------------------------------------------------------------------ plans

    public List<Plan> plans() {
        return db.jdbc().sql("select id, code, name_vi, name_en, description, is_active from saas.plan order by code")
                .query((rs, n) -> new Plan(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getBoolean(6)))
                .list();
    }

    public Optional<Plan> plan(UUID id) {
        return plans().stream().filter(p -> p.id().equals(id)).findFirst();
    }

    public UUID insertPlan(String code, String nameVi, String nameEn, String description) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.plan (id, code, name_vi, name_en, description)
                        values (:id, :c, :vi, :en, :d)""")
                .param("id", id).param("c", code).param("vi", nameVi).param("en", nameEn).param("d", description)
                .update();
        return id;
    }

    public void updatePlan(UUID id, String nameVi, String nameEn, String description, boolean active) {
        db.jdbc().sql("""
                        update saas.plan set name_vi = :vi, name_en = :en, description = :d, is_active = :a
                         where id = :id""")
                .param("id", id).param("vi", nameVi).param("en", nameEn).param("d", description).param("a", active)
                .update();
    }

    private static final String VERSION_SELECT = """
            select pv.id, pv.plan_id, p.code, pv.plan_version, pv.status, pv.modules::text, pv.features::text,
                   pv.limits::text, pv.support_level, pv.notes, pv.valid_from, pv.valid_to, pv.published_at,
                   pv.published_by,
                   (select count(*) from saas.subscription s where s.plan_version_id = pv.id
                       and s.status in ('TRIAL', 'ACTIVE', 'PAST_DUE'))
              from saas.plan_version pv join saas.plan p on p.id = pv.plan_id""";

    private static PlanVersionRow version(ResultSet rs) throws SQLException {
        return new PlanVersionRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getInt(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9),
                rs.getString(10), rs.getObject(11, LocalDate.class), rs.getObject(12, LocalDate.class),
                rs.getTimestamp(13) == null ? null : rs.getTimestamp(13).toInstant(), rs.getObject(14, UUID.class),
                rs.getLong(15));
    }

    public List<PlanVersionRow> versions(UUID planId) {
        return db.jdbc().sql(VERSION_SELECT + " where pv.plan_id = :p order by pv.plan_version")
                .param("p", planId).query((rs, n) -> version(rs)).list();
    }

    public Optional<PlanVersionRow> version(UUID versionId) {
        return db.jdbc().sql(VERSION_SELECT + " where pv.id = :id").param("id", versionId)
                .query((rs, n) -> version(rs)).optional();
    }

    public Optional<PlanVersionRow> lockVersion(UUID versionId) {
        db.jdbc().sql("select 1 from saas.plan_version where id = :id for update").param("id", versionId)
                .query(Integer.class).optional();
        return version(versionId);
    }

    public UUID insertVersion(UUID planId, int version, String modules, String features, String limits,
            String supportLevel, String notes, LocalDate validFrom, UUID by) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.plan_version (id, plan_id, plan_version, status, modules, features, limits,
                               support_level, notes, valid_from, created_by)
                        values (:id, :p, :v, 'DRAFT', cast(:m as jsonb), cast(:f as jsonb), cast(:l as jsonb), :s, :n,
                                :from, :by)""")
                .param("id", id).param("p", planId).param("v", version).param("m", modules).param("f", features)
                .param("l", limits).param("s", supportLevel).param("n", notes).param("from", validFrom)
                .param("by", by)
                .update();
        return id;
    }

    public void updateDraft(UUID id, String modules, String features, String limits, String supportLevel,
            String notes, LocalDate validFrom) {
        db.jdbc().sql("""
                        update saas.plan_version
                           set modules = cast(:m as jsonb), features = cast(:f as jsonb), limits = cast(:l as jsonb),
                               support_level = :s, notes = :n, valid_from = :from
                         where id = :id and status = 'DRAFT'""")
                .param("id", id).param("m", modules).param("f", features).param("l", limits)
                .param("s", supportLevel).param("n", notes).param("from", validFrom)
                .update();
    }

    public void deleteDraft(UUID id) {
        db.jdbc().sql("delete from saas.plan_version where id = :id and status = 'DRAFT'").param("id", id).update();
    }

    public int maxVersion(UUID planId) {
        return db.jdbc().sql("select coalesce(max(plan_version), 0) from saas.plan_version where plan_id = :p")
                .param("p", planId).query(Integer.class).single();
    }

    public void publishVersion(UUID id, UUID by) {
        db.jdbc().sql("""
                        update saas.plan_version set status = 'PUBLISHED', published_at = now(), published_by = :by
                         where id = :id""")
                .param("id", id).param("by", by).update();
    }

    /** Ends the sale of the plan's other published versions from {@code from} (exclusive end). */
    public int endSaleOfOthers(UUID planId, UUID keep, LocalDate from) {
        return db.jdbc().sql("""
                        update saas.plan_version set valid_to = :from
                         where plan_id = :p and id <> :keep and status = 'PUBLISHED'
                           and valid_from < :from and (valid_to is null or valid_to > :from)""")
                .param("p", planId).param("keep", keep).param("from", from).update();
    }

    public void retireVersion(UUID id, LocalDate validTo) {
        db.jdbc().sql("""
                        update saas.plan_version set status = 'RETIRED',
                               valid_to = case when valid_to is null or valid_to > :to then :to else valid_to end
                         where id = :id""")
                .param("id", id).param("to", validTo).update();
    }

    /** Tenants whose running subscription is on the version (migration candidates). */
    public List<UUID> tenantsOn(UUID versionId) {
        return db.jdbc().sql("""
                        select distinct tenant_id from saas.subscription
                         where plan_version_id = :v and status in ('TRIAL', 'ACTIVE', 'PAST_DUE')""")
                .param("v", versionId).query(UUID.class).list();
    }

    // ------------------------------------------------------------------------------------------------ price books

    private static final String BOOK_SELECT = """
            select id, code, name, currency_code, vat_category, vat_rate, quarterly_discount_rate,
                   annual_discount_rate, is_default, status, valid_from, valid_to, published_at
              from saas.price_book""";

    private static PriceBook book(ResultSet rs) throws SQLException {
        return new PriceBook(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4).strip(),
                rs.getString(5), rs.getBigDecimal(6), rs.getBigDecimal(7), rs.getBigDecimal(8), rs.getBoolean(9),
                rs.getString(10), rs.getObject(11, LocalDate.class), rs.getObject(12, LocalDate.class),
                rs.getTimestamp(13) == null ? null : rs.getTimestamp(13).toInstant());
    }

    public List<PriceBook> books() {
        return db.jdbc().sql(BOOK_SELECT + " order by valid_from desc, code").query((rs, n) -> book(rs)).list();
    }

    public Optional<PriceBook> book(UUID id) {
        return db.jdbc().sql(BOOK_SELECT + " where id = :id").param("id", id).query((rs, n) -> book(rs)).optional();
    }

    /** The default published book on {@code day}. */
    public Optional<PriceBook> defaultBook(LocalDate day) {
        return db.jdbc().sql(BOOK_SELECT + " " + """
                         where is_default and status = 'PUBLISHED' and valid_from <= :d
                           and (valid_to is null or valid_to > :d)""")
                .param("d", day).query((rs, n) -> book(rs)).optional();
    }

    public UUID insertBook(PriceBook b, UUID by) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.price_book (id, code, name, currency_code, vat_category, vat_rate,
                               quarterly_discount_rate, annual_discount_rate, is_default, valid_from, valid_to,
                               created_by)
                        values (:id, :code, :name, 'VND', :vc, :vr, :qd, :ad, :def, :from, :to, :by)""")
                .param("id", id).param("code", b.code()).param("name", b.name()).param("vc", b.vatCategory())
                .param("vr", b.vatRate()).param("qd", b.quarterlyDiscountRate()).param("ad", b.annualDiscountRate())
                .param("def", b.isDefault()).param("from", b.validFrom()).param("to", b.validTo()).param("by", by)
                .update();
        return id;
    }

    public void updateDraftBook(UUID id, PriceBook b) {
        db.jdbc().sql("""
                        update saas.price_book set name = :name, vat_category = :vc, vat_rate = :vr,
                               quarterly_discount_rate = :qd, annual_discount_rate = :ad, is_default = :def,
                               valid_from = :from, valid_to = :to
                         where id = :id and status = 'DRAFT'""")
                .param("id", id).param("name", b.name()).param("vc", b.vatCategory()).param("vr", b.vatRate())
                .param("qd", b.quarterlyDiscountRate()).param("ad", b.annualDiscountRate())
                .param("def", b.isDefault()).param("from", b.validFrom()).param("to", b.validTo())
                .update();
    }

    public void publishBook(UUID id, UUID by) {
        db.jdbc().sql("""
                        update saas.price_book set status = 'PUBLISHED', published_at = now(), published_by = :by
                         where id = :id""")
                .param("id", id).param("by", by).update();
    }

    /** Ends the other default books from {@code from} so the new default takes over. */
    public void endOtherDefaults(UUID keep, LocalDate from) {
        db.jdbc().sql("""
                        update saas.price_book set valid_to = :from
                         where id <> :keep and is_default and status = 'PUBLISHED' and valid_from < :from
                           and (valid_to is null or valid_to > :from)""")
                .param("keep", keep).param("from", from).update();
    }

    public void retireBook(UUID id, LocalDate validTo) {
        db.jdbc().sql("""
                        update saas.price_book set status = 'RETIRED',
                               valid_to = case when valid_to is null or valid_to > :to then :to else valid_to end
                         where id = :id""")
                .param("id", id).param("to", validTo).update();
    }

    public List<Entry> entries(UUID bookId) {
        List<Entry> base = db.jdbc().sql("""
                        select id, price_book_id, item_code, plan_code, pricing_model, unit_price_amount,
                               minimum_monthly_amount
                          from saas.price_book_entry where price_book_id = :b order by item_code, plan_code nulls first""")
                .param("b", bookId)
                .query((rs, n) -> new Entry(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getBigDecimal(6), rs.getBigDecimal(7), List.of()))
                .list();
        if (base.isEmpty()) {
            return base;
        }
        record TierRow(UUID entry, Tier tier) {
        }
        List<TierRow> tiers = db.jdbc().sql("""
                        select t.entry_id, t.from_quantity, t.to_quantity, t.unit_price_amount
                          from saas.price_tier t join saas.price_book_entry e on e.id = t.entry_id
                         where e.price_book_id = :b order by t.entry_id, t.from_quantity""")
                .param("b", bookId)
                .query((rs, n) -> new TierRow(rs.getObject(1, UUID.class), new Tier(rs.getInt(2),
                        (Integer) rs.getObject(3), rs.getBigDecimal(4))))
                .list();
        List<Entry> out = new ArrayList<>();
        for (Entry e : base) {
            out.add(new Entry(e.id(), e.priceBookId(), e.itemCode(), e.planCode(), e.pricingModel(), e.unitPrice(),
                    e.minimumMonthly(), tiers.stream().filter(t -> t.entry().equals(e.id())).map(TierRow::tier)
                            .toList()));
        }
        return out;
    }

    public UUID upsertEntry(UUID bookId, String itemCode, String planCode, String model, BigDecimal unitPrice,
            BigDecimal minimumMonthly, List<Tier> tiers) {
        UUID existing = db.jdbc().sql("""
                        select id from saas.price_book_entry
                         where price_book_id = :b and item_code = :i and coalesce(plan_code, '') = coalesce(:p, '')""")
                .param("b", bookId).param("i", itemCode).param("p", planCode).query(UUID.class).optional()
                .orElse(null);
        if (existing != null) {
            db.jdbc().sql("delete from saas.price_book_entry where id = :id").param("id", existing).update();
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.price_book_entry (id, price_book_id, item_code, plan_code, pricing_model,
                               unit_price_amount, minimum_monthly_amount)
                        values (:id, :b, :i, :p, :m, :u, :min)""")
                .param("id", id).param("b", bookId).param("i", itemCode).param("p", planCode).param("m", model)
                .param("u", unitPrice).param("min", minimumMonthly).update();
        for (Tier t : tiers) {
            db.jdbc().sql("""
                            insert into saas.price_tier (entry_id, from_quantity, to_quantity, unit_price_amount)
                            values (:e, :f, :t, :u)""")
                    .param("e", id).param("f", t.from()).param("t", t.to()).param("u", t.unitPrice()).update();
        }
        return id;
    }

    public int deleteEntry(UUID bookId, UUID entryId) {
        return db.jdbc().sql("delete from saas.price_book_entry where id = :id and price_book_id = :b")
                .param("id", entryId).param("b", bookId).update();
    }

    // ------------------------------------------------------------------------------------------------ promo codes

    private static final String PROMO_SELECT = """
            select c.id, c.code, c.description, c.discount_type, c.discount_value, c.applies_to, c.duration_months,
                   c.max_redemptions, c.valid_from, c.valid_to, c.is_active,
                   (select count(*) from saas.promo_redemption r where r.promo_code_id = c.id), c.stackable
              from saas.promo_code c""";

    private static List<String> strings(Array a) throws SQLException {
        return a == null ? null : Arrays.asList((String[]) a.getArray());
    }

    private static PromoCode promo(ResultSet rs) throws SQLException {
        return new PromoCode(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getBigDecimal(5), strings(rs.getArray(6)), (Integer) rs.getObject(7), (Integer) rs.getObject(8),
                rs.getObject(9, LocalDate.class), rs.getObject(10, LocalDate.class), rs.getBoolean(11),
                rs.getLong(12), rs.getBoolean(13));
    }

    public List<PromoCode> promoCodes() {
        return db.jdbc().sql(PROMO_SELECT + " order by c.valid_from desc, c.code").query((rs, n) -> promo(rs)).list();
    }

    public Optional<PromoCode> promoCode(String code) {
        return db.jdbc().sql(PROMO_SELECT + " where c.code = :c").param("c", code).query((rs, n) -> promo(rs))
                .optional();
    }

    public Optional<PromoCode> lockPromoCode(String code) {
        db.jdbc().sql("select 1 from saas.promo_code where code = :c for update").param("c", code)
                .query(Integer.class).optional();
        return promoCode(code);
    }

    public UUID insertPromoCode(PromoCode p, UUID by) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.promo_code (id, code, description, discount_type, discount_value, applies_to,
                               duration_months, max_redemptions, valid_from, valid_to, created_by, stackable)
                        values (:id, :code, :d, :t, :v, cast(:applies as text[]), :dur, :max, :from, :to, :by,
                                :stack)""")
                .param("id", id).param("code", p.code()).param("d", p.description()).param("t", p.discountType())
                .param("v", p.discountValue())
                .param("applies", p.appliesTo() == null ? null : "{" + String.join(",", p.appliesTo()) + "}")
                .param("dur", p.durationMonths()).param("max", p.maxRedemptions()).param("from", p.validFrom())
                .param("to", p.validTo()).param("by", by).param("stack", p.stackable())
                .update();
        return id;
    }

    public void setPromoActive(UUID id, boolean active) {
        db.jdbc().sql("update saas.promo_code set is_active = :a where id = :id").param("a", active).param("id", id)
                .update();
    }

    public UUID insertRedemption(UUID tenantId, UUID promoId, UUID subscriptionId, LocalDate from, LocalDate to,
            UUID by) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.promo_redemption (tenant_id, id, promo_code_id, subscription_id, valid_from,
                               valid_to, created_by)
                        values (:t, :id, :p, :s, :from, :to, :by)""")
                .param("t", tenantId).param("id", id).param("p", promoId).param("s", subscriptionId)
                .param("from", from).param("to", to).param("by", by).update();
        return id;
    }

    public List<Redemption> redemptions(UUID tenantId) {
        return db.jdbc().sql("""
                        select r.tenant_id, r.id, r.promo_code_id, c.code, r.subscription_id, r.valid_from, r.valid_to,
                               c.discount_type, c.discount_value, c.applies_to, c.stackable
                          from saas.promo_redemption r join saas.promo_code c on c.id = r.promo_code_id
                         where r.tenant_id = :t order by r.valid_from""")
                .param("t", tenantId)
                .query((rs, n) -> new Redemption(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getObject(5, UUID.class),
                        rs.getObject(6, LocalDate.class), rs.getObject(7, LocalDate.class), rs.getString(8),
                        rs.getBigDecimal(9), strings(rs.getArray(10)), rs.getBoolean(11)))
                .list();
    }
}
