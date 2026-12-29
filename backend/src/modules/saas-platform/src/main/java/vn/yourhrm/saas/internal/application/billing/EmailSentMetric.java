package vn.yourhrm.saas.internal.application.billing;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.api.UsageMetricSource;
import vn.yourhrm.saas.internal.infra.usage.UsageStore;

/** EMAIL_SENT (BR-SAAS-013): the system e-mails SaaS sent for the tenant that day ({@code saas.mail_message}). */
@Component
class EmailSentMetric implements UsageMetricSource {

    private final UsageStore usage;

    EmailSentMetric(UsageStore usage) {
        this.usage = usage;
    }

    @Override
    public String metric() {
        return "EMAIL_SENT";
    }

    @Override
    public List<Measurement> measure(LocalDate day) {
        return List.of(Measurement.tenantWide(BigDecimal.valueOf(usage.emailsSent(day))));
    }
}
