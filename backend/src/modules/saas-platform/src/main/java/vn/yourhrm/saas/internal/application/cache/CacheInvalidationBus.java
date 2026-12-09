package vn.yourhrm.saas.internal.application.cache;

/**
 * Spreads cache evictions to every application instance. {@link LocalCacheInvalidationBus} (default) applies them on
 * this instance only; {@link ValkeyCacheInvalidationBus} also publishes them on a Valkey pub/sub channel that every
 * instance subscribes to ({@code yhrm.saas.cache-bus.valkey-uri}). Pointer TTLs (30 s) stay the safety net when a
 * message is lost.
 */
public interface CacheInvalidationBus {

    /** Applies {@code invalidation} here and on the other instances (best effort, never throws). */
    void broadcast(CacheInvalidation invalidation);
}
