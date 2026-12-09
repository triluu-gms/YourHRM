package vn.yourhrm.saas.internal.application.cache;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.saas.internal.infra.cache.ValkeyPubSub;

/**
 * Chooses the {@link CacheInvalidationBus}: Valkey pub/sub when {@code yhrm.saas.cache-bus.valkey-uri} is set
 * ({@code redis://[user:password@]host:port}), otherwise local only.
 */
@Configuration(proxyBeanMethods = false)
class CacheInvalidationConfiguration {

    private static final Logger log = LoggerFactory.getLogger(CacheInvalidationConfiguration.class);

    @Bean
    CacheInvalidationBus cacheInvalidationBus(CacheEvictions evictions,
            @Value("${yhrm.saas.cache-bus.valkey-uri:}") String uri,
            @Value("${yhrm.saas.cache-bus.channel:yhrm:saas:cache-invalidation}") String channel,
            @Value("${yhrm.saas.cache-bus.timeout:2s}") Duration timeout) {
        if (uri == null || uri.isBlank()) {
            log.info("Cache invalidation: this instance only (set yhrm.saas.cache-bus.valkey-uri for several)");
            return new LocalCacheInvalidationBus(evictions);
        }
        log.info("Cache invalidation over Valkey pub/sub, channel {}", channel);
        return new ValkeyCacheInvalidationBus(evictions, ValkeyPubSub.fromUri(uri.strip(), timeout), channel);
    }
}
