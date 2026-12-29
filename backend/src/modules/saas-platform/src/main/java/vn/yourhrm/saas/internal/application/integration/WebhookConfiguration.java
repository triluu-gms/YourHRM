package vn.yourhrm.saas.internal.application.integration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/** The sending loop of the webhooks, with the job runtime ({@code yhrm.bus.enabled}; off in tests: drive the worker). */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = {"yhrm.saas.webhooks.enabled", "yhrm.bus.enabled"}, havingValue = "true",
        matchIfMissing = true)
class WebhookConfiguration {

    private static final Logger log = LoggerFactory.getLogger(WebhookConfiguration.class);

    private final WebhookWorker worker;
    private final int batch;

    WebhookConfiguration(WebhookWorker worker, @Value("${yhrm.saas.webhooks.batch:20}") int batch) {
        this.worker = worker;
        this.batch = batch;
    }

    @Scheduled(fixedDelayString = "${yhrm.saas.webhooks.interval:2s}",
            initialDelayString = "${yhrm.bus.initial-delay:10s}")
    void send() {
        try {
            worker.drain(batch);
        } catch (RuntimeException e) {
            log.warn("Webhook sending pass failed: {}", e.toString());
        }
    }
}
