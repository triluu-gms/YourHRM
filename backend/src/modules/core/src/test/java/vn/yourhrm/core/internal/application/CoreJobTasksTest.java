package vn.yourhrm.core.internal.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.support.CronExpression;
import vn.yourhrm.shared.common.scheduling.ScheduledTask;
import vn.yourhrm.shared.common.time.BusinessClock;

/** Core's periodic jobs on the SaaS scheduler SPI (ADR-0011): names, schedules and per-tenant isolation. */
class CoreJobTasksTest {

    private final CoreUserLifecycleJob jobs = mock(CoreUserLifecycleJob.class);
    private final RoleGrantExpiryJob expiry = mock(RoleGrantExpiryJob.class);
    private final NotificationService notifications = mock(NotificationService.class);
    private final WorkflowSlaService sla = mock(WorkflowSlaService.class);
    private final DocumentService documents = mock(DocumentService.class);
    private final BusinessClock clock = new BusinessClock(Clock.fixed(Instant.parse("2026-12-22T03:00:00Z"),
            ZoneOffset.UTC));
    private final CoreJobTasks config = new CoreJobTasks();

    private List<ScheduledTask> tasks() {
        return List.of(config.coreDailyLifecycleTask(jobs, clock, "0 5 0 * * *"),
                config.coreAccessRevocationTask(jobs, "0 */15 * * * *"),
                config.coreRoleGrantExpiryTask(jobs, expiry, clock, "0 10 0 * * *"),
                config.coreNotificationDispatchTask(jobs, notifications, "0 * * * * *"),
                config.coreWorkflowSlaTask(jobs, sla, clock, "0 */15 * * * *"),
                config.coreDocumentScanWatchTask(jobs, documents, "30 * * * * *", java.time.Duration.ofSeconds(60)));
    }

    @Test
    void everyJobIsAUniquelyNamedCronTaskInVietnamTime() {
        List<ScheduledTask> tasks = tasks();
        assertThat(tasks).extracting(ScheduledTask::name).doesNotHaveDuplicates().containsExactly(
                "core.DailyLifecycle", "core.AccessRevocations", "core.RoleGrantExpiry", "core.NotificationDispatch",
                "core.WorkflowSla", "core.DocumentScanWatch");
        assertThat(tasks).allSatisfy(t -> {
            assertThat(CronExpression.isValidExpression(t.cron())).isTrue();
            assertThat(t.fixedDelay()).isNull();
            assertThat(t.zone()).isEqualTo(ScheduledTask.VN_ZONE);
        });
    }

    @Test
    void perTenantJobsRunForEveryRunnableTenantAndOneFailureDoesNotStopTheOthers() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        when(jobs.runnableTenants()).thenReturn(List.of(a, b));
        when(sla.run(any())).thenThrow(new IllegalStateException("boom"))
                .thenReturn(new WorkflowSlaService.RunResult(0, 0, 0, 0));
        ScheduledTask.Run run = new ScheduledTask.Run("x", Instant.now(), true);
        tasks().get(4).run(run);
        verify(sla, times(2)).run(clock.now());

        tasks().get(3).run(run);
        verify(notifications, times(2)).dispatchDue();
        tasks().get(2).run(run);
        verify(expiry, times(2)).run(clock.today());
        tasks().get(0).run(run);
        verify(jobs).runAllTenants(clock.today());
        tasks().get(5).run(run);
        verify(documents, times(2)).watchScans(java.time.Duration.ofSeconds(60));
    }
}
