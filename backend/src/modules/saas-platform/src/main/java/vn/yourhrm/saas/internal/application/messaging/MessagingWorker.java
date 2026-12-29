package vn.yourhrm.saas.internal.application.messaging;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.SmsSender;
import vn.yourhrm.saas.internal.domain.messaging.MessagePolicy;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.messaging.MessagingStore;
import vn.yourhrm.saas.internal.infra.messaging.MessagingStore.Job;
import vn.yourhrm.shared.common.delivery.MessageDeliveryAdapter;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Sends the queued SMS / Zalo ZNS / push messages ({@code message.Send} jobs of queue {@code message}, claimed fairly
 * across tenants with {@code saas.claim_jobs}; BR-SAAS-066). Per job, in the tenant's context:
 * {@link MessagingService#prepare} (one transaction: window, channel, destination), the provider call with no
 * transaction held, then {@link MessagingService#complete} (SENT, retry with back-off, or FAILED after
 * {@code yhrm.saas.messaging.max-attempts}).
 */
@Component
public class MessagingWorker {

    private static final Logger log = LoggerFactory.getLogger(MessagingWorker.class);

    private final MessagingStore store;
    private final MessagingService messaging;
    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final String workerId = "message-" + UUID.randomUUID().toString().substring(0, 8);
    private final int maxAttempts;
    private final Duration backoff;

    public MessagingWorker(MessagingStore store, MessagingService messaging, JsonMapper json,
            @Qualifier(SaasDb.TX) PlatformTransactionManager tm,
            @Value("${yhrm.saas.messaging.max-attempts:3}") int maxAttempts,
            @Value("${yhrm.saas.messaging.backoff:1m}") Duration backoff) {
        this.store = store;
        this.messaging = messaging;
        this.json = json;
        this.tx = new TransactionTemplate(tm);
        this.maxAttempts = maxAttempts;
        this.backoff = backoff;
    }

    /** Claims and sends up to {@code limit} messages; returns how many jobs were claimed. */
    public int sendOnce(int limit) {
        List<Job> jobs = call(() -> PlatformContext.call("message-claim", () -> tx.execute(st -> store.claim(workerId,
                limit, 2))));
        for (Job job : jobs) {
            call(() -> TenantContext.callWith(new TenantContext(job.tenantId(), null, "message", job.id().toString(),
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
        UUID messageId;
        try {
            messageId = UUID.fromString(json.readTree(job.payload()).path("message_id").asString());
        } catch (RuntimeException e) {
            tx.executeWithoutResult(st -> store.finishJob(job.tenantId(), job.id(), "DEAD",
                    "malformed message.Send payload"));
            return;
        }
        MessagingService.Prepared p = messaging.prepare(messageId, job.id()).orElse(null);
        if (p == null) {
            return;
        }
        MessagingService.Outcome o = MessagingService.call(p);
        if (o.providerMessageId() == null) {
            log.warn("{} message {} of tenant {} failed (attempt {}): {}", p.message().channel(), messageId,
                    job.tenantId(), p.message().attempts() + 1, o.error());
        }
        messaging.complete(p, o, maxAttempts, backoff);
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

    /**
     * Registers the SaaS {@link MessageDeliveryAdapter} and the {@link SmsSender} ({@code yhrm.saas.messaging.enabled},
     * default true) and, with the job runtime ({@code yhrm.bus.enabled}), the sending loop.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "yhrm.saas.messaging.enabled", havingValue = "true", matchIfMissing = true)
    static class Wiring {

        @Bean
        MessageDeliveryAdapter saasMessageDeliveryAdapter(MessagingService messaging) {
            return new MessageDeliveryAdapter() {
                @Override
                public Set<String> channelsFor(UUID tenantId, String eventCode) {
                    return inTenant(tenantId, () -> messaging.channelsFor(eventCode));
                }

                @Override
                public Enqueued enqueue(UUID tenantId, UUID deliveryId, Message message) {
                    return inTenant(tenantId, () -> messaging.enqueue(deliveryId, message));
                }
            };
        }

        @Bean
        SmsSender saasSmsSender(MessagingService messaging,
                @Value("${yhrm.saas.messaging.platform-sms.provider:sim-sms}") String platformProvider,
                @Value("${yhrm.saas.messaging.platform-sms.sender:YourHRM}") String platformSender) {
            return sms -> {
                if (sms.tenantId() != null) {
                    return inTenant(sms.tenantId(), () -> messaging.enqueueSms(sms));
                }
                // sign-up (no tenant yet): the platform's own sender, at once, nothing stored
                String purpose = MessagingService.smsPurpose(sms.purpose());
                String text = MessagingService.smsText(sms.text());
                String phone = MessagePolicy.normalisePhone(sms.phone()).orElseThrow(() ->
                        vn.yourhrm.shared.common.error.ApiException.unprocessable("invalid-phone",
                                "The phone number is not valid"));
                UUID id = vn.yourhrm.shared.common.id.Ids.newId();
                if (MessagePolicy.promotional(text)) {
                    return new SmsSender.Result(id, "SUPPRESSED", MessagePolicy.PROMOTIONAL_CONTENT);
                }
                try {
                    messaging.providerByCode(platformProvider).send(new MessagingProvider.Outgoing(phone,
                            platformSender, null, text, null, java.util.Map.of()));
                    log.info("Platform {} SMS {} sent to {}", purpose, id, MessagePolicy.maskNumber(phone));
                    return new SmsSender.Result(id, "SENT", null);
                } catch (RuntimeException e) {
                    log.warn("Platform {} SMS {} to {} failed: {}", purpose, id, MessagePolicy.maskNumber(phone),
                            e.getMessage());
                    return new SmsSender.Result(id, "FAILED", e.getMessage());
                }
            };
        }

        private static <T> T inTenant(UUID tenantId, Callable<T> op) {
            if (TenantContext.optional().map(c -> c.tenantId().equals(tenantId)).orElse(false)) {
                return call(op);
            }
            return call(() -> TenantContext.callWith(new TenantContext(tenantId, null, "messaging", null, null), op));
        }
    }

    /** The sending loop, with the job runtime ({@code yhrm.bus.enabled}; off in tests: drive the worker). */
    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(name = {"yhrm.saas.messaging.enabled", "yhrm.bus.enabled"}, havingValue = "true",
            matchIfMissing = true)
    static class Loop {

        private final MessagingWorker worker;
        private final int batch;

        Loop(MessagingWorker worker, @Value("${yhrm.saas.messaging.batch:20}") int batch) {
            this.worker = worker;
            this.batch = batch;
        }

        @Scheduled(fixedDelayString = "${yhrm.saas.messaging.interval:2s}",
                initialDelayString = "${yhrm.bus.initial-delay:10s}")
        void send() {
            try {
                worker.drain(batch);
            } catch (RuntimeException e) {
                log.warn("Messaging sending pass failed: {}", e.toString());
            }
        }
    }
}
