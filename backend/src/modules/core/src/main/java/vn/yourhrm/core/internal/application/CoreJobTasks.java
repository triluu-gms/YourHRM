package vn.yourhrm.core.internal.application;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import vn.yourhrm.core.internal.application.AuditTasks.CoreTask;
import vn.yourhrm.core.internal.application.WorkflowSlaService.RunResult;
import vn.yourhrm.shared.common.scheduling.ScheduledTask;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Core's periodic per-tenant jobs as platform scheduled tasks on the SaaS job scheduler (ADR-0011 decision 4; they
 * were Spring {@code @Scheduled} methods in {@code CoreJobScheduling}, {@code AccessConfigJobScheduling} and
 * {@code WorkflowSlaScheduling}). The scheduler gives each task a single runner across instances (session advisory
 * lock per task name, like {@link AuditTasks}); every step stays idempotent, so a crashed run is simply repeated.
 * Registered when {@code yhrm.core.jobs.enabled=true}; the scheduler's own switch {@code yhrm.saas.scheduler.enabled}
 * starts the ticks. Integration tests switch both off and call the jobs directly. Crons run in Vietnam time:
 * <ul>
 *   <li>{@code core.DailyLifecycle} ({@code yhrm.core.jobs.daily-cron}, 00:05): user lifecycle, effective-date
 *       events and the due reorg package activations of every runnable tenant (NFR-CORE-015,
 *       {@link CoreUserLifecycleJob});</li>
 *   <li>{@code core.AccessRevocations} ({@code yhrm.core.jobs.revocation-cron}, every 15 min);</li>
 *   <li>{@code core.RoleGrantExpiry} ({@code yhrm.core.jobs.role-grant-expiry-cron}, 00:10; BR-CORE-036);</li>
 *   <li>{@code core.NotificationDispatch} ({@code yhrm.core.jobs.notification-dispatch-cron}, every minute):
 *       scheduled sends, end of quiet hours, digests (BR-CORE-073);</li>
 *   <li>{@code core.WorkflowSla} ({@code yhrm.core.jobs.workflow-sla-cron}, every 15 min): reminders, SLA breaches
 *       and delegation start / end (BR-CORE-057, BR-CORE-055);</li>
 *   <li>{@code core.DocumentScanWatch} ({@code yhrm.core.jobs.document-scan-watch-cron}, every minute): the 60 s scan
 *       budget of uploads (NFR-CORE-010).</li>
 * </ul>
 * Suspended tenants are skipped ({@link CoreUserLifecycleJob#runnableTenants}); one tenant's failure never stops the
 * others.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "yhrm.core.jobs.enabled", havingValue = "true")
class CoreJobTasks {

    private static final Logger log = LoggerFactory.getLogger(CoreJobTasks.class);

    @Bean
    ScheduledTask coreDailyLifecycleTask(CoreUserLifecycleJob jobs, BusinessClock clock,
            @Value("${yhrm.core.jobs.daily-cron:0 5 0 * * *}") String cron) {
        return new CoreTask("core.DailyLifecycle", cron, null, run -> jobs.runAllTenants(clock.today()));
    }

    @Bean
    ScheduledTask coreAccessRevocationTask(CoreUserLifecycleJob jobs,
            @Value("${yhrm.core.jobs.revocation-cron:0 */15 * * * *}") String cron) {
        return new CoreTask("core.AccessRevocations", cron, null, run -> jobs.revocationsAllTenants());
    }

    @Bean
    ScheduledTask coreRoleGrantExpiryTask(CoreUserLifecycleJob tenants, RoleGrantExpiryJob expiry,
            BusinessClock clock, @Value("${yhrm.core.jobs.role-grant-expiry-cron:0 10 0 * * *}") String cron) {
        return new CoreTask("core.RoleGrantExpiry", cron, null,
                run -> forEachTenant(tenants, "core-role-grant-expiry", () -> expiry.run(clock.today())));
    }

    @Bean
    ScheduledTask coreNotificationDispatchTask(CoreUserLifecycleJob tenants, NotificationService notifications,
            @Value("${yhrm.core.jobs.notification-dispatch-cron:0 * * * * *}") String cron) {
        return new CoreTask("core.NotificationDispatch", cron, null,
                run -> forEachTenant(tenants, "core-notification-dispatch", notifications::dispatchDue));
    }

    @Bean
    ScheduledTask coreWorkflowSlaTask(CoreUserLifecycleJob tenants, WorkflowSlaService sla, BusinessClock clock,
            @Value("${yhrm.core.jobs.workflow-sla-cron:0 */15 * * * *}") String cron) {
        Runnable body = () -> {
            RunResult r = sla.run(clock.now());
            if (r.reminders() + r.breaches() + r.delegations() + r.failures() > 0) {
                log.info("Workflow SLA run of tenant {}: {}", TenantContext.current().tenantId(), r);
            }
        };
        return new CoreTask("core.WorkflowSla", cron, null,
                run -> forEachTenant(tenants, "core-workflow-sla-job", body));
    }

    /** NFR-CORE-010 (P2C Dev1): uploads not scanned within the budget are marked ERROR and, with Core's scanner, rescanned. */
    @Bean
    ScheduledTask coreDocumentScanWatchTask(CoreUserLifecycleJob tenants, DocumentService documents,
            @Value("${yhrm.core.jobs.document-scan-watch-cron:30 * * * * *}") String cron,
            @Value("${yhrm.documents.malware-scan.timeout:60s}") java.time.Duration timeout) {
        return new CoreTask("core.DocumentScanWatch", cron, null,
                run -> forEachTenant(tenants, "core-document-scan-watch", () -> documents.watchScans(timeout)));
    }

    private static void forEachTenant(CoreUserLifecycleJob tenants, String actor, Runnable body) {
        for (UUID tenant : tenants.runnableTenants()) {
            try {
                TenantContext.runWith(new TenantContext(tenant, null, actor, null, null), body);
            } catch (RuntimeException e) {
                log.error("Core job {} of tenant {} failed: {}", actor, tenant, e.toString());
            }
        }
    }
}
