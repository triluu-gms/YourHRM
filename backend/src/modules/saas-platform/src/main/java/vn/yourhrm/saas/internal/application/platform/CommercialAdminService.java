package vn.yourhrm.saas.internal.application.platform;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import vn.yourhrm.saas.api.EntitlementsChanged;
import vn.yourhrm.saas.internal.application.entitlement.EntitlementService;
import vn.yourhrm.saas.internal.domain.entitlement.EntitlementRow;
import vn.yourhrm.saas.internal.infra.PlatformOutbox;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore.Entitlement;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore.PlanVersion;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore.Subscription;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore.SubscriptionItem;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore.Tenant;
import vn.yourhrm.saas.internal.infra.usage.UsageStore;
import vn.yourhrm.saas.internal.infra.usage.UsageStore.UsageRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * The commercial side of a tenant, operator back-office (BR-SAAS-005/008/011/091): assign a plan version as the
 * tenant's subscription, grant / override / end entitlements. What the tenant may use is then resolved by
 * {@link EntitlementService} (plan → tenant rows → legal-entity rows → baseline). Baseline capabilities can never be
 * disabled (R2-18), and a module that ends keeps its data read-only (US-SAAS-007): nothing here deletes anything.
 * Every change is row-audited under the operator and announced as {@code saas.EntitlementsChanged}.
 */
@Service
public class CommercialAdminService {

    public record AssignSubscription(UUID planVersionId, String billingCycle, LocalDate startDate, LocalDate endDate,
            Integer committedSeats, Boolean trial) {
    }

    public record GrantEntitlement(String featureKey, UUID legalEntityId, Boolean enabled, BigDecimal limitValue,
            String source, LocalDate validFrom, LocalDate validTo) {
    }

    /**
     * The month's usage report for vendor finance (P4; R3-01: P1 invoices are issued outside the product): per module,
     * the billable persons on the last day of the month summed over legal entities, the committed seats of the
     * subscription running that day, and the quantity to bill, max(committed, billable).
     */
    public record UsageReport(UUID tenantId, LocalDate usageMonth, LocalDate monthEnd, String planCode,
            Integer planVersion, Integer committedSeats, List<ModuleUsage> modules, List<UsageRow> rows) {
    }

    public record ModuleUsage(String module, BigDecimal billablePersons, int legalEntities, BigDecimal billedQuantity) {
    }

    public record TenantCommercialView(Tenant tenant, List<Subscription> subscriptions,
            List<Entitlement> entitlements, List<SubscriptionItem> modules) {
    }

    /**
     * A module (or add-on) subscribed on its own (BR-SAAS-007, US-SAAS-007): {@code code} is a module code
     * ({@code core}, {@code hr}, {@code att}, {@code pay}, {@code rec}) or an add-on {@code addon.<name>};
     * {@code endDate} is the last day included; price in VND excluding VAT, PEPM by default.
     */
    public record AddModule(String code, LocalDate startDate, LocalDate endDate, BigDecimal priceOverride,
            String quantityBasis, Integer committedSeats) {
    }

    /** Module codes of BR-SAAS-007; {@code core} is mandatory. */
    public static final Set<String> MODULES = Set.of("core", "hr", "att", "pay", "rec");
    private static final String CORE = "core";
    private static final Set<String> BASES = Set.of("PEPM", "FLAT", "USAGE");
    /**
     * Dependency matrix (US-SAAS-007): each alternative is satisfied by a subscribed module or by an always-on baseline
     * capability (R2-18), e.g. Payroll needs People master data and attendance import, both baseline in P1.
     */
    private static final Map<String, List<List<String>>> REQUIRES = Map.of(
            "att", List.of(List.of("hr", "baseline.people.master")),
            "pay", List.of(List.of("hr", "baseline.people.master"), List.of("att", "baseline.att.excel_import")),
            "rec", List.of(List.of("hr")));

