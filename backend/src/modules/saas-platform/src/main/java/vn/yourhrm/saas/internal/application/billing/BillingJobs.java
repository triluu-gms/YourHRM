package vn.yourhrm.saas.internal.application.billing;

import java.time.LocalDate;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.application.billing.InvoiceService.InvoiceView;
import vn.yourhrm.saas.internal.application.billing.InvoiceService.RunReport;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * The billing's nightly work (Phase 2): yesterday's usage metering (BR-SAAS-013), on the first day of a month the
 * invoice drafts of the periods that ended (BR-SAAS-014; issued at once when {@code yhrm.saas.billing.auto-issue},
 * else reviewed and issued by COMMERCIAL_ADMIN, D-dev1-08), then dunning (BR-SAAS-017) and trial expiry
 * (BR-SAAS-005). Each part runs on its own so one failing never stops the others. Called by {@code BillingScheduling}
 * and the back-office "run now" endpoints.
 */
@Component
public class BillingJobs {

    private static final Logger log = LoggerFactory.getLogger(BillingJobs.class);

    private final UsageMeteringService metering;
    private final InvoiceService invoices;
    private final boolean autoIssue;
    private final org.springframework.beans.factory.ObjectProvider<NightlyStep> steps;

    /** A further nightly step (dunning, trial expiry …) run after the invoices. */
    public interface NightlyStep {
        String name();

        Object run(LocalDate today);
    }

    public BillingJobs(UsageMeteringService metering, InvoiceService invoices,
            org.springframework.beans.factory.ObjectProvider<NightlyStep> nightlySteps,
            @Value("${yhrm.saas.billing.auto-issue:false}") boolean autoIssue) {
        this.metering = metering;
        this.invoices = invoices;
        this.autoIssue = autoIssue;
        this.steps = nightlySteps;
    }

    /** Drafts (and, with auto-issue, issues) the invoices of the periods ending the day before {@code day}. */
    public RunReport invoiceRun(LocalDate day) {
        return invoices.generateDue(day, t -> {
            Optional<InvoiceView> draft = invoices.draftIfPeriodEnded(t, day.minusDays(1));
            if (autoIssue && draft.isPresent()) {
                // approved only: the e-invoice dispatcher calls the provider outside this run (D-dev1-10)
                return Optional.of(invoices.approve(t, draft.get().invoice().id()));
            }
            return draft;
        });
    }

    public void nightly(LocalDate today) {
        part("metering", () -> metering.meterDay(today.minusDays(1)));
        if (today.getDayOfMonth() == 1) {
            part("invoices", () -> invoiceRun(today));
        }
        steps.orderedStream().forEach(step -> part(step.name(), () -> step.run(today)));
    }

    private void part(String name, Callable<Object> work) {
        try {
            Object result = PlatformContext.call("billing-" + name, work);
            log.info("Billing job {}: {}", name, result);
        } catch (Exception e) {
            log.error("Billing job {} failed", name, e);
        }
    }
}
