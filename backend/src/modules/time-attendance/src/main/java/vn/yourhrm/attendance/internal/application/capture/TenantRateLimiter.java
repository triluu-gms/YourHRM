package vn.yourhrm.attendance.internal.application.capture;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Per-tenant rate limit of T&amp;A's machine entry points (ATT-C-04, X-05 50 punches/s per tenant, NFR-ATT-010
 * noisy neighbour): one token bucket per tenant and {@link Limit#kind()}, refilled continuously at
 * {@link Limit#perSecond()} and holding at most {@link Limit#capacity()} tokens (the burst). Above it the call is
 * refused with 429 {@code rate-limited} before any database work. In memory per instance.
 *
 * <p>Shared by the public API (kinds {@code push} / {@code read}) and, since D-ta-dev2-07 (Dev2 ta-p2-r2), the device
 * connector (kind {@code connector}); each kind has its own configuration and its own bucket.
 *
 * <p>// TA-INTEGRATE: SaaS API gateway (ATT-C-04): when the gateway enforces the per-tenant limits, set the rates to 0
 * (= no limit here).
 */
@Component
public class TenantRateLimiter {

    /**
     * A limit: {@code perSecond} ≤ 0 = unlimited; the burst is {@code burstSeconds} worth of tokens.
     */
    public record Limit(String kind, double perSecond, double burstSeconds) {

        public double capacity() {
            return perSecond * Math.max(1, burstSeconds);
        }

        public boolean unlimited() {
            return perSecond <= 0;
        }
    }

    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final Map<String, Double> overrides = new ConcurrentHashMap<>();

    /** Takes {@code units} tokens of the current tenant's bucket of the limit, or throws 429 {@code rate-limited}. */
    public void take(Limit limit, int units) {
        Limit l = effective(limit);
        if (l.unlimited()) {
            return;
        }
        String key = TenantContext.current().tenantId() + "|" + l.kind();
        Bucket b = buckets.computeIfAbsent(key, k -> new Bucket(l.capacity()));
        if (!b.take(units, l.perSecond())) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "rate-limited",
                    "Too many requests for this tenant; retry later (at most " + (long) l.perSecond() + "/s)");
        }
    }

    /** The limit as configured, or with the test override of its kind. */
    public Limit effective(Limit limit) {
        Double o = overrides.get(limit.kind());
        return o == null ? limit : new Limit(limit.kind(), o, limit.burstSeconds());
    }

    /** Test hook: forget the buckets and the overrides. */
    public void reset() {
        buckets.clear();
        overrides.clear();
    }

    /** Test hook: replace the rate of a kind (0 = unlimited) until {@link #reset()}. */
    public void overrideRate(String kind, double perSecond) {
        overrides.put(kind, perSecond);
        buckets.keySet().removeIf(k -> k.endsWith("|" + kind));
    }

    /** Token bucket refilled continuously. */
    static final class Bucket {
        private final double capacity;
        private double tokens;
        private long last = System.nanoTime();

        Bucket(double capacity) {
            this.capacity = capacity;
            this.tokens = capacity;
        }

        synchronized boolean take(int units, double rate) {
            long now = System.nanoTime();
            tokens = Math.min(capacity, tokens + (now - last) / 1e9 * rate);
            last = now;
            if (units > capacity || tokens < units) {
                return false;
            }
            tokens -= units;
            return true;
        }
    }
}