    private static final Set<String> CYCLES = Set.of("MONTHLY", "QUARTERLY", "ANNUAL");
    private static final Set<String> SOURCES = Set.of("ADDON", "OVERRIDE", "TRIAL");
    private static final Set<String> CLOSED = Set.of("TERMINATING", "TERMINATED", "PURGED");

    private final CommercialStore store;
    private final PlatformOutbox outbox;
    private final EntitlementService entitlements;
    private final UsageStore usage;

    private final vn.yourhrm.saas.internal.application.billing.BillingExclusions exclusions;

    public CommercialAdminService(CommercialStore store, PlatformOutbox outbox, EntitlementService entitlements,
            UsageStore usage, vn.yourhrm.saas.internal.application.billing.BillingExclusions exclusions) {
        this.exclusions = exclusions;
        this.store = store;
        this.outbox = outbox;
        this.entitlements = entitlements;
        this.usage = usage;
    }

    @PlatformTransactional(readOnly = true)
    public UsageReport usage(UUID tenantId, YearMonth month) {
        Tenant t = store.tenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        LocalDate first = month.atDay(1);
        LocalDate last = month.atEndOfMonth();
        // a tenant excluded from billing (sandbox, D-dev2-20) reports no billable usage
        List<UsageRow> rows = exclusions.excluded(t.id()) ? List.of() : usage.month(t.id(), first);
        Subscription sub = store.subscriptions(t.id(), false).stream()
                .filter(s -> Set.of("TRIAL", "ACTIVE", "PAST_DUE", "CANCELLED", "EXPIRED").contains(s.status()))
                .filter(s -> !s.startDate().isAfter(last) && (s.endDate() == null || !s.endDate().isBefore(last)))
                .findFirst().orElse(null);
        Integer committed = sub == null ? null : sub.committedSeats();
        Map<String, List<UsageRow>> byModule = new TreeMap<>();
        rows.stream().filter(r -> "BILLABLE_PERSON".equals(r.metric()) && last.equals(r.measuredOn()))
                .forEach(r -> byModule.computeIfAbsent(r.module(), k -> new ArrayList<>()).add(r));
        List<ModuleUsage> modules = byModule.entrySet().stream().map(e -> {
            BigDecimal billable = e.getValue().stream().map(UsageRow::quantity).reduce(BigDecimal.ZERO,
                    BigDecimal::add);
            BigDecimal billed = committed == null ? billable : billable.max(BigDecimal.valueOf(committed));
            return new ModuleUsage(e.getKey(), plain(billable), e.getValue().size(), plain(billed));
        }).toList();
        return new UsageReport(t.id(), first, last, sub == null ? null : sub.planCode(),
                sub == null ? null : sub.planVersion(), committed, modules, rows);
    }

    @PlatformTransactional(readOnly = true)
    public List<PlanVersion> plans() {
        return store.planVersions();
    }

    @PlatformTransactional(readOnly = true)
    public TenantCommercialView tenant(UUID tenantId) {
        Tenant t = store.tenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        return new TenantCommercialView(t, store.subscriptions(tenantId, false), store.entitlements(tenantId),
                store.items(tenantId));
    }

