package vn.yourhrm.saas.internal.application.integration;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.integration.WebhookStore;
import vn.yourhrm.saas.internal.infra.integration.WebhookStore.Delivery;
import vn.yourhrm.saas.internal.infra.integration.WebhookStore.Job;
import vn.yourhrm.saas.internal.infra.integration.WebhookStore.Subscription;
import vn.yourhrm.shared.common.delivery.TenantNotices;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Sends the webhook deliveries ({@code webhook.Deliver} jobs of queue {@code webhook}, claimed fairly across tenants
 * with {@code saas.claim_jobs}). Per delivery, in the tenant's context: a 2xx answer is SUCCEEDED; anything else (no
 * answer, timeout, non-2xx) is logged and retried after {@code backoff × 2^(n-1)} capped at {@code max-backoff}
 * (default 1 min … 6 h), and after {@code max-attempts} (default 13 = the first attempt and 12 retries, waits summing to ≈ 26.5 h ≥ 24 h, D-dev4-06; 12 attempts would wait only ≈ 20.5 h) parked DEAD for the
 * dead-letter list. A delivery that is no longer PENDING (subscription deleted, replayed elsewhere) or whose
 * subscription is paused finishes its job without sending (paused: CANCELLED, replayable).
 */
@Component
public class WebhookWorker {

    private static final Logger log = LoggerFactory.getLogger(WebhookWorker.class);
    private static final int MAX_ERROR = 300;

    private final WebhookStore store;
    private final WebhookService webhooks;
    private final WebhookTransport transport;
    private final OutboundUrlPolicy urls;
    private final JsonMapper json;
    private final ObjectProvider<TenantNotices> notices;
    private final TransactionTemplate tx;
    private final String workerId = "webhook-" + UUID.randomUUID().toString().substring(0, 8);
    private final int maxAttempts;
    private final Duration backoff;
    private final Duration maxBackoff;

    public WebhookWorker(WebhookStore store, WebhookService webhooks, WebhookTransport transport,
            OutboundUrlPolicy urls, JsonMapper json, ObjectProvider<TenantNotices> notices,
            @Qualifier(SaasDb.TX) PlatformTransactionManager tm,
            @Value("${yhrm.saas.webhooks.max-attempts:13}") int maxAttempts,
            @Value("${yhrm.saas.webhooks.backoff:1m}") Duration backoff,
            @Value("${yhrm.saas.webhooks.max-backoff:6h}") Duration maxBackoff) {
        this.store = store;
        this.webhooks = webhooks;
        this.transport = transport;
        this.urls = urls;
        this.json = json;
        this.notices = notices;
        this.tx = new TransactionTemplate(tm);
        this.maxAttempts = maxAttempts;
        this.backoff = backoff;
        this.maxBackoff = maxBackoff;
    }

    /** The wait before attempt {@code n + 1} after {@code n} failed attempts, without jitter. */
    public Duration delayAfter(int failedAttempts) {
        Duration d = backoff.multipliedBy(1L << Math.min(Math.max(failedAttempts - 1, 0), 20));
        return d.compareTo(maxBackoff) > 0 ? maxBackoff : d;
    }

    /**
     * {@link #delayAfter} plus a random 0..10 % (D-dev4-06: jitter spreads the retries of many deliveries; it only
     * lengthens the wait, so the total retry window stays at least the documented 24 h).
     */
    public Duration jitteredDelayAfter(int failedAttempts) {
        Duration d = delayAfter(failedAttempts);
        long extra = (long) (d.toMillis() * 0.1 * java.util.concurrent.ThreadLocalRandom.current().nextDouble());
        return d.plusMillis(extra);
    }

    public int maxAttempts() {
        return maxAttempts;
    }

    /** Claims and sends up to {@code limit} deliveries; returns how many jobs were claimed. */
    public int sendOnce(int limit) {
        List<Job> jobs = call(() -> PlatformContext.call("webhook-claim", () -> tx.execute(st -> store.claim(workerId,
                limit, 2))));
        for (Job job : jobs) {
            call(() -> TenantContext.callWith(new TenantContext(job.tenantId(), null, "webhook", job.id().toString(),
                    null), () -> {
                        send(job);
                        return null;
                    }));
        }
        return jobs.size();
    }

    /** Sends until nothing is ready (tests, catching up). */
    public int drain(int limit) {
        int total = 0;
        int n;
        do {
            n = sendOnce(limit);
            total += n;
        } while (n > 0);
        return total;
    }

