package vn.yourhrm.core.internal.domain;

import java.time.Clock;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Fixed one-minute request windows per key (NFR-CORE-014, P2C Dev1): {@link #tryAcquire} counts a request and says
 * whether it is within {@code limit}. In memory, so per application instance; a shared store (Valkey, like SaaS's
 * public-API limiter) is needed when several instances serve one tenant. Windows of past minutes are dropped lazily.
 */
public final class MinuteWindowLimiter {

    /** The outcome: allowed or not, the requests left in the window and the seconds until it ends. */
    public record Decision(boolean allowed, long remaining, long retryAfterSeconds) {
    }

    private record Window(long minute, AtomicLong count) {
    }

    private final Clock clock;
    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    private volatile long sweptMinute = -1;

    public MinuteWindowLimiter(Clock clock) {
        this.clock = clock;
    }

    public Decision tryAcquire(String key, long limit) {
        long millis = clock.millis();
        long minute = millis / 60_000;
        sweep(minute);
        Window w = windows.compute(key, (k, old) -> old == null || old.minute() != minute
                ? new Window(minute, new AtomicLong()) : old);
        long n = w.count().incrementAndGet();
        long retry = Math.max(1, (60_000 - millis % 60_000 + 999) / 1000);
        return new Decision(n <= limit, Math.max(0, limit - n), n <= limit ? 0 : retry);
    }

    int size() {
        return windows.size();
    }

    private void sweep(long minute) {
        if (sweptMinute == minute) {
            return;
        }
        sweptMinute = minute;
        windows.entrySet().removeIf(e -> e.getValue().minute() < minute);
    }
}
