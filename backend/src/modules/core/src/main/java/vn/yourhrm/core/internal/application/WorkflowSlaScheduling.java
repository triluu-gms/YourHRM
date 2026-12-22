package vn.yourhrm.core.internal.application;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import vn.yourhrm.core.internal.application.WorkflowSlaService.RunResult;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Core's workflow SLA entry in the job scheduler (ADR-0011, BR-CORE-057), next to {@code CoreJobScheduling} and with
 * the same switch {@code yhrm.core.jobs.enabled}: every 15 minutes (cron {@code yhrm.core.jobs.workflow-sla-cron})
 * reminders, SLA breaches and delegation start / end of every runnable tenant (suspended tenants are skipped). Each
 * task is handled once (idempotent), so a second instance only repeats the scan. The integration tests switch it off
 * and call {@link WorkflowSlaService#run}.
 */
// CORE-INTEGRATE: Dev4 SaaS scheduler - when the platform job scheduler takes Core's periodic jobs, register this run
// there (job type core.WorkflowSla, per tenant) instead of @Scheduled
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "yhrm.core.jobs.enabled", havingValue = "true")
class WorkflowSlaScheduling {

    private static final Logger log = LoggerFactory.getLogger(WorkflowSlaScheduling.class);
    private static final String ACTOR = "core-workflow-sla-job";

    private final WorkflowSlaService sla;
    private final CoreUserLifecycleJob tenants;
    private final BusinessClock clock;

    WorkflowSlaScheduling(WorkflowSlaService sla, CoreUserLifecycleJob tenants, BusinessClock clock) {
        this.sla = sla;
        this.tenants = tenants;
        this.clock = clock;
    }

    @Scheduled(cron = "${yhrm.core.jobs.workflow-sla-cron:0 */15 * * * *}", zone = "Asia/Ho_Chi_Minh")
    void run() {
        for (UUID tenant : tenants.runnableTenants()) {
            try {
                TenantContext.runWith(new TenantContext(tenant, null, ACTOR, null, null), () -> {
                    RunResult r = sla.run(clock.now());
                    if (r.reminders() + r.breaches() + r.delegations() + r.failures() > 0) {
                        log.info("Workflow SLA run of tenant {}: {}", tenant, r);
                    }
                });
            } catch (RuntimeException e) {
                log.error("Workflow SLA run of tenant {} failed: {}", tenant, e.toString());
            }
        }
    }
}