    /**
     * The tenant's subscription from {@code startDate}: a running one ends the day before, one that would only start
     * later is cancelled. The plan version must be on sale on {@code startDate}.
     */
    @PlatformTransactional
    public TenantCommercialView assign(UUID tenantId, AssignSubscription req) {
        Tenant t = openTenant(tenantId);
        if (req == null || req.planVersionId() == null || req.startDate() == null) {
            throw ApiException.unprocessable("invalid-subscription", "planVersionId and startDate are required");
        }
        String cycle = req.billingCycle() == null ? "MONTHLY" : req.billingCycle();
        if (!CYCLES.contains(cycle)) {
            throw ApiException.unprocessable("invalid-subscription", "billingCycle is MONTHLY, QUARTERLY or ANNUAL");
        }
        if (req.endDate() != null && req.endDate().isBefore(req.startDate())) {
            throw ApiException.unprocessable("invalid-subscription", "endDate (last day) is before startDate");
        }
        if (req.committedSeats() != null && req.committedSeats() < 0) {
            throw ApiException.unprocessable("invalid-subscription", "committedSeats cannot be negative");
        }
        PlanVersion pv = store.planVersion(req.planVersionId())
                .orElseThrow(() -> ApiException.unprocessable("unknown-plan", "No active plan version "
                        + req.planVersionId()));
        // D-dev1-01: a version off sale is not sold to new customers, but a tenant on it keeps it and renews it
        boolean renewal = store.subscriptions(t.id(), true).stream().anyMatch(s -> pv.id().equals(s.planVersionId()));
        if (req.startDate().isBefore(pv.validFrom())
                || (!renewal && pv.validTo() != null && !req.startDate().isBefore(pv.validTo()))) {
            throw ApiException.unprocessable("plan-not-on-sale", "Plan " + pv.planCode() + " v" + pv.version()
                    + " is not on sale on " + req.startDate());
        }
        UUID op = operator();
        for (Subscription s : store.subscriptions(t.id(), true)) {
            boolean running = Set.of("TRIAL", "ACTIVE", "PAST_DUE").contains(s.status());
            boolean overlaps = s.endDate() == null || !s.endDate().isBefore(req.startDate());
            if (!running || !overlaps) {
                continue;
            }
            boolean notStarted = !s.startDate().isBefore(req.startDate());
            store.endSubscription(t.id(), s.id(), notStarted ? s.startDate() : req.startDate().minusDays(1),
                    notStarted, op);
        }
        UUID id = store.insertSubscription(t.id(), pv.id(), cycle, req.startDate(), req.endDate(),
                req.committedSeats(), Boolean.TRUE.equals(req.trial()) ? "TRIAL" : "ACTIVE", op);
        changed(new EntitlementsChanged(t.id(), null, "SUBSCRIPTION", id, List.of(), req.startDate()));
        return tenant(t.id());
    }

    @PlatformTransactional
    public TenantCommercialView grant(UUID tenantId, GrantEntitlement req) {
        Tenant t = openTenant(tenantId);
        if (req == null || req.featureKey() == null || req.featureKey().isBlank() || req.validFrom() == null) {
            throw ApiException.unprocessable("invalid-entitlement", "featureKey and validFrom are required");
        }
        String key = req.featureKey().strip();
        String source = req.source() == null ? "OVERRIDE" : req.source();
        if (!SOURCES.contains(source)) {
            throw ApiException.unprocessable("invalid-entitlement",
                    "An operator grants ADDON, OVERRIDE or TRIAL entitlements (PLAN comes from the subscription, "
                            + "BASELINE from the release)");
        }
        if (req.validTo() != null && !req.validTo().isAfter(req.validFrom())) {
            throw ApiException.unprocessable("invalid-period", "validTo (exclusive) must be after validFrom");
        }
        boolean enabled = !Boolean.FALSE.equals(req.enabled());
        boolean limit = key.startsWith(EntitlementRow.LIMIT_PREFIX);
        if (!limit && req.limitValue() != null) {
            throw ApiException.unprocessable("invalid-entitlement", "Only a limit.* key carries a limitValue");
        }
        if (limit && req.limitValue() != null && req.limitValue().signum() < 0) {
            throw ApiException.unprocessable("invalid-entitlement", "A limit cannot be negative");
        }
        if (!enabled && store.isBaseline(key, req.validFrom(), req.validTo())) {
            throw ApiException.unprocessable("baseline-capability",
                    key + " is a baseline capability: no plan or override can take it away (R2-18)");
        }
        UUID id;
        try {
            id = store.insertEntitlement(t.id(), new Entitlement(null, req.legalEntityId(), key, enabled,
                    req.limitValue(), source, req.validFrom(), req.validTo()), operator());
        } catch (DataIntegrityViolationException e) {
            throw ApiException.unprocessable("entitlement-overlap", "Another entitlement of " + key
                    + " for the same scope overlaps the period; end it first");
        }
        changed(new EntitlementsChanged(t.id(), req.legalEntityId(), "ENTITLEMENT", id, List.of(key),
                req.validFrom()));
        return tenant(t.id());
    }

