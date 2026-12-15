package vn.yourhrm.saas.internal.application.integration;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.ops.QuotaService;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.integration.ApiClientStore;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Rate limits of the public API (BR-SAAS-057, D-dev4-04): per client per minute (the client's own value, else
 * {@code yhrm.saas.api.default-client-per-minute}, 120), per tenant per minute (quota
 * {@code quota.api_requests_per_minute} of the tenant, set by the operator per plan; default 20 % of the pool) and per
 * client per day (the client's {@code daily_quota}, else {@code yhrm.saas.api.default-client-per-day}, 50 000; counted
 * in {@code saas.api_usage}, so it holds across instances). The minute windows are counted in this instance's memory
 * (fixed one-minute windows): with N instances behind the balancer the effective minute limit is up to N times higher
 * until the counters move to Valkey (noted in the progress file).
 *
 * <p>Called with the tenant bound. Every request is counted in {@code saas.api_usage}, throttled ones too.
 */
@Component
public class ApiRateLimiter {

    public static final String TENANT_QUOTA = "quota.api_requests_per_minute";

    /** The outcome: allowed, or refused with the seconds to wait and the limit that was hit. */
    public record Decision(boolean allowed, long retryAfterSeconds, String limit, long limitValue, long remaining) {

        static Decision ok(long limit, long remaining) {
            return new Decision(true, 0, null, limit, remaining);
        }
    }

    private record Window(long minute, int count) {
    }

    private final Map<String, Window> windows = new ConcurrentHashMap<>();
    private final ApiClientStore store;
    private final QuotaService quotas;
    private final BusinessClock clock;
    private final TransactionTemplate tx;
    private final int defaultPerMinute;
    private final int defaultPerDay;

    public ApiRateLimiter(ApiClientStore store, QuotaService quotas, BusinessClock clock,
            @Qualifier(SaasDb.TX) PlatformTransactionManager tm,
            @Value("${yhrm.saas.api.default-client-per-minute:120}") int defaultPerMinute,
            @Value("${yhrm.saas.api.default-client-per-day:50000}") int defaultPerDay) {
        this.store = store;
        this.quotas = quotas;
        this.clock = clock;
        this.tx = new TransactionTemplate(tm);
        this.defaultPerMinute = defaultPerMinute;
        this.defaultPerDay = defaultPerDay;
    }

    /** Counts the request and decides. The tenant of {@code caller} must be bound. */
    public Decision acquire(ApiCaller caller) {
        Instant now = clock.now();
        long minute = now.getEpochSecond() / 60;
        long retry = 60 - now.getEpochSecond() % 60;
        LocalDate today = clock.today();
        long clientLimit = caller.rateLimitPerMinute() != null ? caller.rateLimitPerMinute() : defaultPerMinute;
        OptionalLong tq = quotas.limit(TENANT_QUOTA);
        long tenantLimit = tq.isPresent() ? tq.getAsLong() : Long.MAX_VALUE;
        long dailyLimit = caller.dailyQuota() != null ? caller.dailyQuota() : defaultPerDay;

        int clientCount = increment("c:" + caller.apiClientId(), minute);
        int tenantCount = increment("t:" + caller.tenantId(), minute);
        Decision d;
        if (clientCount > clientLimit) {
            d = new Decision(false, retry, "client-per-minute", clientLimit, 0);
        } else if (tenantCount > tenantLimit) {
            d = new Decision(false, retry, "tenant-per-minute", tenantLimit, 0);
        } else {
            d = null;
        }
        boolean throttled = d != null;
        long today_ = tx.execute(st -> store.count(caller.tenantId(), caller.apiClientId(), today, false, throttled));
        if (d != null) {
            return d;
        }
        if (today_ > dailyLimit) {
            tx.executeWithoutResult(st -> store.markOutcome(caller.apiClientId(), today, false, true));
            ZonedDateTime midnight = today.plusDays(1).atStartOfDay(BusinessClock.VIETNAM);
            return new Decision(false, Math.max(1, Duration.between(now, midnight.toInstant()).toSeconds()),
                    "client-per-day", dailyLimit, 0);
        }
        return Decision.ok(clientLimit, Math.max(0, clientLimit - clientCount));
    }

    /** Records an error answer (4xx other than 429, 5xx) of a counted request. */
    public void error(ApiCaller caller) {
        tx.executeWithoutResult(st -> store.markOutcome(caller.apiClientId(), clock.today(), true, false));
    }

    private int increment(String key, long minute) {
        Window w = windows.compute(key, (k, old) -> old == null || old.minute() != minute ? new Window(minute, 1)
                : new Window(minute, old.count() + 1));
        if (windows.size() > 100_000) {
            windows.entrySet().removeIf(e -> e.getValue().minute() < minute);
        }
        return w.count();
    }

    /** Test hook: forget the minute windows. */
    public void reset() {
        windows.clear();
    }
}
