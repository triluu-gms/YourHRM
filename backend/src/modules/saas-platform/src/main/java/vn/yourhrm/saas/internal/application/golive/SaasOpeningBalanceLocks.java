package vn.yourhrm.saas.internal.application.golive;

import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.golive.GoLiveStore;
import vn.yourhrm.shared.common.onboarding.OpeningBalanceLocks;

/**
 * The go-live lock as the owner modules see it ({@link OpeningBalanceLocks}, People's onboarding imports, Core's
 * engine): a legal entity is locked when its cut-over plan is LOCKED; tenant-wide ({@code legalEntityId} null) when any
 * plan of the tenant is. {@code yhrm.saas.golive.locks.enabled=false} leaves the port to a stand-in (tests).
 */
@Component
@ConditionalOnProperty(name = "yhrm.saas.golive.locks.enabled", havingValue = "true", matchIfMissing = true)
class SaasOpeningBalanceLocks implements OpeningBalanceLocks {

    private final GoLiveStore store;

    SaasOpeningBalanceLocks(GoLiveStore store) {
        this.store = store;
    }

    @Override
    @SaasTransactional(readOnly = true)
    public boolean isLocked(UUID tenantId, UUID legalEntityId) {
        return legalEntityId == null ? store.anyLocked()
                : store.planOf(legalEntityId, false).map(GoLiveStore.Plan::locked).orElse(false);
    }
}
