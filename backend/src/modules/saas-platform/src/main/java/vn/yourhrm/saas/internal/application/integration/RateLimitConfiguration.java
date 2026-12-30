package vn.yourhrm.saas.internal.application.integration;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.saas.internal.infra.cache.ValkeyMinuteCounter;
import vn.yourhrm.saas.internal.infra.cache.ValkeyPubSub;

/** Chooses the {@link MinuteCounter} of the public API rate limits (D-dev4-04). */
@Configuration(proxyBeanMethods = false)
class RateLimitConfiguration {

    private static final Logger log = LoggerFactory.getLogger(RateLimitConfiguration.class);

    @Bean
    MinuteCounter minuteCounter(
            @Value("${yhrm.saas.api.rate-limit.valkey-uri:${yhrm.saas.cache-bus.valkey-uri:}}") String uri,
            @Value("${yhrm.saas.api.rate-limit.timeout:500ms}") Duration timeout) {
        if (uri == null || uri.isBlank()) {
            log.info("Public API rate limits counted per instance (set yhrm.saas.api.rate-limit.valkey-uri)");
            return new InMemoryMinuteCounter();
        }
        return new ValkeyMinuteCounter(ValkeyPubSub.fromUri(uri.strip(), timeout));
    }
}
