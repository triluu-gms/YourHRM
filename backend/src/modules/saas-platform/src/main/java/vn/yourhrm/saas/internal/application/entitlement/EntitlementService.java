package vn.yourhrm.saas.internal.application.entitlement;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.domain.entitlement.Capabilities;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.entitlement.EntitlementStore;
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

    public EntitlementService(EntitlementStore store, BusinessClock clock,
            @Qualifier(SaasDb.TX) PlatformTransactionManager tx,
            @Value("${yhrm.saas.entitlements.ttl:30s}") Duration ttl) {
        this.store = store;
        this.clock = clock;
        this.readTx = new TransactionTemplate(tx);
        this.readTx.setReadOnly(true);
        this.cache = Caffeine.newBuilder().maximumSize(10_000).expireAfterWrite(ttl).build();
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
    }

    /** Forget the cached answers of a tenant (after a change on this instance). */
    public void evict(UUID tenantId) {
        cache.asMap().keySet().removeIf(k -> k.tenantId().equals(tenantId));
    }
}
