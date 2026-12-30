package vn.yourhrm.saas.internal.application.toggle;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.cache.CacheInvalidation;
import vn.yourhrm.saas.internal.application.cache.CacheInvalidationBus;
import vn.yourhrm.saas.internal.domain.flag.FlagRules;
import vn.yourhrm.saas.internal.domain.flag.FlagRules.Decision;
import vn.yourhrm.saas.internal.domain.flag.FlagRules.Flag;
import vn.yourhrm.saas.internal.domain.flag.FlagRules.Target;
import vn.yourhrm.saas.internal.domain.flag.FlagRules.TenantSide;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.ops.FlagStore;
import vn.yourhrm.saas.internal.infra.ops.FlagStore.FlagRow;
import vn.yourhrm.saas.internal.infra.ops.FlagStore.TargetRow;
import vn.yourhrm.saas.internal.infra.ops.ToggleStore;
import vn.yourhrm.saas.internal.infra.ops.ToggleStore.Ring;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.common.toggle.FeatureToggles;

/**
 * Feature flags and kill-switches (BR-SAAS-009), built over the P1 calculation toggles of US-SAAS-072 (NFR-SAAS-015).
 * A flag is declared in configuration ({@link ToggleCatalogue}: rings, announced date, opt-in) and/or by an operator
 * in {@code saas.feature_flag} (adds global, plan and percentage scopes and the kill-switch; a row replaces the
 * configuration of the same key). Operators may also set a tenant rule: on, off, or on for named user groups (Core
 * role codes). The decision is {@link FlagRules#decide}. Every operator change is in the platform audit chain; each
 * instance evicts its cache on the invalidation bus and expires it after {@code yhrm.saas.toggles.ttl} (30 s), so a
 * change is in force within 60 s without a deployment.
 */
@Service
@EnableConfigurationProperties(ToggleCatalogue.class)
public class FeatureToggleService implements FeatureToggles {

    public static final Set<String> RINGS = Set.of("PILOT", "EARLY", "GENERAL");
    public static final String DEFAULT_RING = "GENERAL";
    static final Set<String> MODULES = Set.of("saas", "core", "hr", "ppl", "att", "pay", "rec");

    /** How a flag stands for one tenant; {@code reason} is a {@link FlagRules} reason code. */
    public record ToggleView(String key, String module, String descriptionVi, String descriptionEn, List<String> rings,
            LocalDate effectiveFrom, boolean optInAllowed, boolean optedIn, boolean on, String reason,
            boolean killed, List<String> userGroups) {
    }

    public record TenantToggles(UUID tenantId, String ring, String ringReason, List<ToggleView> toggles) {
    }

    /** A flag as the operator manages it. */
    public record FlagView(String key, String module, String descriptionVi, String descriptionEn,
            boolean enabledGlobally, List<String> rings, List<String> plans, LocalDate effectiveFrom, boolean optIn,
            int rolloutPercent, boolean killed, String killReason, String source, String status, Integer version,
            List<TargetRow> targets, boolean overridesConfig, Map<UUID, List<String>> unmatchedGroups) {
    }

    /** The operator's change of a flag (create or update); {@code version} required on update. */
    public record FlagChange(String key, String module, String descriptionVi, String descriptionEn,
            Boolean enabledGlobally, List<String> rings, List<String> plans, LocalDate effectiveFrom, Boolean optIn,
            Integer rolloutPercent, String status, Integer version, String reason) {
    }

    public record TargetChange(Boolean enabled, List<String> userGroups, String reason) {
    }

    private record State(String ring, String planCode, Map<String, Boolean> choices, Map<String, Target> targets) {
    }

    private final ToggleCatalogue catalogue;
    private final ToggleStore store;
    private final FlagStore flags;
    private final PlatformAudit audit;
    private final BusinessClock clock;
    private final ObjectProvider<CacheInvalidationBus> bus;
    private final ObjectProvider<TenantUserDirectory> directory;
    private final TransactionTemplate readTx;
    private final Cache<UUID, State> cache;
    private final Cache<String, Map<String, Flag>> definitions;
    private final Cache<String, Set<String>> userGroups;

