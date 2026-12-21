package vn.yourhrm.saas.internal.application.cache;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.entitlement.EntitlementService;
import vn.yourhrm.saas.internal.application.legal.LegalParameterResolver;
import vn.yourhrm.saas.internal.application.ops.QuotaService;
import vn.yourhrm.saas.internal.application.toggle.FeatureToggleService;

/** Applies a {@link CacheInvalidation} to this instance's Caffeine caches. */
@Component
public class CacheEvictions {

    private static final Logger log = LoggerFactory.getLogger(CacheEvictions.class);

    private final LegalParameterResolver resolver;
    private final EntitlementService entitlements;
    private final FeatureToggleService toggles;
    private final QuotaService quotas;
    private final vn.yourhrm.saas.internal.application.integration.ApiClientStatusCache apiClients;

    public CacheEvictions(LegalParameterResolver resolver, EntitlementService entitlements,
            FeatureToggleService toggles, QuotaService quotas,
            vn.yourhrm.saas.internal.application.integration.ApiClientStatusCache apiClients) {
        this.apiClients = apiClients;
        this.resolver = resolver;
        this.entitlements = entitlements;
        this.toggles = toggles;
        this.quotas = quotas;
    }

    public void apply(CacheInvalidation i) {
        log.debug("Cache eviction {}", i.encode());
        switch (i.kind()) {
            case LEGAL_PACKS -> resolver.evictPacks();
            case LEGAL_OVERRIDES -> resolver.evictActiveSet(i.tenantId());
            case ENTITLEMENTS -> entitlements.evict(i.tenantId());
            case TOGGLES -> toggles.evict(i.tenantId());
            case FLAGS -> toggles.evictAll();
            case QUOTAS -> quotas.evict(i.tenantId());
            case API_CLIENTS -> apiClients.evict(i.tenantId());
            case ALL -> {
                resolver.evictAll();
                entitlements.evictAll();
                toggles.evictAll();
                quotas.evictAll();
                apiClients.evictAll();
            }
        }
    }
}
