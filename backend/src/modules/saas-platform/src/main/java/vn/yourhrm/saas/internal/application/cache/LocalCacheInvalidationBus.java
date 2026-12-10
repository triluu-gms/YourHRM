package vn.yourhrm.saas.internal.application.cache;

/** Single-instance deployments (and tests): evictions are applied on this instance only. */
class LocalCacheInvalidationBus implements CacheInvalidationBus {

    private final CacheEvictions evictions;

    LocalCacheInvalidationBus(CacheEvictions evictions) {
        this.evictions = evictions;
    }

    @Override
    public void broadcast(CacheInvalidation invalidation) {
        evictions.apply(invalidation);
    }
}