    public FeatureToggleService(ToggleCatalogue catalogue, ToggleStore store, FlagStore flags, PlatformAudit audit,
            BusinessClock clock, ObjectProvider<CacheInvalidationBus> bus,
            ObjectProvider<TenantUserDirectory> directory, @Qualifier(SaasDb.TX) PlatformTransactionManager tx,
            @Value("${yhrm.saas.toggles.ttl:30s}") Duration ttl) {
        this.catalogue = catalogue;
        this.store = store;
        this.flags = flags;
        this.audit = audit;
        this.clock = clock;
        this.bus = bus;
        this.directory = directory;
        this.readTx = new TransactionTemplate(tx);
        this.readTx.setReadOnly(true);
        this.cache = Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(ttl).build();
        this.definitions = Caffeine.newBuilder().maximumSize(1).expireAfterWrite(ttl).build();
        this.userGroups = Caffeine.newBuilder().maximumSize(50_000).expireAfterWrite(ttl).build();
    }

    @Override
    public boolean isOn(String key) {
        if (TenantContext.optional().isEmpty()) {
            return false;
        }
        TenantContext ctx = TenantContext.current();
        Map<String, Flag> defs = definitions.get("all", k -> readTx.execute(s -> merged(flags.flagRows())));
        Flag f = defs.get(key);
        if (f == null) {
            return false;
        }
        State s = cache.get(ctx.tenantId(), t -> readTx.execute(st -> new State(
                store.ring().map(Ring::ring).orElse(DEFAULT_RING), flags.planCode(clock.today()).orElse(null),
                store.choices(), flags.targets())));
        return decide(f, ctx.tenantId(), s, () -> groupsOf(ctx)).on();
    }

    /** The flags as they stand for the bound tenant (and its signed-in user, for group rules). */
    @SaasTransactional(readOnly = true)
    public TenantToggles mine() {
        TenantContext ctx = TenantContext.current();
        Ring r = store.ring().orElse(null);
        State s = new State(r == null ? DEFAULT_RING : r.ring(), flags.planCode(clock.today()).orElse(null),
                store.choices(), flags.targets());
        // D-dev3-03: the tenant sees (and may choose) only the flags open to early opt-in
        Map<String, Flag> optIn = new TreeMap<>();
        merged(flags.flagRows()).forEach((k, f) -> {
            if (f.optIn()) {
                optIn.put(k, f);
            }
        });
        return toggles(ctx.tenantId(), r, s, optIn, () -> groupsOf(ctx));
    }

    /** Early opt-in (or withdrawal of it) of the bound tenant. */
    @SaasTransactional
    public TenantToggles choose(String key, boolean optIn) {
        Flag d = merged(flags.flagRows()).get(key);
        if (d == null) {
            throw ApiException.notFound("toggle", key);
        }
        if (!d.optIn()) {
            throw ApiException.unprocessable("opt-in-not-allowed",
                    "Toggle " + key + " follows the release rings and its announced date only");
        }
        UUID tenant = TenantContext.current().tenantId();
        store.choose(tenant, key, optIn, TenantContext.current().userAccountId());
        changed(new CacheInvalidation(CacheInvalidation.Kind.TOGGLES, tenant));
        return mine();
    }

    // ---------------------------------------------------------------- operator: rings and tenant view

    @PlatformTransactional(readOnly = true)
    public TenantToggles ofTenant(UUID tenantId) {
        requireTenant(tenantId);
        Ring r = store.ringOf(tenantId).orElse(null);
        State s = new State(r == null ? DEFAULT_RING : r.ring(), flags.planCodeOf(tenantId, clock.today()).orElse(null),
                store.choicesOf(tenantId), flags.targetsOfTenant(tenantId));
        return toggles(tenantId, r, s, merged(flags.allFlags()), null);
    }

    @PlatformTransactional
    public TenantToggles assignRing(UUID tenantId, String ring, String reason) {
        requireTenant(tenantId);
        if (ring == null || !RINGS.contains(ring)) {
            throw ApiException.unprocessable("invalid-ring", "ring is PILOT, EARLY or GENERAL");
        }
        String why = requireReason(reason, "A reason is required to change a tenant's ring");
        String before = store.ringOf(tenantId).map(Ring::ring).orElse(DEFAULT_RING);
        store.setRing(tenantId, ring, why, PlatformContext.operatorId());
        audit.append(tenantId, "tenant.ReleaseRingChanged", Map.of("from", before, "to", ring, "reason", why));
        changed(new CacheInvalidation(CacheInvalidation.Kind.TOGGLES, tenantId));
        return ofTenant(tenantId);
    }

    // ---------------------------------------------------------------- operator: flags (BR-SAAS-009)

