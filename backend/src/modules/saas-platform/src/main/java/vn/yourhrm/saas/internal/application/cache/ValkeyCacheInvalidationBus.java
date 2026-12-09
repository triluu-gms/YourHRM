package vn.yourhrm.saas.internal.application.cache;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import vn.yourhrm.saas.internal.infra.cache.ValkeyPubSub;

/**
 * Evictions over Valkey pub/sub: applied here at once, then published as {@code <origin> <KIND[:tenant]>} on
 * {@code channel}; every instance's subscriber applies the messages of the other instances. After a (re)subscribe
 * the instance drops all its caches, since messages sent while it was disconnected are lost.
 */
class ValkeyCacheInvalidationBus implements CacheInvalidationBus, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ValkeyCacheInvalidationBus.class);

    private final CacheEvictions evictions;
    private final ValkeyPubSub pubSub;
    private final String channel;
    private final String origin = UUID.randomUUID().toString();

    ValkeyCacheInvalidationBus(CacheEvictions evictions, ValkeyPubSub pubSub, String channel) {
        this.evictions = evictions;
        this.pubSub = pubSub;
        this.channel = channel;
        pubSub.subscribe(channel, this::received, () -> evictions.apply(CacheInvalidation.all()));
    }

    @Override
    public void broadcast(CacheInvalidation invalidation) {
        evictions.apply(invalidation);
        try {
            pubSub.publish(channel, origin + " " + invalidation.encode());
        } catch (RuntimeException e) {
            log.warn("Cache invalidation {} not published to the other instances (TTL applies): {}",
                    invalidation.encode(), e.toString());
        }
    }

    void received(String message) {
        int space = message.indexOf(' ');
        if (space < 0 || message.substring(0, space).equals(origin)) {
            return;
        }
        CacheInvalidation.decode(message.substring(space + 1)).ifPresent(evictions::apply);
    }

    @Override
    public void close() {
        pubSub.close();
    }
}
