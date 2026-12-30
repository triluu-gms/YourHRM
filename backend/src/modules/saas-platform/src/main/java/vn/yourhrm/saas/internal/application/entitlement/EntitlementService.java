package vn.yourhrm.saas.internal.application.entitlement;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.domain.entitlement.Capabilities;
import vn.yourhrm.saas.internal.domain.entitlement.EntitlementRow;
import vn.yourhrm.saas.internal.domain.entitlement.PlanTerms;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.entitlement.EntitlementStore;
import vn.yourhrm.shared.common.entitlement.Entitlements.Access;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The entitlement resolver (BR-SAAS-008, PR-02/PR-18): what the bound tenant may use on a date, for the SPA
 * ({@code /me/capabilities}) and for the backend ({@code TenantLimits}). The backend is authoritative; the SPA only
 * hides what it would refuse anyway.
 *
 * <p>Answers are cached per tenant × legal entity × date for {@code yhrm.saas.entitlements.ttl} (default 30 s), so a
 * plan change or an operator override reaches every instance within that time.
 */
@Service
public class EntitlementService {

    private record Key(UUID tenantId, UUID legalEntityId, LocalDate asOf) {
    }

    private final EntitlementStore store;
    private final BusinessClock clock;
    private final TransactionTemplate readTx;
    private final Cache<Key, Capabilities> cache;
    /** per tenant × legal entity × date: every key entitled on some day until then (see {@link #access}) */
    private final Cache<Key, Set<String>> past;
    /** per tenant × date: every key that some legal entity is entitled to through its own rows */
    private final Cache<Key, Set<String>> someLegalEntity;

    public EntitlementService(EntitlementStore store, BusinessClock clock,
            @Qualifier(SaasDb.TX) PlatformTransactionManager tx,
            @Value("${yhrm.saas.entitlements.ttl:30s}") Duration ttl) {
        this.store = store;
        this.clock = clock;
        this.readTx = new TransactionTemplate(tx);
        this.readTx.setReadOnly(true);
        this.cache = Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(ttl).build();
        this.past = Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(ttl).build();
        this.someLegalEntity = Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(ttl).build();
    }

    /**
     * What the bound tenant may do with {@code featureKey} today for {@code legalEntityId}: ENABLED, READ_ONLY when it
     * was entitled before but is not any more (an ended module keeps its data readable, US-SAAS-007), NONE when it
     * never was. Without a legal entity (a request that names none) it is ENABLED when it is tenant-wide or for at
     * least one legal entity: a module bought for one legal entity only opens its screens, the requests that name a
     * legal entity are then checked for that one.
     */
    public Access access(String featureKey, UUID legalEntityId) {
        if (capabilities(legalEntityId, null).isEnabled(featureKey)) {
            return Access.ENABLED;
        }
        UUID tenant = TenantContext.current().tenantId();
        LocalDate day = clock.today();
        if (legalEntityId == null && someLegalEntity.get(new Key(tenant, null, day), k -> readTx.execute(
                st -> enabledForSomeLegalEntity(k.asOf()))).contains(featureKey)) {
            return Access.ENABLED;
        }
        Set<String> before = past.get(new Key(tenant, legalEntityId, day),
                k -> Set.copyOf(readTx.execute(st -> store.everOnUntil(k.asOf(), k.legalEntityId()))));
        return before.contains(featureKey) ? Access.READ_ONLY : Access.NONE;
    }

    /** Keys enabled on {@code day} for a legal entity that has rows of its own (the others resolve tenant-wide). */
    private Set<String> enabledForSomeLegalEntity(LocalDate day) {
        List<EntitlementRow> rows = store.rowsOn(day);
        PlanTerms plan = store.planOn(day).orElse(null);
        List<String> baseline = store.baselineOn(day);
        return rows.stream().map(EntitlementRow::legalEntityId).filter(Objects::nonNull).distinct()
                .flatMap(le -> Capabilities.resolve(day, le, plan, rows, baseline).features().entrySet().stream())
                .filter(f -> f.getValue().enabled()).map(Map.Entry::getKey)
                .collect(Collectors.toUnmodifiableSet());
    }

    /** Capabilities of the bound tenant; {@code legalEntityId} null = tenant-wide only; {@code asOf} null = today. */
    public Capabilities capabilities(UUID legalEntityId, LocalDate asOf) {
        LocalDate day = asOf == null ? clock.today() : asOf;
        Key key = new Key(TenantContext.current().tenantId(), legalEntityId, day);
        return cache.get(key, k -> readTx.execute(st -> Capabilities.resolve(k.asOf(), k.legalEntityId(),
                store.planOn(k.asOf()).orElse(null), store.rowsOn(k.asOf()), store.baselineOn(k.asOf()))));
    }

    /** Forget every cached answer (after a cache-bus reconnect). */
    public void evictAll() {
        cache.invalidateAll();
        past.invalidateAll();
        someLegalEntity.invalidateAll();
    }

    /** Forget the cached answers of a tenant (after a change on this instance). */
    public void evict(UUID tenantId) {
        cache.asMap().keySet().removeIf(k -> k.tenantId().equals(tenantId));
        past.asMap().keySet().removeIf(k -> k.tenantId().equals(tenantId));
        someLegalEntity.asMap().keySet().removeIf(k -> k.tenantId().equals(tenantId));
    }
}
