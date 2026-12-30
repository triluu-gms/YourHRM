package vn.yourhrm.saas.internal.application.billing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.billing.InvoiceService.Quote;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService;
import vn.yourhrm.saas.internal.application.platform.CommercialAdminService.AssignSubscription;
import vn.yourhrm.saas.internal.application.tenant.TenantLifecycleService;
import vn.yourhrm.saas.internal.domain.billing.BillingPeriods;
import vn.yourhrm.saas.internal.domain.billing.BillingPeriods.Period;
import vn.yourhrm.saas.internal.domain.billing.InvoiceCalculator.Item;
import vn.yourhrm.saas.internal.domain.billing.InvoiceCalculator.Sub;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle.Status;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.PlanVersionRow;
import vn.yourhrm.saas.internal.infra.billing.CatalogueStore.Redemption;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore.Subscription;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore.SubscriptionItem;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Plan / billing-cycle change with proration (BR-SAAS-011, US-SAAS-007):
 * <ul>
 *   <li>An <b>upgrade</b> (the new plan costs at least as much per month for the tenant's seats) takes effect today:
 *       the running subscription ends yesterday and the new one starts today, so the invoice of the current period
 *       bills each plan for its days (prorated, D-dev1-04). A trial converted to a paid plan is an upgrade and the
 *       tenant goes TRIAL → ACTIVE (BR-SAAS-005).</li>
 *   <li>A <b>downgrade</b> or a billing-cycle change takes effect at the start of the next billing period.</li>
 *   <li>Module items of the old subscription that the new plan still contains move over with their contract price;
 *       modules the new plan adds get list-price items; dropped modules end (their data turns read-only, never
 *       deleted, BR-SAAS-011).</li>
 * </ul>
 * The preview prices the current period as it is and as it would be, and one full month before / after, so the
 * Tenant Owner sees the prorated difference before confirming.
 */
@Service
public class PlanChangeService {

    public record ChangeInput(UUID planVersionId, String billingCycle, Integer committedSeats,
            LocalDate effectiveDate) {
    }

    public record PlanOption(UUID planVersionId, String planCode, String nameVi, String nameEn, int version,
            List<String> modules, String limits, String supportLevel, boolean current) {
    }

    public record SubscriptionView(UUID tenantId, Subscription current, List<SubscriptionItem> items,
            Subscription scheduled, List<PlanOption> plans, List<Redemption> promotions) {
    }

    public record Preview(String mode, LocalDate effectiveDate, String fromPlan, String toPlan, String fromCycle,
            String toCycle, Quote currentPeriod, Quote changedPeriod, BigDecimal proratedDifference,
            BigDecimal monthlyBefore, BigDecimal monthlyAfter, List<String> reductions,
            LocalDate reductionsEffectiveDate) {
    }

    private static final Set<String> RUNNING = Set.of("TRIAL", "ACTIVE", "PAST_DUE");

    private final CommercialStore commercial;
    private final CommercialAdminService admin;
    private final CatalogueStore catalogue;
    private final InvoiceService invoices;
    private final TenantLifecycleService lifecycle;
    private final TrialService trials;
    private final PlatformAudit audit;
    private final BillingNotices notices;
    private final BusinessClock clock;
    private final JsonMapper json;

    public PlanChangeService(CommercialStore commercial, CommercialAdminService admin, CatalogueStore catalogue,
            InvoiceService invoices, TenantLifecycleService lifecycle, TrialService trials, PlatformAudit audit,
            BillingNotices notices, BusinessClock clock, JsonMapper json) {
        this.trials = trials;
        this.commercial = commercial;
        this.admin = admin;
        this.catalogue = catalogue;
        this.invoices = invoices;
        this.lifecycle = lifecycle;
        this.audit = audit;
        this.notices = notices;
        this.clock = clock;
        this.json = json;
    }

    @PlatformTransactional(readOnly = true)
    public SubscriptionView subscription(UUID tenantId) {
        LocalDate today = clock.today();
        List<Subscription> subs = commercial.subscriptions(tenantId, false);
        Subscription current = running(subs, today);
        Subscription scheduled = subs.stream().filter(s -> RUNNING.contains(s.status()) && s.startDate().isAfter(today))
                .reduce((a, b) -> b).orElse(null);
        List<SubscriptionItem> items = current == null ? List.of() : commercial.items(tenantId).stream()
                .filter(i -> i.subscriptionId().equals(current.id()))
                .filter(i -> i.endDate() == null || !i.endDate().isBefore(today)).toList();
        List<PlanOption> plans = new ArrayList<>();
        for (CatalogueStore.Plan p : catalogue.plans()) {
            if (!p.active()) {
                continue;
            }
            for (PlanVersionRow v : catalogue.versions(p.id())) {
                if ("PUBLISHED".equals(v.status()) && !v.validFrom().isAfter(today)
                        && (v.validTo() == null || v.validTo().isAfter(today))) {
                    plans.add(new PlanOption(v.id(), p.code(), p.nameVi(), p.nameEn(), v.version(), modules(v),
                            v.limits(), v.supportLevel(), current != null && current.planVersionId().equals(v.id())));
                }
            }
        }
        return new SubscriptionView(tenantId, current, items, scheduled, plans, catalogue.redemptions(tenantId));
    }

    @PlatformTransactional(readOnly = true)
    public Preview preview(UUID tenantId, ChangeInput in, boolean operator) {
        return plan(tenantId, in, operator).preview();
    }

    /** Applies the change; {@code actorNote} names who asked (tenant user id or operator) in the audit. */
    @PlatformTransactional
    public Preview apply(UUID tenantId, ChangeInput in, boolean operator, String actorNote) {
        Plan p = plan(tenantId, in, operator);
        LocalDate eff = p.preview().effectiveDate();
        boolean trial = "TRIAL".equals(p.current().status());
        admin.assign(tenantId, new AssignSubscription(p.target().id(), p.cycle(), eff, p.newEnd(),
                p.seats(), false));
        Subscription created = commercial.subscriptions(tenantId, false).stream()
                .filter(s -> s.planVersionId().equals(p.target().id()) && s.startDate().equals(eff)
                        && !"CANCELLED".equals(s.status()))
                .findFirst().orElseThrow();
        for (SubscriptionItem i : p.newItems()) {
            commercial.insertItem(tenantId, new SubscriptionItem(null, created.id(), i.itemCode(), i.quantityBasis(),
                    i.startDate(), i.endDate(), i.priceOverrideAmount(), "VND", i.committedSeats()),
                    vn.yourhrm.shared.common.tenancy.PlatformContext.operatorId());
        }
        UUID book = commercial.priceBookOf(tenantId, p.current().id());
        if (book != null) {
            commercial.setPriceBook(tenantId, created.id(), book);
        }
        if (trial) {
            trials.converted(tenantId);
        }
        if (trial && TenantLifecycle.TRIAL.equals(commercial.tenant(tenantId).orElseThrow().state())) {
            lifecycle.transition(tenantId, new Status(TenantLifecycle.ACTIVE, null),
                    "Trial converted to the paid plan " + p.target().planCode(), true);
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("mode", p.preview().mode());
        detail.put("from", p.preview().fromPlan() + "/" + p.preview().fromCycle());
        detail.put("to", p.preview().toPlan() + "/" + p.preview().toCycle());
        detail.put("effectiveDate", eff.toString());
        detail.put("requestedBy", actorNote);
        audit.record("PLAN_CHANGED", tenantId, detail);
        return p.preview();
    }

    private record Plan(Subscription current, PlanVersionRow target, String cycle, Integer seats,
            List<SubscriptionItem> newItems, Preview preview, LocalDate newEnd) {
    }

    private Plan plan(UUID tenantId, ChangeInput in, boolean operator) {
        if (in == null || in.planVersionId() == null) {
            throw ApiException.unprocessable("invalid-plan-change", "planVersionId is required");
        }
        LocalDate today = clock.today();
        List<Subscription> subs = commercial.subscriptions(tenantId, false);
        Subscription cur = running(subs, today);
        if (cur == null) {
            // an expired trial converts too (BR-SAAS-005): its trial subscription ended
            cur = subs.stream().filter(s -> "TRIAL".equals(s.status()) && s.endDate() != null
                    && s.endDate().isBefore(today)).findFirst().orElse(null);
        }
        if (cur == null) {
            throw ApiException.unprocessable("no-subscription", "The tenant has no running subscription to change");
        }
        PlanVersionRow target = catalogue.version(in.planVersionId())
                .filter(v -> "PUBLISHED".equals(v.status()) && !v.validFrom().isAfter(today)
                        && (v.validTo() == null || v.validTo().isAfter(today)))
                .orElseThrow(() -> ApiException.unprocessable("plan-not-on-sale",
                        "The plan version is not on sale today"));
        String cycle = in.billingCycle() == null ? cur.billingCycle() : in.billingCycle();
        if (!Set.of("MONTHLY", "QUARTERLY", "ANNUAL").contains(cycle)) {
            throw ApiException.unprocessable("invalid-plan-change", "billingCycle is MONTHLY, QUARTERLY or ANNUAL");
        }
        Integer seats = in.committedSeats() == null ? cur.committedSeats() : in.committedSeats();
        if (seats != null && seats < 0) {
            throw ApiException.unprocessable("invalid-plan-change", "committedSeats cannot be negative");
        }
        boolean samePlan = target.id().equals(cur.planVersionId());
        if (samePlan && cycle.equals(cur.billingCycle()) && java.util.Objects.equals(seats, cur.committedSeats())) {
            throw ApiException.unprocessable("no-change", "This is the current plan, cycle and seats");
        }
        // full month before / after, priced on the next month's data shape
        YearMonth next = YearMonth.from(today).plusMonths(1);
        Period nextMonth = new Period(next.atDay(1), next.atEndOfMonth());
        List<Sub> stored = invoices.subs(tenantId);
        Quote before = invoices.quote(tenantId, nextMonth, "MONTHLY", stored);
        boolean trial = "TRIAL".equals(cur.status());
        LocalDate newEnd = trial ? null : cur.endDate();
        List<SubscriptionItem> probeItems = items(tenantId, cur, target, next.atDay(1), newEnd);
        Quote after = invoices.quote(tenantId, nextMonth, "MONTHLY",
                hypothetical(stored, cur, target, next.atDay(1), seats, probeItems, newEnd));
        // D-dev1-12: an upgrade costs at least as much AND takes nothing away (module, feature, limit); a change that
        // adds and removes modules is split: the additions from today, the removals at the end of the period
        PlanVersionRow curVersion = catalogue.version(cur.planVersionId()).orElseThrow();
        List<String> reductions = trial ? List.of() : reductions(curVersion, target);
        List<String> removedModules = trial ? List.of() : modules(curVersion).stream()
                .filter(m -> !modules(target).contains(m)).toList();
        boolean addsModules = modules(target).stream().anyMatch(m -> !modules(curVersion).contains(m));
        boolean sameCycle = cycle.equals(cur.billingCycle());
        boolean upgrade = trial || (sameCycle && after.subtotal().compareTo(before.subtotal()) >= 0
                && reductions.isEmpty());
        boolean mixed = !trial && sameCycle && !upgrade && addsModules && !removedModules.isEmpty();
        String mode = trial ? "TRIAL_CONVERSION" : !sameCycle ? "CYCLE_CHANGE"
                : upgrade ? "UPGRADE" : mixed ? "MIXED" : "DOWNGRADE";
        LocalDate periodEnd = BillingPeriods.nextPeriodStart(cur.billingCycle(), today);
        LocalDate eff = upgrade || mixed ? today : periodEnd;
        if (operator && in.effectiveDate() != null) {
            if (in.effectiveDate().isBefore(today.withDayOfMonth(1))) {
                throw ApiException.unprocessable("invalid-plan-change", "The effective date cannot be in a closed month");
            }
            eff = in.effectiveDate();
        }
        if (trial) {
            eff = today;
        }
        List<SubscriptionItem> newItems = new ArrayList<>(items(tenantId, cur, target, eff, newEnd));
        if (mixed) {
            // removed modules run on (at their price) until the period ends, then become read-only (BR-011)
            LocalDate lastDay = periodEnd.minusDays(1);
            for (SubscriptionItem i : commercial.items(tenantId)) {
                if (i.subscriptionId().equals(cur.id()) && removedModules.contains(i.itemCode())
                        && (i.endDate() == null || !i.endDate().isBefore(eff))) {
                    newItems.add(new SubscriptionItem(null, null, i.itemCode(), i.quantityBasis(), eff,
                            i.endDate() == null || i.endDate().isAfter(lastDay) ? lastDay : i.endDate(),
                            i.priceOverrideAmount(), "VND", i.committedSeats()));
                }
            }
        }
        Period period = BillingPeriods.period(cur.billingCycle(), eff);
        Quote current = invoices.quote(tenantId, period, cur.billingCycle(), stored);
        Quote changed = invoices.quote(tenantId, period, cur.billingCycle(),
                hypothetical(stored, cur, target, eff, seats, newItems, newEnd));
        PlanVersionRow from = catalogue.version(cur.planVersionId()).orElseThrow();
        Preview preview = new Preview(mode, eff, from.planCode() + " v" + from.version(),
                target.planCode() + " v" + target.version(), cur.billingCycle(), cycle, current, changed,
                changed.total().subtract(current.total()), before.subtotal(), after.subtotal(), reductions,
                reductions.isEmpty() ? null : mixed || !upgrade ? (mixed ? periodEnd : eff) : null);
        return new Plan(cur, target, cycle, seats, newItems, preview, newEnd);
    }

    /** The items of the new subscription from {@code eff}: kept modules with their contract price, new modules. */
    private List<SubscriptionItem> items(UUID tenantId, Subscription cur, PlanVersionRow target, LocalDate eff,
            LocalDate newEnd) {
        boolean trial = "TRIAL".equals(cur.status());
        List<String> modules = modules(target);
        List<SubscriptionItem> old = commercial.items(tenantId).stream()
                .filter(i -> i.subscriptionId().equals(cur.id()))
                .filter(i -> trial || i.endDate() == null || !i.endDate().isBefore(eff)).toList();
        List<SubscriptionItem> out = new ArrayList<>();
        for (SubscriptionItem i : old) {
            if (modules.contains(i.itemCode()) || i.itemCode().startsWith("addon.")) {
                out.add(new SubscriptionItem(null, null, i.itemCode(), i.quantityBasis(),
                        i.startDate().isAfter(eff) ? i.startDate() : eff, trial ? newEnd : i.endDate(),
                        i.priceOverrideAmount(), "VND", i.committedSeats()));
            }
        }
        for (String m : modules) {
            if (out.stream().noneMatch(i -> i.itemCode().equals(m))) {
                out.add(new SubscriptionItem(null, null, m, "core".equals(m) ? "FLAT" : "PEPM", eff, newEnd,
                        null, "VND", null));
            }
        }
        return out;
    }

    private static List<Sub> hypothetical(List<Sub> stored, Subscription cur, PlanVersionRow target, LocalDate eff,
            Integer seats, List<SubscriptionItem> newItems, LocalDate newEnd) {
        List<Sub> out = new ArrayList<>();
        for (Sub s : stored) {
            boolean isCurrent = s.startDate().equals(cur.startDate()) && s.planCode().equals(cur.planCode());
            if (isCurrent) {
                LocalDate lastDay = eff.minusDays(1);
                if (!lastDay.isBefore(s.startDate())) {
                    out.add(new Sub(s.planCode(), s.startDate(), lastDay, s.committedSeats(), s.items()));
                }
            } else if (s.startDate().isBefore(eff)) {
                out.add(s);   // earlier subscriptions; later ones are cancelled by the change
            }
        }
        out.add(new Sub(target.planCode(), eff, newEnd, seats, newItems.stream()
                .map(i -> new Item(i.itemCode(), i.quantityBasis(), i.startDate(), i.endDate(),
                        i.priceOverrideAmount(), i.committedSeats()))
                .toList()));
        return out;
    }

    private static Subscription running(List<Subscription> subs, LocalDate day) {
        return subs.stream().filter(s -> RUNNING.contains(s.status()))
                .filter(s -> !s.startDate().isAfter(day) && (s.endDate() == null || !s.endDate().isBefore(day)))
                .findFirst().orElse(null);
    }

    /** What the target takes away from the current version: modules, enabled features, lower limits. */
    private List<String> reductions(PlanVersionRow from, PlanVersionRow to) {
        List<String> out = new ArrayList<>();
        List<String> toModules = modules(to);
        modules(from).stream().filter(m -> !toModules.contains(m)).forEach(m -> out.add("module." + m));
        var fromFeatures = json.readTree(from.features() == null ? "{}" : from.features());
        var toFeatures = json.readTree(to.features() == null ? "{}" : to.features());
        fromFeatures.propertyNames().forEach(k -> {
            if (fromFeatures.get(k).asBoolean() && (toFeatures.get(k) == null || !toFeatures.get(k).asBoolean())) {
                out.add(k);
            }
        });
        var fromLimits = json.readTree(from.limits() == null ? "{}" : from.limits());
        var toLimits = json.readTree(to.limits() == null ? "{}" : to.limits());
        fromLimits.propertyNames().forEach(k -> {
            var t = toLimits.get(k);
            // a missing limit = unlimited, never a reduction
            if (t != null && t.isNumber() && fromLimits.get(k).isNumber()
                    && t.decimalValue().compareTo(fromLimits.get(k).decimalValue()) < 0) {
                out.add("limit." + k);
            }
        });
        return out;
    }

    private List<String> modules(PlanVersionRow v) {
        List<String> out = new ArrayList<>();
        json.readTree(v.modules()).forEach(n -> out.add(n.asString()));
        return out;
    }
}