    private void send(Job job) {
        UUID tenant = job.tenantId();
        UUID deliveryId;
        try {
            deliveryId = UUID.fromString(json.readTree(job.payload()).path("delivery_id").asString());
        } catch (RuntimeException e) {
            tx.executeWithoutResult(st -> store.finishJob(tenant, job.id(), "DEAD", "malformed webhook payload"));
            return;
        }
        record Prepared(Delivery delivery, Subscription subscription, String secret) {
        }
        Prepared prep = tx.execute(st -> {
            Delivery d = store.delivery(deliveryId).orElse(null);
            if (d == null || !"PENDING".equals(d.status()) || !job.id().equals(d.jobId())) {
                store.finishJob(tenant, job.id(), "SUCCEEDED", null);
                return null;
            }
            Subscription s = store.find(d.subscriptionId()).orElse(null);
            if (s == null || !"ACTIVE".equals(s.status())) {
                store.cancel(deliveryId, s == null ? "subscription deleted" : "subscription paused");
                store.finishJob(tenant, job.id(), "CANCELLED", "subscription not active");
                return null;
            }
            return new Prepared(d, s, webhooks.secretOf(s.id()));
        });
        if (prep == null) {
            return;
        }
        Delivery d = prep.delivery();
        int attempt = d.attempts() + 1;
        long started = System.nanoTime();
        Integer status = null;
        String error = null;
        try {
            URI uri = URI.create(prep.subscription().url());
            urls.checkResolved(uri);
            long now = Instant.now().getEpochSecond();
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Content-Type", "application/json");
            headers.put("User-Agent", "YourHRM-Webhooks/1");
            headers.put("X-YourHRM-Event", d.eventType());
            headers.put("X-YourHRM-Delivery", d.id().toString());
            headers.put(WebhookService.SIGNATURE_HEADER, WebhookService.signature(prep.secret(), now, d.payload()));
            status = transport.post(uri, headers, d.payload());
            if (status < 200 || status > 299) {
                error = "HTTP " + status;
            }
        } catch (Exception e) {
            error = truncate(e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
        }
        int ms = (int) Math.min(Integer.MAX_VALUE, (System.nanoTime() - started) / 1_000_000);
        Integer httpStatus = status;
        String err = error;
        if (err == null) {
            tx.executeWithoutResult(st -> {
                store.recordAttempt(tenant, deliveryId, attempt, httpStatus, ms, null, "SUCCEEDED", null);
                store.finishJob(tenant, job.id(), "SUCCEEDED", null);
            });
            return;
        }
        boolean last = attempt >= maxAttempts * (d.replays() + 1);
        log.warn("Webhook delivery {} of tenant {} failed (attempt {}{}): {}", deliveryId, tenant, attempt,
                last ? ", dead" : "", err);
        if (last) {
            tx.executeWithoutResult(st -> {
                store.recordAttempt(tenant, deliveryId, attempt, httpStatus, ms, err, "DEAD", null);
                store.finishJob(tenant, job.id(), "DEAD", err);
            });
            TenantNotices n = notices.getIfAvailable();
            if (n != null) {
                try {
                    n.notify(new TenantNotices.Notice(TenantNotices.WEBHOOK_DELIVERY_DEAD,
                            vn.yourhrm.saas.api.SaasPermissions.WEBHOOK_UPDATE, Map.of("webhook",
                                    prep.subscription().name(), "eventType", d.eventType()), "webhook_delivery",
                            deliveryId, "/saas/webhooks?tab=dead", "webhook-dead:" + prep.subscription().id() + ":"
                                    + java.time.LocalDate.now()));
                } catch (RuntimeException e) {
                    log.warn("Dead-letter notice of webhook delivery {} failed: {}", deliveryId, e.toString());
                }
            }
        } else {
            Instant next = Instant.now().plus(jitteredDelayAfter(attempt - maxAttempts * d.replays()));
            tx.executeWithoutResult(st -> {
                store.recordAttempt(tenant, deliveryId, attempt, httpStatus, ms, err, "PENDING", next);
                store.retryJob(tenant, job.id(), next, err);
            });
        }
    }

    private static String truncate(String s) {
        return s.length() > MAX_ERROR ? s.substring(0, MAX_ERROR) : s;
    }

    private static <T> T call(Callable<T> op) {
        try {
            return op.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
