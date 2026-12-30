package vn.yourhrm.saas.internal.application.billing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Function;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.saas.api.UsageMetricSource;
import vn.yourhrm.saas.internal.infra.usage.UsageStore;

/**
 * The counters of the integration slice for the daily metering (BR-SAAS-013): API_CALL from the public API's daily
 * client usage ({@code saas.api_usage}, BR-SAAS-057), SMS_SENT and ZNS_SENT from the messages handed to the SMS / Zalo
 * ZNS providers ({@code saas.message}, BR-SAAS-066). Tenant-wide counts of the day, no person identifiers. They price
 * the add-ons {@code addon.api_call}, {@code addon.sms_sent}, {@code addon.zns_sent} (D-dev1-06).
 */
@Configuration(proxyBeanMethods = false)
class IntegrationUsageMetrics {

    /** A tenant-wide daily counter. */
    record Counter(String metric, Function<LocalDate, Long> count) implements UsageMetricSource {

        @Override
        public List<Measurement> measure(LocalDate day) {
            return List.of(Measurement.tenantWide(BigDecimal.valueOf(count.apply(day))));
        }
    }

    @Bean
    UsageMetricSource apiCallMetric(UsageStore usage) {
        return new Counter("API_CALL", usage::apiCalls);
    }

    @Bean
    UsageMetricSource smsSentMetric(UsageStore usage) {
        return new Counter("SMS_SENT", d -> usage.messagesSent("SMS", d));
    }

    @Bean
    UsageMetricSource znsSentMetric(UsageStore usage) {
        return new Counter("ZNS_SENT", d -> usage.messagesSent("ZALO_ZNS", d));
    }
}
