package vn.yourhrm.saas.internal.infra.messaging;

import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector.Field;
import vn.yourhrm.saas.internal.application.messaging.MessagingProvider;

/**
 * Simulated messaging providers of Phase 2 (BR-SAAS-066): an SMS brandname gateway and a Zalo ZNS gateway hosted in
 * Vietnam and a push service (push services such as FCM / APNs are hosted abroad: they get a generic text only,
 * D-dev4-09). None of them calls out. A destination ending in {@code 0000} fails permanently and one ending in
 * {@code 9999} fails transiently, to rehearse the failure paths. Never under a production profile (SAAS-P2C-09,
 * {@code SimulatedAdapterGuard}): {@code yhrm.saas.messaging.simulated-providers=false} switches them off, and the
 * channels stay unavailable until a live provider exists.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "yhrm.saas.messaging.simulated-providers", havingValue = "true", matchIfMissing = true)
class SimulatedMessagingProviders {

    @Bean
    MessagingProvider simulatedSmsProvider() {
        return new Simulated(new MessagingProvider.Descriptor("sim-sms", "SMS", "SMS brandname (mô phỏng)",
                "SMS brandname (simulated)", true, "VN", List.of(new Field("apiKey", "API key", "API key", true),
                        new Field("secretKey", "Secret key", "Secret key", true))));
    }

    @Bean
    MessagingProvider simulatedZnsProvider() {
        return new Simulated(new MessagingProvider.Descriptor("sim-zns", "ZALO_ZNS", "Zalo ZNS (mô phỏng)",
                "Zalo ZNS (simulated)", true, "VN", List.of(new Field("appId", "App ID", "App ID", true),
                        new Field("accessToken", "Access token", "Access token", true))));
    }

    @Bean
    MessagingProvider simulatedPushProvider() {
        return new Simulated(new MessagingProvider.Descriptor("sim-push", "PUSH", "Push (mô phỏng)",
                "Push (simulated)", true, "OUTSIDE_VN", List.of(new Field("serverKey", "Server key", "Server key",
                        true))));
    }

    static final class Simulated implements MessagingProvider {

        private final Descriptor descriptor;

        Simulated(Descriptor descriptor) {
            this.descriptor = descriptor;
        }

        @Override
        public Descriptor descriptor() {
            return descriptor;
        }

        @Override
        public String send(Outgoing message) {
            if (message.to().endsWith("0000")) {
                throw new PermanentFailure("The destination was rejected (simulated)");
            }
            if (message.to().endsWith("9999")) {
                throw new IllegalStateException("The gateway timed out (simulated)");
            }
            return descriptor.code() + "-" + UUID.randomUUID().toString().substring(0, 8);
        }
    }
}