    /** Ends an entitlement on {@code validTo} (exclusive); a period never shrinks into the past of its start. */
    @PlatformTransactional
    public TenantCommercialView end(UUID tenantId, UUID entitlementId, LocalDate validTo) {
        Tenant t = openTenant(tenantId);
        Entitlement e = store.entitlements(t.id()).stream().filter(x -> x.id().equals(entitlementId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("entitlement", entitlementId));
        if (validTo == null || !validTo.isAfter(e.validFrom())) {
            throw ApiException.unprocessable("invalid-period", "validTo (exclusive) must be after the start "
                    + e.validFrom());
        }
        if ("BASELINE".equals(e.source())) {
            throw ApiException.unprocessable("baseline-capability", "A baseline entitlement is never ended");
        }
        store.endEntitlement(t.id(), entitlementId, validTo);
        changed(new EntitlementsChanged(t.id(), e.legalEntityId(), "ENTITLEMENT", entitlementId,
                List.of(e.featureKey()), validTo));
        return tenant(t.id());
    }

    /**
     * Subscribes a module on the subscription running on {@code startDate} (US-SAAS-007). The first module item of a
     * subscription also adds {@code core} (mandatory); from then on the items, not the plan's module list, decide
     * which modules are on ({@code EntitlementService}). The dependency matrix is checked on the start date.
     */
    @PlatformTransactional
    public TenantCommercialView addModule(UUID tenantId, AddModule req) {
        Tenant t = openTenant(tenantId);
        if (req == null || req.code() == null || req.startDate() == null) {
            throw ApiException.unprocessable("invalid-module", "code and startDate are required");
        }
        String code = req.code().strip();
        if (!MODULES.contains(code) && !code.matches("^addon\\.[a-z][a-z0-9_]{1,30}$")) {
            throw ApiException.unprocessable("unknown-module", "Unknown module " + code + " (modules " + MODULES
                    + ", add-ons addon.<name>)");
        }
        if (req.endDate() != null && req.endDate().isBefore(req.startDate())) {
            throw ApiException.unprocessable("invalid-period", "endDate (last day) is before startDate");
        }
        String basis = req.quantityBasis() == null ? "PEPM" : req.quantityBasis();
        if (!BASES.contains(basis)) {
            throw ApiException.unprocessable("invalid-module", "quantityBasis is PEPM, FLAT or USAGE");
        }
        if ((req.committedSeats() != null && req.committedSeats() < 0)
                || (req.priceOverride() != null && req.priceOverride().signum() < 0)) {
            throw ApiException.unprocessable("invalid-module", "seats and price cannot be negative");
        }
        Subscription sub = runningOn(t.id(), req.startDate()).orElseThrow(() -> ApiException.unprocessable(
                "no-subscription", "No subscription runs on " + req.startDate() + "; assign one first"));
        List<SubscriptionItem> items = store.items(t.id()).stream()
                .filter(i -> i.subscriptionId().equals(sub.id())).toList();
        for (List<String> alternatives : REQUIRES.getOrDefault(code, List.of())) {
            boolean met = alternatives.stream().anyMatch(a -> activeOn(items, a, req.startDate())
                    || store.isBaseline(a, req.startDate(), req.startDate().plusDays(1)));
            if (!met) {
                throw ApiException.unprocessable("module-dependency", "Module " + code + " needs one of "
                        + alternatives + " on " + req.startDate());
            }
        }
        UUID op = operator();
        try {
            if (!CORE.equals(code) && items.stream().noneMatch(i -> CORE.equals(i.itemCode()))) {
                store.insertItem(t.id(), new SubscriptionItem(null, sub.id(), CORE, "FLAT", sub.startDate(), null,
                        null, "VND", null), op);
            }
            store.insertItem(t.id(), new SubscriptionItem(null, sub.id(), code, basis, req.startDate(), req.endDate(),
                    req.priceOverride(), "VND", req.committedSeats()), op);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.unprocessable("module-overlap", "Module " + code
                    + " is already subscribed for part of that period; end it first");
        }
        changed(new EntitlementsChanged(t.id(), null, "SUBSCRIPTION", sub.id(), List.of("module." + code),
                req.startDate()));
        return tenant(t.id());
    }

    /**
     * Ends a module on {@code lastDay} (US-SAAS-007): its data is never deleted; the module only stops being entitled
     * (read-only through {@code @Entitled}). {@code core} cannot be ended, nor a module another running one needs
     * without a baseline alternative.
     */
    @PlatformTransactional
    public TenantCommercialView endModule(UUID tenantId, UUID itemId, LocalDate lastDay) {
        Tenant t = openTenant(tenantId);
        List<SubscriptionItem> all = store.items(t.id());
        SubscriptionItem item = all.stream().filter(i -> i.id().equals(itemId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("module", itemId));
        if (CORE.equals(item.itemCode())) {
            throw ApiException.unprocessable("core-mandatory", "The core module is mandatory and never ends alone");
        }
        if (lastDay == null || lastDay.isBefore(item.startDate())) {
            throw ApiException.unprocessable("invalid-period", "lastDay must be on or after " + item.startDate());
        }
        if (item.endDate() != null && !lastDay.isBefore(item.endDate())) {
            throw ApiException.unprocessable("invalid-period", "The module already ends on " + item.endDate());
        }
        LocalDate after = lastDay.plusDays(1);
        List<SubscriptionItem> remaining = all.stream().filter(i -> i.subscriptionId().equals(item.subscriptionId())
                && !i.id().equals(itemId)).toList();
        for (SubscriptionItem other : remaining) {
            if (!activeOn(List.of(other), other.itemCode(), after)) {
                continue;
            }
            for (List<String> alternatives : REQUIRES.getOrDefault(other.itemCode(), List.of())) {
                boolean met = alternatives.stream().anyMatch(a -> (!a.equals(item.itemCode())
                        && activeOn(remaining, a, after)) || store.isBaseline(a, after, after.plusDays(1)));
                if (!met) {
                    throw ApiException.unprocessable("module-dependency", "Module " + other.itemCode()
                            + " still needs " + item.itemCode());
                }
            }
        }
        store.endItem(t.id(), itemId, lastDay);
        changed(new EntitlementsChanged(t.id(), null, "SUBSCRIPTION", item.subscriptionId(),
                List.of("module." + item.itemCode()), after));
        return tenant(t.id());
    }

    private static boolean activeOn(List<SubscriptionItem> items, String code, LocalDate day) {
        return items.stream().anyMatch(i -> i.itemCode().equals(code) && !i.startDate().isAfter(day)
                && (i.endDate() == null || !i.endDate().isBefore(day)));
    }

    private java.util.Optional<Subscription> runningOn(UUID tenantId, LocalDate day) {
        return store.subscriptions(tenantId, false).stream()
                .filter(s -> Set.of("TRIAL", "ACTIVE", "PAST_DUE").contains(s.status()))
                .filter(s -> !s.startDate().isAfter(day) && (s.endDate() == null || !s.endDate().isBefore(day)))
                .findFirst();
    }

    /** 37.0000 → 37, 2.5000 → 2.5: quantities are counts or exact decimals, never scientific notation. */
    private static BigDecimal plain(BigDecimal v) {
        BigDecimal s = v.stripTrailingZeros();
        return s.scale() < 0 ? s.setScale(0) : s;
    }

    private Tenant openTenant(UUID tenantId) {
        Tenant t = store.tenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        if (CLOSED.contains(t.state())) {
            throw ApiException.conflict("tenant-closed", "Tenant " + t.slug() + " is " + t.state());
        }
        return t;
    }

    private void changed(EntitlementsChanged event) {
        outbox.publish(event);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    entitlements.evict(event.tenantId());
                }
            });
        }
    }

    private static UUID operator() {
        UUID op = PlatformContext.operatorId();
        if (op == null) {
            throw new IllegalStateException("Commercial changes run for a signed-in operator only");
        }
        return op;
    }
}
