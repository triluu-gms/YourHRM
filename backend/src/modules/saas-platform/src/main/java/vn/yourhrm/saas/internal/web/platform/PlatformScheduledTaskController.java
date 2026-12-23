package vn.yourhrm.saas.internal.web.platform;

import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.scheduling.PlatformTaskScheduler;
import vn.yourhrm.saas.internal.application.scheduling.PlatformTaskScheduler.Outcome;
import vn.yourhrm.saas.internal.application.scheduling.PlatformTaskScheduler.TaskView;
import vn.yourhrm.shared.auth.api.RequiresPlatformRole;

/**
 * Operator view of the platform scheduled tasks (ADR-0011): schedule and last run per task on this instance, and
 * "run now" under the same single-runner lock as the schedule.
 */
@RestController
@RequestMapping("/api/v1/platform/ops/scheduled-tasks")
class PlatformScheduledTaskController {

    record RunResult(String name, Outcome outcome) {
    }

    private final PlatformTaskScheduler scheduler;

    PlatformScheduledTaskController(PlatformTaskScheduler scheduler) {
        this.scheduler = scheduler;
    }

    @GetMapping
    @RequiresPlatformRole(PLATFORM_OPS)
    public List<TaskView> list() {
        return scheduler.tasks();
    }

    @PostMapping("/{name}/run")
    @RequiresPlatformRole(PLATFORM_OPS)
    public RunResult run(@PathVariable String name) {
        return new RunResult(name, scheduler.runNow(name));
    }
}
