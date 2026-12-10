package vn.yourhrm.saas.internal.application.toggle;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.cache.CacheInvalidation;
import vn.yourhrm.saas.internal.application.cache.CacheInvalidationBus;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.ops.ToggleStore;
import vn.yourhrm.saas.internal.infra.ops.ToggleStore.Ring;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.common.toggle.FeatureToggles;

/**
 * Calculation toggles by tenant and release ring (US-SAAS-072, NFR-SAAS-015). The toggles are declared in
 * configuration ({@link ToggleCatalogue}); an operator puts a tenant into a ring (PILOT, EARLY, GENERAL; default
 * GENERAL) with a reason; a tenant may opt in early to a toggle that allows it. A toggle is on when the tenant's ring
 * is one of its rings, its announced {@code effectiveFrom} date has come, or the tenant opted in. Ring changes are
 * row-audited and written to the platform audit chain; opt-ins are row-audited under the user.
 */
@Service
@EnableConfigurationProperties(ToggleCatalogue.class)
public class FeatureToggleService implements FeatureToggles {

    public static final Set<String> RINGS = Set.of("PILOT", "EARLY", "GENERAL");
    public static final String DEFAULT_RING = "GENERAL";

    /** How a toggle stands for one tenant; {@code reason}: RING, DATE, OPT_IN or OFF. */
    public record ToggleView(String key, String module, String descriptionVi, String descriptionEn, List<String> rings,
            LocalDate effectiveFrom, boolean optInAllowed, boolean optedIn, boolean on, String reason) {
    }

    public record TenantToggles(UUID tenantId, String ring, String ringReason, List<ToggleView> toggles) {
    }

    private record State(String ring, Map<String, Boolean> choices) {
    }

    private final ToggleCatalogue catalogue;
    private final ToggleStore store;
    private final PlatformAudit audit;
    private final BusinessClock clock;
    private final ObjectProvider<CacheInvalidationBus> bus;
    private final TransactionTemplate readTx;
    private final Cache<UUID, State> cache;

    public FeatureToggleService(ToggleCatalogue catalogue, ToggleStore store, PlatformAudit audit, BusinessClock clock,
            ObjectProvider<CacheInvalidationBus> bus, @Qualifier(SaasDb.TX) PlatformTransactionManager tx,
            @Value("${yhrm.saas.toggles.ttl:30s}") Duration ttl) {
        this.catalogue = catalogue;
        this.store = store;
        this.audit = audit;
        this.clock = clock;
        this.bus = bus;
        this.readTx = new TransactionTemplate(tx);
        this.readTx.setReadOnly(true);
        this.cache = Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(ttl).build();
    }

    @Override
    public boolean isOn(String key) {
        ToggleCatalogue.Definition d = catalogue.definitions().get(key);
        if (d == null || TenantContext.optional().isEmpty()) {
            return false;
        }
        State s = cache.get(TenantContext.current().tenantId(),
                t -> readTx.execute(st -> new State(store.ring().map(Ring::ring).orElse(DEFAULT_RING),
                        store.choices())));
        return view(key, d, s.ring(), s.choices()).on();
    }

    /** The toggles as they stand for the bound tenant. */
    @SaasTransactional(readOnly = true)
    public TenantToggles mine() {
        Ring r = store.ring().orElse(null);
        return toggles(TenantContext.current().tenantId(), r, store.choices());
    }

    /** Early opt-in (or withdrawal of it) of the bound tenant. */
    @SaasTransactional
    public TenantToggles choose(String key, boolean optIn) {
        ToggleCatalogue.Definition d = catalogue.definitions().get(key);
        if (d == null) {
            throw ApiException.notFound("toggle", key);
        }
        if (!d.optIn()) {
            throw ApiException.unprocessable("opt-in-not-allowed",
                    "Toggle " + key + " follows the release rings and its announced date only");
        }
        UUID tenant = TenantContext.current().tenantId();
        store.choose(tenant, key, optIn, TenantContext.current().userAccountId());
        changed(tenant);
        return mine();
    }

    // ---------------------------------------------------------------- operator

    @PlatformTransactional(readOnly = true)
    public TenantToggles ofTenant(UUID tenantId) {
        requireTenant(tenantId);
        return toggles(tenantId, store.ringOf(tenantId).orElse(null), store.choicesOf(tenantId));
    }

    @PlatformTransactional
    public TenantToggles assignRing(UUID tenantId, String ring, String reason) {
        requireTenant(tenantId);
        if (ring == null || !RINGS.contains(ring)) {
            throw ApiException.unprocessable("invalid-ring", "ring is PILOT, EARLY or GENERAL");
        }
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required to change a tenant's ring");
        }
        String before = store.ringOf(tenantId).map(Ring::ring).orElse(DEFAULT_RING);
        store.setRing(tenantId, ring, reason.strip(), PlatformContext.operatorId());
        audit.append(tenantId, "tenant.ReleaseRingChanged", Map.of("from", before, "to", ring,
                "reason", reason.strip()));
        changed(tenantId);
        return ofTenant(tenantId);
    }

    public void evict(UUID tenantId) {
        cache.invalidate(tenantId);
    }

    public void evictAll() {
        cache.invalidateAll();
    }

    // ---------------------------------------------------------------- helpers

    private TenantToggles toggles(UUID tenantId, Ring r, Map<String, Boolean> choices) {
        String ring = r == null ? DEFAULT_RING : r.ring();
        List<ToggleView> out = new ArrayList<>();
        catalogue.definitions().forEach((k, d) -> out.add(view(k, d, ring, choices)));
        return new TenantToggles(tenantId, ring, r == null ? null : r.reason(), out);
    }

    private ToggleView view(String key, ToggleCatalogue.Definition d, String ring, Map<String, Boolean> choices) {
        boolean optedIn = d.optIn() && Boolean.TRUE.equals(choices.get(key));
        String reason;
        if (d.rings().contains(ring)) {
            reason = "RING";
        } else if (d.effectiveFrom() != null && !clock.today().isBefore(d.effectiveFrom())) {
            reason = "DATE";
        } else if (optedIn) {
            reason = "OPT_IN";
        } else {
            reason = "OFF";
        }
        return new ToggleView(key, d.module(), d.descriptionVi(), d.descriptionEn(), d.rings(), d.effectiveFrom(),
                d.optIn(), optedIn, !"OFF".equals(reason), reason);
    }

    private void requireTenant(UUID tenantId) {
        if (!store.tenantExists(tenantId)) {
            throw ApiException.notFound("tenant", tenantId);
        }
    }

    /** Evicts this tenant's toggle state on every instance once the change committed. */
    private void changed(UUID tenantId) {
        Runnable evict = () -> bus.ifAvailable(b -> b.broadcast(
                new CacheInvalidation(CacheInvalidation.Kind.TOGGLES, tenantId)));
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
