package vn.yourhrm.saas.internal.application.billing;

import vn.yourhrm.shared.common.time.BusinessClock;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService.AssignSubscription;
import vn.yourhrm.saas.internal.domain.billing.Pricing;
import vn.yourhrm.saas.internal.domain.billing.Pricing.Tier;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.Entry;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.Plan;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.PlanVersionRow;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.PriceBook;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.PromoCode;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.Redemption;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore.Subscription;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore.SubscriptionItem;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * The commercial catalogue of the operator back-office (role COMMERCIAL_ADMIN).
 * <ul>
 *   <li>BR-SAAS-006: plans / editions (Starter, Professional, Enterprise …) as versioned bundles of modules, features,
 *       limits (employees, legal entities, storage, API calls) and support level. A version is drafted, then
 *       published (immutable, on sale from its {@code validFrom}; the plan's previous versions stop being sold that
 *       day) and finally retired. A tenant keeps its version until it is migrated ({@link #migrate}); entitlements keep
 *       coming from the subscription's version ({@code EntitlementService}), and module subscriptions of P1
 *       (BR-SAAS-007) stay as they are, copied onto the new subscription on migration.</li>
 *   <li>BR-SAAS-010: price books in VND excluding VAT with PEPM, volume tiers, graduated tiers, flat fees, minimum
 *       monthly fee, prepay discounts per billing cycle; promotion codes. Contract prices stay the subscription items'
 *       {@code price_override_amount}.</li>
 * </ul>
 */
@Service
public class CatalogueService {

    public record PlanInput(String code, String nameVi, String nameEn, String description, Boolean active) {
    }

    public record VersionInput(List<String> modules, Map<String, Boolean> features, Map<String, BigDecimal> limits,
            String supportLevel, String notes, LocalDate validFrom) {
    }

    public record PlanView(Plan plan, List<PlanVersionRow> versions) {
    }

    public record BookInput(String code, String name, String vatCategory, BigDecimal vatRate,
            BigDecimal quarterlyDiscountRate, BigDecimal annualDiscountRate, Boolean isDefault, LocalDate validFrom,
            LocalDate validTo) {
    }

    public record EntryInput(String itemCode, String planCode, String pricingModel, BigDecimal unitPrice,
            BigDecimal minimumMonthly, List<Tier> tiers) {
    }

    public record BookView(PriceBook book, List<Entry> entries) {
    }

    public record PromoInput(String code, String description, String discountType, BigDecimal discountValue,
            List<String> appliesTo, Integer durationMonths, Integer maxRedemptions, LocalDate validFrom,
            LocalDate validTo, Boolean stackable) {
    }

    public record MigrationInput(UUID toVersionId, LocalDate effectiveDate, List<UUID> tenantIds) {
    }

    public record MigrationResult(UUID tenantId, String status, String detail) {
    }

    private static final Set<String> SUPPORT = Set.of("STANDARD", "PRIORITY", "PREMIUM");
    private static final Set<String> VAT = Set.of("RATE", "EXEMPT", "NOT_DECLARED");

    private final CatalogueStore store;
    private final CommercialStore commercialStore;
    private final CommercialAdminService commercial;
    private final PlatformAudit audit;
    private final JsonMapper json;

    public CatalogueService(CatalogueStore store, CommercialStore commercialStore, CommercialAdminService commercial,
            PlatformAudit audit, JsonMapper json) {
        this.store = store;
        this.commercialStore = commercialStore;
        this.commercial = commercial;
        this.audit = audit;
        this.json = json;
    }

    // ------------------------------------------------------------------------------------------------ plans

    @PlatformTransactional(readOnly = true)
    public List<PlanView> plans() {
        return store.plans().stream().map(p -> new PlanView(p, store.versions(p.id()))).toList();
    }

    @PlatformTransactional
    public PlanView createPlan(PlanInput in) {
        if (in == null || in.code() == null || !in.code().strip().toUpperCase(Locale.ROOT).matches("^[A-Z][A-Z0-9_-]{1,30}$")
                || blank(in.nameVi()) || blank(in.nameEn())) {
            throw ApiException.unprocessable("invalid-plan", "code (A-Z, 0-9, _ -), nameVi and nameEn are required");
        }
        String code = in.code().strip().toUpperCase(Locale.ROOT);
        UUID id;
        try {
            id = store.insertPlan(code, in.nameVi().strip(), in.nameEn().strip(), in.description());
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("plan-exists", "Plan " + code + " exists");
        }
        audit.record("PLAN_CREATED", null, Map.of("plan", code));
        return view(id);
    }

    @PlatformTransactional
    public PlanView updatePlan(UUID planId, PlanInput in) {
        Plan p = store.plan(planId).orElseThrow(() -> ApiException.notFound("plan", planId));
        store.updatePlan(planId, blank(in.nameVi()) ? p.nameVi() : in.nameVi().strip(),
                blank(in.nameEn()) ? p.nameEn() : in.nameEn().strip(),
                in.description() == null ? p.description() : in.description(),
                in.active() == null ? p.active() : in.active());
        return view(planId);
    }

    /** A new DRAFT version, copied from the latest version when the input leaves a part out. */
    @PlatformTransactional
    public PlanView draftVersion(UUID planId, VersionInput in) {
        Plan p = store.plan(planId).orElseThrow(() -> ApiException.notFound("plan", planId));
        List<PlanVersionRow> versions = store.versions(planId);
        if (versions.stream().anyMatch(v -> "DRAFT".equals(v.status()))) {
            throw ApiException.conflict("draft-exists", "Plan " + p.code() + " already has a draft version");
        }
        PlanVersionRow last = versions.isEmpty() ? null : versions.getLast();
        Content c = content(in, last);
        store.insertVersion(planId, store.maxVersion(planId) + 1, c.modules, c.features, c.limits, c.support,
                in == null ? null : in.notes(), c.validFrom, operator());
        return view(planId);
    }

    @PlatformTransactional
    public PlanView updateDraft(UUID versionId, VersionInput in) {
        PlanVersionRow v = draft(versionId);
        Content c = content(in, v);
        store.updateDraft(versionId, c.modules, c.features, c.limits, c.support,
                in.notes() == null ? v.notes() : in.notes(), c.validFrom);
        return view(v.planId());
    }

    @PlatformTransactional
    public PlanView deleteDraft(UUID versionId) {
        PlanVersionRow v = draft(versionId);
        store.deleteDraft(versionId);
        return view(v.planId());
    }

    /**
     * Publishes a draft: immutable from now on, on sale from its {@code validFrom}; the plan's other published
     * versions stop being sold that day (tenants on them keep them until migrated).
     */
    @PlatformTransactional
    public PlanView publish(UUID versionId) {
        PlanVersionRow v = draft(versionId);
        validateModules(modules(v.modules()));
        store.publishVersion(versionId, operator());
        int ended = store.endSaleOfOthers(v.planId(), versionId, v.validFrom());
        audit.record("PLAN_VERSION_PUBLISHED", null, Map.of("plan", v.planCode(), "version", v.version(),
                "validFrom", v.validFrom().toString(), "previousVersionsEnded", ended));
        return view(v.planId());
    }

    /** Takes a published version off sale for good from {@code validTo}; its tenants keep it until migrated. */
    @PlatformTransactional
    public PlanView retire(UUID versionId, LocalDate validTo) {
        PlanVersionRow v = store.lockVersion(versionId).orElseThrow(() -> ApiException.notFound("plan-version",
                versionId));
        if (!"PUBLISHED".equals(v.status())) {
            throw ApiException.conflict("not-published", "Only a published version is retired");
        }
        LocalDate to = validTo == null ? LocalDate.now(BusinessClock.VIETNAM) : validTo;
        if (!to.isAfter(v.validFrom())) {
            throw ApiException.unprocessable("invalid-period", "validTo must be after " + v.validFrom());
        }
        store.retireVersion(versionId, to);
        audit.record("PLAN_VERSION_RETIRED", null, Map.of("plan", v.planCode(), "version", v.version(),
                "validTo", to.toString()));
        return view(v.planId());
    }

    /**
     * Moves tenants from one version to another on {@code effectiveDate} (BR-SAAS-006 "until migrated"): each gets a
     * new subscription on the target version with the same billing cycle, committed seats and price book, and the
     * module items of the old one that still run that day (contract prices kept). Each tenant is migrated on its own;
     * one failing does not stop the others.
     */
    @PlatformTransactional
    public List<MigrationResult> migrate(UUID fromVersionId, MigrationInput in) {
        PlanVersionRow from = store.version(fromVersionId).orElseThrow(() -> ApiException.notFound("plan-version",
                fromVersionId));
        if (in == null || in.toVersionId() == null || in.effectiveDate() == null) {
            throw ApiException.unprocessable("invalid-migration", "toVersionId and effectiveDate are required");
        }
        PlanVersionRow to = store.version(in.toVersionId()).orElseThrow(() -> ApiException.notFound("plan-version",
                in.toVersionId()));
        if (!"PUBLISHED".equals(to.status()) || to.id().equals(from.id())) {
            throw ApiException.unprocessable("invalid-migration", "The target must be another published version");
        }
        List<UUID> tenants = in.tenantIds() == null || in.tenantIds().isEmpty() ? store.tenantsOn(fromVersionId)
                : in.tenantIds();
        List<MigrationResult> out = new ArrayList<>();
        for (UUID tenant : tenants) {
            Subscription sub = commercialStore.subscriptions(tenant, false).stream()
                    .filter(s -> s.planVersionId().equals(fromVersionId))
                    .filter(s -> Set.of("TRIAL", "ACTIVE", "PAST_DUE").contains(s.status()))
                    .filter(s -> !s.startDate().isAfter(in.effectiveDate())
                            && (s.endDate() == null || !s.endDate().isBefore(in.effectiveDate())))
                    .findFirst().orElse(null);
            if (sub == null) {
                out.add(new MigrationResult(tenant, "SKIPPED", "no subscription on the version that day"));
                continue;
            }
            List<SubscriptionItem> items = commercialStore.items(tenant).stream()
                    .filter(i -> i.subscriptionId().equals(sub.id()))
                    .filter(i -> i.endDate() == null || !i.endDate().isBefore(in.effectiveDate())).toList();
            UUID bookId = commercialStore.priceBookOf(tenant, sub.id());
            commercial.assign(tenant, new AssignSubscription(to.id(), sub.billingCycle(), in.effectiveDate(),
                    sub.endDate(), sub.committedSeats(), "TRIAL".equals(sub.status())));
            Subscription created = commercialStore.subscriptions(tenant, false).stream()
                    .filter(s -> s.planVersionId().equals(to.id()) && s.startDate().equals(in.effectiveDate()))
                    .findFirst().orElseThrow();
            for (SubscriptionItem i : items) {
                LocalDate start = i.startDate().isAfter(in.effectiveDate()) ? i.startDate() : in.effectiveDate();
                commercialStore.insertItem(tenant, new SubscriptionItem(null, created.id(), i.itemCode(),
                        i.quantityBasis(), start, i.endDate(), i.priceOverrideAmount(), i.currencyCode(),
                        i.committedSeats()), operator());
            }
            if (bookId != null) {
                commercialStore.setPriceBook(tenant, created.id(), bookId);
            }
            audit.record("PLAN_MIGRATED", tenant, Map.of("from", from.planCode() + " v" + from.version(),
                    "to", to.planCode() + " v" + to.version(), "effectiveDate", in.effectiveDate().toString()));
            out.add(new MigrationResult(tenant, "MIGRATED", to.planCode() + " v" + to.version()));
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------ price books

    @PlatformTransactional(readOnly = true)
    public List<PriceBook> books() {
        return store.books();
    }

    @PlatformTransactional(readOnly = true)
    public BookView book(UUID id) {
        return new BookView(store.book(id).orElseThrow(() -> ApiException.notFound("price-book", id)),
                store.entries(id));
    }

    @PlatformTransactional
    public BookView createBook(BookInput in) {
        PriceBook b = bookOf(in, null);
        UUID id;
        try {
            id = store.insertBook(b, operator());
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("price-book-exists", "Price book " + b.code() + " exists");
        }
        return book(id);
    }

    @PlatformTransactional
    public BookView updateBook(UUID id, BookInput in) {
        PriceBook current = draftBook(id);
        store.updateDraftBook(id, bookOf(in, current));
        return book(id);
    }

    @PlatformTransactional
    public BookView putEntry(UUID bookId, EntryInput in) {
        draftBook(bookId);
        if (in == null || blank(in.itemCode())) {
            throw ApiException.unprocessable("invalid-price", "itemCode is required");
        }
        String item = in.itemCode().strip();
        if (!CommercialAdminService.MODULES.contains(item) && !item.matches("^addon\\.[a-z][a-z0-9_]{1,30}$")) {
            throw ApiException.unprocessable("unknown-module", "Unknown module or add-on " + item);
        }
        if (item.startsWith("addon.") && !UsageMeteringService.BILLABLE_ADDON_METRICS
                .contains(item.substring(6).toUpperCase(Locale.ROOT))) {
            // D-dev1-06: addon.<metric> must name a billable metric of the metering catalogue
            throw ApiException.unprocessable("unknown-usage-metric", "No billable usage metric for " + item
                    + "; one of addon." + UsageMeteringService.BILLABLE_ADDON_METRICS.stream().sorted()
                    .map(m -> m.toLowerCase(Locale.ROOT)).toList());
        }
        String model = in.pricingModel() == null ? "PEPM" : in.pricingModel();
        if (!Pricing.MODELS.contains(model)) {
            throw ApiException.unprocessable("invalid-price", "pricingModel is one of " + Pricing.MODELS);
        }
        BigDecimal unit = in.unitPrice() == null ? BigDecimal.ZERO : in.unitPrice();
        BigDecimal min = in.minimumMonthly() == null ? BigDecimal.ZERO : in.minimumMonthly();
        if (unit.signum() < 0 || min.signum() < 0) {
            throw ApiException.unprocessable("invalid-price", "Prices cannot be negative");
        }
        List<Tier> tiers = in.tiers() == null ? List.of() : in.tiers();
        boolean tiered = model.equals("PEPM_VOLUME") || model.equals("PEPM_GRADUATED");
        if (tiered != !tiers.isEmpty()) {
            throw ApiException.unprocessable("invalid-tiers", "Tiers go with PEPM_VOLUME / PEPM_GRADUATED only, and "
                    + "those need at least one");
        }
        try {
            Pricing.checkTiers(tiers);
        } catch (IllegalArgumentException e) {
            throw ApiException.unprocessable("invalid-tiers", e.getMessage());
        }
        String plan = blank(in.planCode()) ? null : in.planCode().strip().toUpperCase(Locale.ROOT);
        store.upsertEntry(bookId, item, plan, model, unit, min, tiers);
        return book(bookId);
    }

    @PlatformTransactional
    public BookView deleteEntry(UUID bookId, UUID entryId) {
        draftBook(bookId);
        if (store.deleteEntry(bookId, entryId) == 0) {
            throw ApiException.notFound("price-entry", entryId);
        }
        return book(bookId);
    }

    @PlatformTransactional
    public BookView publishBook(UUID id) {
        PriceBook b = draftBook(id);
        if (store.entries(id).isEmpty()) {
            throw ApiException.unprocessable("empty-price-book", "A price book needs at least one price");
        }
        if (b.isDefault()) {
            store.endOtherDefaults(id, b.validFrom());
        }
        try {
            store.publishBook(id, operator());
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("default-overlap", "Another default price book covers part of the period");
        }
        audit.record("PRICE_BOOK_PUBLISHED", null, Map.of("code", b.code(), "validFrom", b.validFrom().toString(),
                "default", b.isDefault()));
        return book(id);
    }

    @PlatformTransactional
    public BookView retireBook(UUID id, LocalDate validTo) {
        PriceBook b = store.book(id).orElseThrow(() -> ApiException.notFound("price-book", id));
        if (!"PUBLISHED".equals(b.status())) {
            throw ApiException.conflict("not-published", "Only a published price book is retired");
        }
        LocalDate to = validTo == null ? LocalDate.now(BusinessClock.VIETNAM) : validTo;
        if (!to.isAfter(b.validFrom())) {
            throw ApiException.unprocessable("invalid-period", "validTo must be after " + b.validFrom());
        }
        store.retireBook(id, to);
        audit.record("PRICE_BOOK_RETIRED", null, Map.of("code", b.code(), "validTo", to.toString()));
        return book(id);
    }

    // ------------------------------------------------------------------------------------------------ promo codes

    @PlatformTransactional(readOnly = true)
    public List<PromoCode> promoCodes() {
        return store.promoCodes();
    }

    @PlatformTransactional
    public PromoCode createPromoCode(PromoInput in) {
        if (in == null || blank(in.code()) || blank(in.description()) || in.discountType() == null
                || in.discountValue() == null || in.validFrom() == null) {
            throw ApiException.unprocessable("invalid-promo", "code, description, discountType, discountValue and "
                    + "validFrom are required");
        }
        String code = in.code().strip().toUpperCase(Locale.ROOT);
        if (!code.matches("^[A-Z0-9][A-Z0-9_-]{2,31}$")) {
            throw ApiException.unprocessable("invalid-promo", "A code is 3..32 of A-Z 0-9 _ -");
        }
        boolean percent = "PERCENT".equals(in.discountType());
        if (!percent && !"AMOUNT".equals(in.discountType())) {
            throw ApiException.unprocessable("invalid-promo", "discountType is PERCENT or AMOUNT");
        }
        if (in.discountValue().signum() <= 0 || (percent && in.discountValue().compareTo(BigDecimal.ONE) > 0)) {
            throw ApiException.unprocessable("invalid-promo", "PERCENT is a fraction in (0, 1]; AMOUNT is positive");
        }
        if (in.validTo() != null && !in.validTo().isAfter(in.validFrom())) {
            throw ApiException.unprocessable("invalid-period", "validTo (exclusive) must be after validFrom");
        }
        try {
            store.insertPromoCode(new PromoCode(null, code, in.description().strip(), in.discountType(),
                    in.discountValue(), in.appliesTo() == null || in.appliesTo().isEmpty() ? null : in.appliesTo(),
                    in.durationMonths(), in.maxRedemptions(), in.validFrom(), in.validTo(), true, 0,
                    in.stackable() == null || in.stackable()), operator());
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("promo-exists", "Promotion code " + code + " exists or is invalid");
        }
        audit.record("PROMO_CODE_CREATED", null, Map.of("code", code));
        return store.promoCode(code).orElseThrow();
    }

    @PlatformTransactional
    public PromoCode setPromoActive(String code, boolean active) {
        PromoCode p = store.promoCode(code.toUpperCase(Locale.ROOT)).orElseThrow(() -> ApiException.notFound(
                "promo-code", code));
        store.setPromoActive(p.id(), active);
        return store.promoCode(p.code()).orElseThrow();
    }

    /**
     * Applies a promotion code to the tenant's subscription running on {@code day}: once per tenant, within the code's
     * validity and redemption limit; lasts {@code durationMonths} from that day (or as long as the subscription).
     * Called in a platform transaction (operator, or the tenant owner's self-service).
     */
    public Redemption redeem(UUID tenantId, String rawCode, LocalDate day, UUID by) {
        if (blank(rawCode)) {
            throw ApiException.unprocessable("invalid-promo", "A promotion code is required");
        }
        String code = rawCode.strip().toUpperCase(Locale.ROOT);
        PromoCode p = store.lockPromoCode(code).orElseThrow(() -> ApiException.unprocessable("promo-invalid",
                "Unknown promotion code " + code));
        if (!p.active() || day.isBefore(p.validFrom()) || (p.validTo() != null && !day.isBefore(p.validTo()))) {
            throw ApiException.unprocessable("promo-invalid", "Promotion code " + code + " is not valid on " + day);
        }
        if (p.maxRedemptions() != null && p.redemptions() >= p.maxRedemptions()) {
            throw ApiException.unprocessable("promo-exhausted", "Promotion code " + code + " has been fully used");
        }
        Subscription sub = commercialStore.subscriptions(tenantId, false).stream()
                .filter(s -> Set.of("TRIAL", "ACTIVE", "PAST_DUE").contains(s.status()))
                .filter(s -> !s.startDate().isAfter(day) && (s.endDate() == null || !s.endDate().isBefore(day)))
                .findFirst()
                .or(() -> commercialStore.subscriptions(tenantId, false).stream()
                        .filter(s -> Set.of("TRIAL", "ACTIVE").contains(s.status()) && s.startDate().isAfter(day))
                        .reduce((a, b) -> b))
                .orElseThrow(() -> ApiException.unprocessable("no-subscription", "No subscription to discount"));
        LocalDate from = sub.startDate().isAfter(day) ? sub.startDate() : day;
        try {
            store.insertRedemption(tenantId, p.id(), sub.id(), from,
                    p.durationMonths() == null ? null : from.plusMonths(p.durationMonths()), by);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("promo-already-used", "Promotion code " + code
                    + " was already used by this tenant");
        }
        audit.record("PROMO_CODE_REDEEMED", tenantId, Map.of("code", code));
        return store.redemptions(tenantId).stream().filter(r -> r.promoCodeId().equals(p.id())).findFirst()
                .orElseThrow();
    }

    @PlatformTransactional
    public Redemption redeemAsOperator(UUID tenantId, String code, LocalDate day) {
        commercialStore.tenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        return redeem(tenantId, code, day == null ? LocalDate.now(BusinessClock.VIETNAM) : day, operator());
    }

    /** The Tenant Owner applies a code to their own subscription today (BR-SAAS-010, self-service). */
    @PlatformTransactional
    public Redemption redeemSelfService(UUID tenantId, String code, UUID tenantUserId) {
        return redeem(tenantId, code, LocalDate.now(BusinessClock.VIETNAM), tenantUserId);
    }

    @PlatformTransactional(readOnly = true)
    public List<Redemption> redemptions(UUID tenantId) {
        return store.redemptions(tenantId);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private record Content(String modules, String features, String limits, String support, LocalDate validFrom) {
    }

    private Content content(VersionInput in, PlanVersionRow base) {
        List<String> modules = in != null && in.modules() != null ? in.modules()
                : base != null ? modules(base.modules()) : List.of("core");
        validateModules(modules);
        Map<String, Boolean> features = in != null && in.features() != null ? in.features()
                : base != null ? features(base.features()) : Map.of();
        for (String k : features.keySet()) {
            if (!k.matches("^[a-z][a-z0-9_]*(\\.[a-z0-9_]+)+$")) {
                throw ApiException.unprocessable("invalid-plan-version", "Feature key " + k
                        + " is not like feature.pay.net_to_gross");
            }
        }
        Map<String, BigDecimal> limits = in != null && in.limits() != null ? in.limits()
                : base != null ? limits(base.limits()) : Map.of();
        for (var e : limits.entrySet()) {
            if (!e.getKey().matches("^[a-z][a-z0-9_]{1,40}$") || e.getValue() == null || e.getValue().signum() < 0) {
                throw ApiException.unprocessable("invalid-plan-version", "Limit " + e.getKey()
                        + " needs a lower-case key and a non-negative value");
            }
        }
        String support = in != null && in.supportLevel() != null ? in.supportLevel()
                : base != null ? base.supportLevel() : "STANDARD";
        if (support != null && !SUPPORT.contains(support)) {
            throw ApiException.unprocessable("invalid-plan-version", "supportLevel is one of " + SUPPORT);
        }
        LocalDate validFrom = in != null && in.validFrom() != null ? in.validFrom()
                : base != null && "DRAFT".equals(base.status()) ? base.validFrom() : LocalDate.now(BusinessClock.VIETNAM);
        return new Content(json.writeValueAsString(modules), json.writeValueAsString(features),
                json.writeValueAsString(limits), support, validFrom);
    }

    private static void validateModules(List<String> modules) {
        if (modules.isEmpty() || !modules.contains("core")) {
            throw ApiException.unprocessable("invalid-plan-version", "A plan always includes the core module");
        }
        for (String m : modules) {
            if (!CommercialAdminService.MODULES.contains(m)) {
                throw ApiException.unprocessable("unknown-module", "Unknown module " + m);
            }
        }
        if (modules.contains("pay") && !modules.contains("hr")) {
            // Payroll runs on People master data, which is baseline (R2-18): allowed, nothing to check.
            return;
        }
        if (modules.contains("rec") && !modules.contains("hr")) {
            throw ApiException.unprocessable("module-dependency", "Recruitment needs the hr module in the same plan");
        }
    }

    List<String> modules(String jsonText) {
        List<String> out = new ArrayList<>();
        json.readTree(jsonText).forEach(n -> out.add(n.asString()));
        return out;
    }

    private Map<String, Boolean> features(String jsonText) {
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (var e : json.readTree(jsonText).properties()) {
            out.put(e.getKey(), e.getValue().asBoolean());
        }
        return out;
    }

    private Map<String, BigDecimal> limits(String jsonText) {
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        for (var e : json.readTree(jsonText).properties()) {
            JsonNode v = e.getValue();
            if (v.isNumber()) {
                out.put(e.getKey(), v.decimalValue());
            }
        }
        return out;
    }

    private PlanVersionRow draft(UUID versionId) {
        PlanVersionRow v = store.lockVersion(versionId).orElseThrow(() -> ApiException.notFound("plan-version",
                versionId));
        if (!"DRAFT".equals(v.status())) {
            throw ApiException.conflict("plan-version-immutable", "Plan version " + v.planCode() + " v" + v.version()
                    + " is " + v.status() + "; draft a new version instead");
        }
        return v;
    }

    private PriceBook draftBook(UUID id) {
        PriceBook b = store.book(id).orElseThrow(() -> ApiException.notFound("price-book", id));
        if (!"DRAFT".equals(b.status())) {
            throw ApiException.conflict("price-book-immutable", "Price book " + b.code() + " is " + b.status()
                    + "; create a new book instead");
        }
        return b;
    }

    private static PriceBook bookOf(BookInput in, PriceBook cur) {
        if (in == null) {
            throw ApiException.unprocessable("invalid-price-book", "A body is required");
        }
        String code = cur != null ? cur.code() : in.code() == null ? null : in.code().strip().toUpperCase(Locale.ROOT);
        String name = !blank(in.name()) ? in.name().strip() : cur == null ? null : cur.name();
        LocalDate from = in.validFrom() != null ? in.validFrom() : cur == null ? null : cur.validFrom();
        if (code == null || !code.matches("^[A-Z][A-Z0-9_-]{1,30}$") || name == null || from == null) {
            throw ApiException.unprocessable("invalid-price-book", "code, name and validFrom are required");
        }
        // D-dev1-02 [verify-legal]: no default VAT group; a book without one cannot issue invoices
        String vat = in.vatCategory() != null ? in.vatCategory() : cur == null ? null : cur.vatCategory();
        if (vat != null && !VAT.contains(vat)) {
            throw ApiException.unprocessable("invalid-price-book", "vatCategory is one of " + VAT);
        }
        BigDecimal rate = in.vatRate() != null ? in.vatRate() : cur == null ? BigDecimal.ZERO : cur.vatRate();
        if (!"RATE".equals(vat)) {
            rate = BigDecimal.ZERO;
        }
        BigDecimal q = in.quarterlyDiscountRate() != null ? in.quarterlyDiscountRate()
                : cur == null ? BigDecimal.ZERO : cur.quarterlyDiscountRate();
        BigDecimal a = in.annualDiscountRate() != null ? in.annualDiscountRate()
                : cur == null ? BigDecimal.ZERO : cur.annualDiscountRate();
        for (BigDecimal r : List.of(rate, q, a)) {
            if (r.signum() < 0 || r.compareTo(BigDecimal.ONE) >= 0) {
                throw ApiException.unprocessable("invalid-price-book", "Rates are fractions in [0, 1)");
            }
        }
        LocalDate to = in.validTo() != null ? in.validTo() : cur == null ? null : cur.validTo();
        if (to != null && !to.isAfter(from)) {
            throw ApiException.unprocessable("invalid-period", "validTo (exclusive) must be after validFrom");
        }
        boolean def = in.isDefault() != null ? in.isDefault() : cur != null && cur.isDefault();
        return new PriceBook(cur == null ? null : cur.id(), code, name, "VND", vat, rate, q, a, def, "DRAFT", from,
                to, null);
    }

    private PlanView view(UUID planId) {
        return new PlanView(store.plan(planId).orElseThrow(), store.versions(planId));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static UUID operator() {
        UUID op = PlatformContext.operatorId();
        if (op == null) {
            throw new IllegalStateException("Catalogue changes run for a signed-in operator only");
        }
        return op;
    }
}
