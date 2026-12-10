package vn.yourhrm.saas.internal.application.bus;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Runs the relay and the delivery worker (SLO: relay lag p95 &lt; 5 s, delivery lag p95 &lt; 10 s) when
 * {@code yhrm.bus.enabled=true} (default; the integration tests switch it off and drive {@link OutboxRelay} and
 * {@link DeliveryWorker} directly). Safe on several instances: relay rows and jobs are claimed with SKIP LOCKED.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.bus.enabled", havingValue = "true", matchIfMissing = true)
class BusScheduling {

    private static final Logger log = LoggerFactory.getLogger(BusScheduling.class);

    private final OutboxRelay relay;
    private final DeliveryWorker worker;
    private final int batch;

    BusScheduling(OutboxRelay relay, DeliveryWorker worker, @Value("${yhrm.bus.batch:500}") int batch) {
        this.relay = relay;
        this.worker = worker;
        this.batch = batch;
        log.info("Event bus enabled (outbox relay and delivery worker)");
    }

    @Scheduled(fixedDelayString = "${yhrm.bus.relay-interval:1s}", initialDelayString = "${yhrm.bus.initial-delay:10s}")
    void relay() {
        try {
            relay.drain(batch);
        } catch (RuntimeException e) {
            log.warn("Outbox relay pass failed: {}", e.toString());
        }
    }

    @Scheduled(fixedDelayString = "${yhrm.bus.delivery-interval:1s}", initialDelayString = "${yhrm.bus.initial-delay:10s}")
    void deliver() {
        try {
            worker.drain(Math.max(1, batch / 10));
        } catch (RuntimeException e) {
            log.warn("Bus delivery pass failed: {}", e.toString());
        }
    }
}