    /** Every flag: configured ones and operator-defined ones (incl. archived), with their tenant rules. */
    @PlatformTransactional(readOnly = true)
    public List<FlagView> flags() {
        Map<String, FlagRow> rows = new LinkedHashMap<>();
        flags.allFlags().forEach(r -> rows.put(r.flag().key(), r));
        Map<String, Flag> keys = new TreeMap<>(configured());
        rows.forEach((k, r) -> keys.put(k, r.flag()));
        List<FlagView> out = new ArrayList<>();
        keys.forEach((k, f) -> out.add(view(f, rows.get(k))));
        return out;
    }

    @PlatformTransactional(readOnly = true)
    public FlagView flag(String key) {
        FlagRow row = flags.flag(key, false).orElse(null);
        Flag f = row != null ? row.flag() : configured().get(key);
        if (f == null) {
            throw ApiException.notFound("feature flag", key);
        }
        return view(f, row);
    }

    /**
     * Creates or changes a flag. A configured toggle edited for the first time is copied into a row (its config then
     * no longer applies). {@code version} must match the row's (409 otherwise).
     */
    @PlatformTransactional
    public FlagView save(FlagChange c) {
        if (c == null || c.key() == null || !c.key().matches("^[a-z]+(\\.[a-z0-9_]+)+$")) {
            throw ApiException.unprocessable("invalid-key", "A flag key is lower case, dotted: module.feature_name");
        }
        String why = requireReason(c.reason(), "A reason is required to change a feature flag");
        FlagRow row = flags.flag(c.key(), true).orElse(null);
        Flag base = row != null ? row.flag() : configured().get(c.key());
        Flag next = apply(base, c);
        UUID op = PlatformContext.operatorId();
        String status = c.status() == null ? (row == null ? "ACTIVE" : row.status()) : c.status();
        if (!Set.of("ACTIVE", "ARCHIVED").contains(status)) {
            throw ApiException.unprocessable("invalid-status", "status is ACTIVE or ARCHIVED");
        }
        if (row == null) {
            flags.insert(next, op);
            if ("ARCHIVED".equals(status)) {
                flags.update(next, status, 1, op);
            }
        } else {
            if (c.version() == null || c.version() != row.version()) {
                throw ApiException.conflict("stale-version", "The flag changed meanwhile; reload it");
            }
            if (!flags.update(next, status, row.version(), op)) {
                throw ApiException.conflict("stale-version", "The flag changed meanwhile; reload it");
            }
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("flag_key", next.key());
        d.put("created", row == null);
        d.put("enabled_globally", next.enabledGlobally());
        d.put("rings", next.rings());
        d.put("plans", next.plans());
        d.put("effective_from", String.valueOf(next.effectiveFrom()));
        d.put("opt_in", next.optIn());
        d.put("rollout_percent", next.rolloutPercent());
        d.put("status", status);
        d.put("reason", why);
        audit.append(null, "flag.FlagChanged", d);
        changed(new CacheInvalidation(CacheInvalidation.Kind.FLAGS, null));
        return flag(next.key());
    }

    /**
     * D-dev3-02: removes the operator row of a CONFIGURED toggle, so the configuration applies again (tenant rules
     * stay). A flag that exists only in the database is archived instead (409 {@code flag-not-overriding}).
     */
    @PlatformTransactional
    public FlagView resetToConfig(String key, String reason) {
        String why = requireReason(reason, "A reason is required to go back to the configured default");
        FlagRow row = flags.flag(key, true).orElse(null);
        if (row == null || !configured().containsKey(key)) {
            throw ApiException.conflict("flag-not-overriding",
                    "Only a flag that overrides a configured toggle can go back to the configuration");
        }
        flags.delete(key);
        audit.append(null, "flag.FlagResetToConfig", Map.of("flag_key", key, "reason", why,
                "previous_version", row.version()));
        changed(new CacheInvalidation(CacheInvalidation.Kind.FLAGS, null));
        return flag(key);
    }

    /** Kill-switch on / off: off everywhere at once, whatever the other rules say. Needs a reason. */
    @PlatformTransactional
    public FlagView kill(String key, boolean killed, String reason) {
        String why = requireReason(reason, "A reason is required to use the kill-switch");
        FlagRow row = flags.flag(key, true).orElse(null);
        if (row == null) {
            Flag cfg = configured().get(key);
            if (cfg == null) {
                throw ApiException.notFound("feature flag", key);
            }
            flags.insert(cfg, PlatformContext.operatorId());
        }
        flags.kill(key, killed, why, PlatformContext.operatorId());
        audit.append(null, killed ? "flag.KillSwitchOn" : "flag.KillSwitchOff", Map.of("flag_key", key,
                "reason", why));
        changed(new CacheInvalidation(CacheInvalidation.Kind.FLAGS, null));
        return flag(key);
    }

    /** A tenant rule: on, off, or on for the user groups named (role codes). */
    @PlatformTransactional
    public TenantToggles setTarget(UUID tenantId, String key, TargetChange c) {
        requireTenant(tenantId);
        requireKnown(key);
        if (c == null || c.enabled() == null) {
            throw ApiException.unprocessable("enabled-required", "Say whether the flag is on or off for the tenant");
        }
        String why = requireReason(c.reason(), "A reason is required for a tenant rule");
        Set<String> groups = new LinkedHashSet<>();
        if (c.userGroups() != null) {
            for (String g : c.userGroups()) {
                if (g != null && !g.isBlank()) {
                    groups.add(g.strip());
                }
            }
        }
        if (!c.enabled() && !groups.isEmpty()) {
            throw ApiException.unprocessable("groups-only-when-on", "User groups narrow an ON rule only");
        }
        flags.setTarget(tenantId, key, new Target(c.enabled(), groups, why), PlatformContext.operatorId());
        audit.append(tenantId, "flag.TenantRuleSet", Map.of("flag_key", key, "enabled", c.enabled(),
                "user_groups", List.copyOf(groups), "reason", why));
        changed(new CacheInvalidation(CacheInvalidation.Kind.TOGGLES, tenantId));
        return ofTenant(tenantId);
    }

    @PlatformTransactional
    public TenantToggles removeTarget(UUID tenantId, String key, String reason) {
        requireTenant(tenantId);
        String why = requireReason(reason, "A reason is required to remove a tenant rule");
        if (flags.removeTarget(tenantId, key)) {
            audit.append(tenantId, "flag.TenantRuleRemoved", Map.of("flag_key", key, "reason", why));
            changed(new CacheInvalidation(CacheInvalidation.Kind.TOGGLES, tenantId));
        }
        return ofTenant(tenantId);
    }

    public void evict(UUID tenantId) {
        cache.invalidate(tenantId);
        userGroups.asMap().keySet().removeIf(k -> k.startsWith(tenantId + ":"));
    }

    public void evictAll() {
        cache.invalidateAll();
        definitions.invalidateAll();
        userGroups.invalidateAll();
    }

    // ---------------------------------------------------------------- helpers

    private Map<String, Flag> configured() {
        Map<String, Flag> out = new TreeMap<>();
        catalogue.definitions().forEach((k, d) -> out.put(k, new Flag(k, d.module(), d.descriptionVi(),
                d.descriptionEn(), false, d.rings(), List.of(), d.effectiveFrom(), d.optIn(), 0, false, null,
                "CONFIG")));
        return out;
    }

    /** Configured toggles, replaced by the operator rows of the same key; an ARCHIVED row hides the key. */
    private Map<String, Flag> merged(List<FlagRow> rows) {
        Map<String, Flag> out = configured();
        rows.forEach(r -> {
            if ("ACTIVE".equals(r.status())) {
                out.put(r.flag().key(), r.flag());
            } else {
                out.remove(r.flag().key());
            }
        });
        return out;
    }

    private Decision decide(Flag f, UUID tenantId, State s, Supplier<Set<String>> groups) {
        return FlagRules.decide(f, new TenantSide(tenantId, s.ring(), s.planCode(),
                Boolean.TRUE.equals(s.choices().get(f.key())), s.targets().get(f.key())), clock.today(), groups);
    }

    private TenantToggles toggles(UUID tenantId, Ring r, State s, Map<String, Flag> defs,
            Supplier<Set<String>> groups) {
        List<ToggleView> out = new ArrayList<>();
        defs.forEach((k, f) -> {
            Decision d = decide(f, tenantId, s, groups);
            Target t = s.targets().get(k);
            out.add(new ToggleView(k, f.module(), f.descriptionVi(), f.descriptionEn(), f.rings(), f.effectiveFrom(),
                    f.optIn(), f.optIn() && Boolean.TRUE.equals(s.choices().get(k)), d.on(), d.reason(), f.killed(),
                    t == null ? List.of() : List.copyOf(t.userGroups())));
        });
        return new TenantToggles(tenantId, s.ring(), r == null ? null : r.reason(), out);
    }

    private Set<String> groupsOf(TenantContext ctx) {
        if (ctx.userAccountId() == null || directory.getIfAvailable() == null) {
            return null;
        }
        return userGroups.get(ctx.tenantId() + ":" + ctx.userAccountId(), k -> directory.getObject()
                .find(ctx.tenantId(), ctx.userAccountId()).map(TenantUserDirectory.DirectoryUser::roleCodes)
                .orElse(Set.of()));
    }

    private FlagView view(Flag f, FlagRow row) {
        List<TargetRow> targets = flags.targetsOf(f.key());
        return new FlagView(f.key(), f.module(), f.descriptionVi(), f.descriptionEn(), f.enabledGlobally(), f.rings(),
                f.plans(), f.effectiveFrom(), f.optIn(), f.rolloutPercent(), f.killed(), f.killReason(), f.source(),
                row == null ? "ACTIVE" : row.status(), row == null ? null : row.version(), targets,
                row != null && configured().containsKey(f.key()), unmatched(targets));
    }

    /**
     * D-dev3-01: user groups (Core role codes) of the tenant rules that no user of that tenant holds (a role deleted or
     * renamed): the rule then matches no one and the console says so. Empty when the directory is not available.
     */
    private Map<UUID, List<String>> unmatched(List<TargetRow> targets) {
        TenantUserDirectory dir = directory.getIfAvailable();
        Map<UUID, List<String>> out = new LinkedHashMap<>();
        if (dir == null) {
            return out;
        }
        for (TargetRow t : targets) {
            Set<String> groups = t.target().userGroups();
            if (groups == null || groups.isEmpty()) {
                continue;
            }
            Set<String> held = new java.util.HashSet<>();
            try {
                TenantContext.callWith(new TenantContext(t.tenantId(), null, null, null, null), () -> {
                    dir.withIdentity(t.tenantId()).forEach(u -> held.addAll(u.roleCodes()));
                    return null;
                });
            } catch (Exception ex) {
                continue;
            }
            List<String> missing = groups.stream().filter(gr -> !held.contains(gr)).sorted().toList();
            if (!missing.isEmpty()) {
                out.put(t.tenantId(), missing);
            }
        }
        return out;
    }

    private static Flag apply(Flag base, FlagChange c) {
        String module = c.module() != null ? c.module().strip().toLowerCase() : base == null ? null : base.module();
        if (module == null || !MODULES.contains(module)) {
            throw ApiException.unprocessable("invalid-module", "module is one of " + MODULES);
        }
        String vi = c.descriptionVi() != null ? c.descriptionVi().strip() : base == null ? null : base.descriptionVi();
        String en = c.descriptionEn() != null ? c.descriptionEn().strip() : base == null ? null : base.descriptionEn();
        if (vi == null || vi.isBlank() || en == null || en.isBlank()) {
            throw ApiException.unprocessable("description-required", "Describe the flag in Vietnamese and English");
        }
        List<String> rings = c.rings() != null ? c.rings() : base == null ? List.of() : base.rings();
        if (!RINGS.containsAll(rings)) {
            throw ApiException.unprocessable("invalid-ring", "rings are PILOT, EARLY or GENERAL");
        }
        List<String> plans = c.plans() != null ? c.plans().stream().map(String::strip).filter(p -> !p.isEmpty())
                .map(String::toUpperCase).distinct().toList() : base == null ? List.of() : base.plans();
        int pct = c.rolloutPercent() != null ? c.rolloutPercent() : base == null ? 0 : base.rolloutPercent();
        if (pct < 0 || pct > 100) {
            throw ApiException.unprocessable("invalid-percent", "rolloutPercent is 0 to 100");
        }
        return new Flag(c.key(), module, vi, en,
                c.enabledGlobally() != null ? c.enabledGlobally() : base != null && base.enabledGlobally(),
                rings, plans, c.effectiveFrom() != null ? c.effectiveFrom() : base == null ? null : base.effectiveFrom(),
                c.optIn() != null ? c.optIn() : base != null && base.optIn(), pct, base != null && base.killed(),
                base == null ? null : base.killReason(), "DATABASE");
    }

    private void requireKnown(String key) {
        if (flags.flag(key, false).isEmpty() && !configured().containsKey(key)) {
            throw ApiException.notFound("feature flag", key);
        }
    }

    private void requireTenant(UUID tenantId) {
        if (!store.tenantExists(tenantId)) {
            throw ApiException.notFound("tenant", tenantId);
        }
    }

    private static String requireReason(String reason, String message) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", message);
        }
        return reason.strip();
    }

    /** Evicts on every instance once the change committed. */
    private void changed(CacheInvalidation what) {
        Runnable evict = () -> {
            if (what.kind() == CacheInvalidation.Kind.FLAGS) {
                evictAll();
            } else {
                evict(what.tenantId());
            }
            bus.ifAvailable(b -> b.broadcast(what));
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evict.run();
                }
            });
        } else {
            evict.run();
        }
    }
}
