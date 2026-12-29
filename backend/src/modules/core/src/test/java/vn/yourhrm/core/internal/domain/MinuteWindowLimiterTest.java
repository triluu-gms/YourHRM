package vn.yourhrm.core.internal.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** NFR-CORE-014 (P2C Dev1). */
class MinuteWindowLimiterTest {

    static final class MutableClock extends Clock {
        final AtomicReference<Instant> now;

        MutableClock(Instant start) {
            now = new AtomicReference<>(start);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }

    @Test
    void countsPerKeyInOneMinuteWindowsAndSaysHowLongToWait() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-29T10:00:15Z"));
        MinuteWindowLimiter l = new MinuteWindowLimiter(clock);
        assertThat(l.tryAcquire("a", 2).allowed()).isTrue();
        assertThat(l.tryAcquire("a", 2)).satisfies(d -> {
            assertThat(d.allowed()).isTrue();
            assertThat(d.remaining()).isZero();
        });
        assertThat(l.tryAcquire("a", 2)).satisfies(d -> {
            assertThat(d.allowed()).isFalse();
            assertThat(d.retryAfterSeconds()).isEqualTo(45);
        });
        assertThat(l.tryAcquire("b", 2).allowed()).isTrue(); // another key has its own window

        clock.now.set(Instant.parse("2026-12-29T10:01:00Z"));
        assertThat(l.tryAcquire("a", 2).allowed()).isTrue(); // a new minute
        assertThat(l.size()).isEqualTo(1); // the old windows were dropped
    }
}
