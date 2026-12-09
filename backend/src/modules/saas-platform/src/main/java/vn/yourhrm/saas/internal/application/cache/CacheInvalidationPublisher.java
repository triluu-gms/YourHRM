package vn.yourhrm.saas.internal.application.cache;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.saas.api.EntitlementsChanged;
import vn.yourhrm.saas.api.LegalParameterOverridesActivated;
import vn.yourhrm.saas.api.LegalParameterPackPublished;
import vn.yourhrm.saas.internal.infra.SaasOutbox;

/**
 * Turns the SaaS events that change cached answers into evictions on every instance, once the change committed:
 * {@code saas.LegalParameterPackPublished} (current pack), {@code saas.LegalParameterOverridesActivated} (the tenant's
 * ACTIVE set) and {@code saas.EntitlementsChanged} (the tenant's capabilities).
 */
@Component
class CacheInvalidationPublisher {

    private final CacheInvalidationBus bus;

    CacheInvalidationPublisher(CacheInvalidationBus bus) {
        this.bus = bus;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(SaasOutbox.Published published) {
        switch (published.event()) {
            case LegalParameterPackPublished p -> bus.broadcast(CacheInvalidation.packs());
            case LegalParameterOverridesActivated o -> bus.broadcast(
                    new CacheInvalidation(CacheInvalidation.Kind.LEGAL_OVERRIDES, o.tenantId()));
            case EntitlementsChanged e -> bus.broadcast(
                    new CacheInvalidation(CacheInvalidation.Kind.ENTITLEMENTS, e.tenantId()));
            default -> {
            }
        }
    }
}
