package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import vn.yourhrm.saas.internal.infra.cache.ValkeyMinuteCounter;
import vn.yourhrm.saas.internal.infra.cache.ValkeyPubSub;

/**
 * D-dev4-04: the public API minute windows are shared by every instance through Valkey (ADR-0003 §6), expire, and
 * fall back to per-instance counting when Valkey is down.
 */
@Testcontainers
class ValkeyMinuteCounterIT {

    @Container
    static final GenericContainer<?> VALKEY = new GenericContainer<>("valkey/valkey:8.1-alpine").withExposedPorts(6379);

    @Test
    void instancesShareTheMinuteWindow() {
        String uri = "redis://" + VALKEY.getHost() + ":" + VALKEY.getMappedPort(6379);
        ValkeyMinuteCounter a = new ValkeyMinuteCounter(ValkeyPubSub.fromUri(uri, Duration.ofSeconds(2)));
        ValkeyMinuteCounter b = new ValkeyMinuteCounter(ValkeyPubSub.fromUri(uri, Duration.ofSeconds(2)));
        assertThat(a.increment("c:client-1", 100)).isEqualTo(1);
        assertThat(b.increment("c:client-1", 100)).isEqualTo(2);
        assertThat(a.increment("c:client-1", 100)).isEqualTo(3);
        assertThat(b.increment("c:client-1", 101)).as("next minute, new window").isEqualTo(1);
        assertThat(a.increment("t:tenant-1", 100)).isEqualTo(1);
        Object ttl = ValkeyPubSub.fromUri(uri, Duration.ofSeconds(2)).command("TTL", "yhrm:rl:c:client-1:100");
        assertThat((Long) ttl).isBetween(1L, 120L);
    }

    @Test
    void countsPerInstanceWhenValkeyIsDown() {
        ValkeyMinuteCounter down = new ValkeyMinuteCounter(ValkeyPubSub.fromUri("redis://127.0.0.1:1",
                Duration.ofMillis(200)));
        assertThat(down.increment("c:x", 5)).isEqualTo(1);
        assertThat(down.increment("c:x", 5)).isEqualTo(2);
    }
}
