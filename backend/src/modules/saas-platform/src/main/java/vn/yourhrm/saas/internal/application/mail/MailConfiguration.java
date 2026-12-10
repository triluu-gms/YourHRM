package vn.yourhrm.saas.internal.application.mail;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import vn.yourhrm.shared.common.delivery.EmailDeliveryAdapter;

/**
 * Registers the SaaS {@link EmailDeliveryAdapter} ({@code yhrm.saas.mail.enabled}, default true; the integration
 * tests switch it off and keep their recording stand-in) and, with the job runtime ({@code yhrm.bus.enabled}), the
 * sending loop of {@link MailWorker}.
 */
@Configuration(proxyBeanMethods = false)
class MailConfiguration {

    @Bean
    @ConditionalOnProperty(name = "yhrm.saas.mail.enabled", havingValue = "true", matchIfMissing = true)
    EmailDeliveryAdapter saasEmailDeliveryAdapter(SaasMailService mail) {
        return new SaasEmailDeliveryAdapter(mail);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnProperty(name = {"yhrm.saas.mail.enabled", "yhrm.bus.enabled"}, havingValue = "true",
            matchIfMissing = true)
    static class MailScheduling {

        private static final Logger log = LoggerFactory.getLogger(MailScheduling.class);

        private final MailWorker worker;
        private final int batch;

        MailScheduling(MailWorker worker, @Value("${yhrm.saas.mail.batch:20}") int batch) {
            this.worker = worker;
            this.batch = batch;
        }

        @Scheduled(fixedDelayString = "${yhrm.saas.mail.interval:2s}",
                initialDelayString = "${yhrm.bus.initial-delay:10s}")
        void send() {
            try {
                worker.drain(batch);
            } catch (RuntimeException e) {
                log.warn("E-mail sending pass failed: {}", e.toString());
            }
        }
    }
}
