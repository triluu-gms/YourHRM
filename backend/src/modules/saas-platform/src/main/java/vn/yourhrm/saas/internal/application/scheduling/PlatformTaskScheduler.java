package vn.yourhrm.saas.internal.application.scheduling;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.infra.SchedulerLockDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.scheduling.ScheduledTask;

/**
 * The SaaS job scheduler's trigger side (ADR-0011 decision 4, PR-17): runs every {@link ScheduledTask} bean of every
 * module on its cron (Vietnam time by default) or fixed delay, on its own thread pool.
 *
 * <p><b>Single runner.</b> Each run first takes the session advisory lock {@code hashtextextended('yhrm.task:' ||
 * name, 0)} on a connection of the scheduler lock pool ({@link SchedulerLockDb}) and holds it for the whole run; an
 * instance that does not get it skips the tick ({@code SKIPPED_LOCKED}). So any number of instances may enable the
 * scheduler and a task never runs twice at once. CORE-P2-21: a session lock needs a direct server session, so in
 * production {@code yhrm.scheduler.datasource.url} points past PgBouncer (transaction mode) straight to PostgreSQL;
 * unset, the SaaS pool is used (dev/test). Tasks stay idempotent: a run that dies is repeated on the next tick.
 *
 * <p>Ticks start only when {@code yhrm.saas.scheduler.enabled} (default true; the integration tests switch it off and
 * call {@link #runNow}). The last outcome of each task on this instance is kept in memory for the operator console.
 */
@Component
public class PlatformTaskScheduler implements org.springframework.beans.factory.DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(PlatformTaskScheduler.class);

    /** Outcomes of a run. */
    public enum Outcome { SUCCEEDED, FAILED, SKIPPED_LOCKED, RUNNING }

    /** A task with its schedule and the last run seen by this instance. */
    public record TaskView(String name, String cron, String zone, Duration fixedDelay, Outcome lastOutcome,
            Instant lastStartedAt, Instant lastFinishedAt, String lastError, long runs, long failures) {
    }

    private record Status(Outcome outcome, Instant startedAt, Instant finishedAt, String error, long runs,
            long failures) {
    }

    private final Map<String, ScheduledTask> tasks = new LinkedHashMap<>();
    private final Map<String, Status> status = new ConcurrentHashMap<>();
    private final SchedulerLockDb db;
    private final boolean enabled;
    private final int poolSize;
    private ThreadPoolTaskScheduler scheduler;

    public PlatformTaskScheduler(ObjectProvider<ScheduledTask> found, SchedulerLockDb db,
            @Value("${yhrm.saas.scheduler.enabled:true}") boolean enabled,
            @Value("${yhrm.saas.scheduler.pool-size:4}") int poolSize) {
        this.db = db;
        this.enabled = enabled;
        this.poolSize = poolSize;
        found.orderedStream().forEach(t -> {
            validate(t);
            if (tasks.putIfAbsent(t.name(), t) != null) {
                throw new IllegalStateException("Two scheduled tasks are named " + t.name());
            }
        });
    }

    private static void validate(ScheduledTask t) {
        if (t.name() == null || !t.name().matches("^[a-z]+\\.[A-Za-z0-9]+$")) {
            throw new IllegalStateException("Scheduled task name must be <module>.<Task>: " + t.name());
        }
        if ((t.cron() == null) == (t.fixedDelay() == null)) {
            throw new IllegalStateException("Scheduled task " + t.name() + " needs exactly one of cron / fixedDelay");
        }
        if (t.cron() != null) {
            new CronTrigger(t.cron(), ZoneId.of(t.zone())); // fails fast on a bad expression
        }
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        if (!enabled || tasks.isEmpty()) {
            log.info("Platform task scheduler {} ({} tasks registered)", enabled ? "has no tasks" : "disabled",
                    tasks.size());
            return;
        }
        scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(poolSize);
        scheduler.setThreadNamePrefix("yhrm-task-");
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        scheduler.initialize();
        for (ScheduledTask t : tasks.values()) {
            Runnable tick = () -> execute(t, new ScheduledTask.Run(t.name(), Instant.now(), false));
            if (t.cron() != null) {
                scheduler.schedule(tick, new CronTrigger(t.cron(), ZoneId.of(t.zone())));
            } else {
                scheduler.scheduleWithFixedDelay(tick, Instant.now().plus(t.fixedDelay()), t.fixedDelay());
            }
        }
        log.info("Platform task scheduler started with {} tasks: {}", tasks.size(), tasks.keySet());
    }

    @Override
    public void destroy() {
        if (scheduler != null) {
            scheduler.shutdown();
        }
    }

    /** Every registered task with the last run seen by this instance. */
    public List<TaskView> tasks() {
        List<TaskView> out = new ArrayList<>();
        for (ScheduledTask t : tasks.values()) {
            Status s = status.get(t.name());
            out.add(new TaskView(t.name(), t.cron(), t.cron() == null ? null : t.zone(), t.fixedDelay(),
                    s == null ? null : s.outcome(), s == null ? null : s.startedAt(),
                    s == null ? null : s.finishedAt(), s == null ? null : s.error(), s == null ? 0 : s.runs(),
                    s == null ? 0 : s.failures()));
        }
        out.sort(Comparator.comparing(TaskView::name));
        return out;
    }

    public Optional<ScheduledTask> find(String name) {
        return Optional.ofNullable(tasks.get(name));
    }

    /**
     * Runs {@code name} now on the calling thread, under the same single-runner lock as a scheduled tick. Returns
     * {@link Outcome#SKIPPED_LOCKED} when another run of the task holds the lock.
     */
    public Outcome runNow(String name) {
        ScheduledTask t = tasks.get(name);
        if (t == null) {
            throw ApiException.notFound("Scheduled task", name);
        }
        return execute(t, new ScheduledTask.Run(name, Instant.now(), true));
    }

    Outcome execute(ScheduledTask task, ScheduledTask.Run run) {
        String key = lockKey(task.name());
        try (Connection c = db.dataSource().getConnection()) {
            boolean autoCommit = c.getAutoCommit();
            c.setAutoCommit(true); // a session lock outside any transaction
            try {
                if (!tryLock(c, key)) {
                    log.debug("Scheduled task {} is running elsewhere; tick skipped", task.name());
                    record(task.name(), Outcome.SKIPPED_LOCKED, Instant.now(), null, false);
                    return Outcome.SKIPPED_LOCKED;
                }
                Instant started = Instant.now();
                record(task.name(), Outcome.RUNNING, started, null, false);
                try {
                    task.run(run);
                    record(task.name(), Outcome.SUCCEEDED, started, null, true);
                    return Outcome.SUCCEEDED;
                } catch (RuntimeException e) {
                    log.error("Scheduled task {} failed; retried on the next tick", task.name(), e);
                    record(task.name(), Outcome.FAILED, started, e.toString(), true);
                    return Outcome.FAILED;
                } finally {
                    unlock(c, key);
                }
            } finally {
                c.setAutoCommit(autoCommit);
            }
        } catch (SQLException e) {
            log.error("Scheduled task {}: no scheduler lock connection; tick skipped", task.name(), e);
            record(task.name(), Outcome.FAILED, Instant.now(), e.toString(), true);
            return Outcome.FAILED;
        }
    }

    private void record(String name, Outcome outcome, Instant started, String error, boolean finished) {
        status.compute(name, (k, old) -> {
            long runs = old == null ? 0 : old.runs();
            long failures = old == null ? 0 : old.failures();
            if (outcome == Outcome.SKIPPED_LOCKED) {
                return new Status(outcome, started, started, null, runs, failures);
            }
            if (finished) {
                runs++;
                failures += outcome == Outcome.FAILED ? 1 : 0;
            }
            return new Status(outcome, started, finished ? Instant.now() : null, error, runs, failures);
        });
    }

    /** The advisory-lock text key of a task (hashed by PostgreSQL with {@code hashtextextended}). */
    static String lockKey(String name) {
        return "yhrm.task:" + name;
    }

    private static boolean tryLock(Connection c, String key) throws SQLException {
        return query(c, "select pg_try_advisory_lock(hashtextextended(?, 0))", key);
    }

    private static void unlock(Connection c, String key) {
        try {
            query(c, "select pg_advisory_unlock(hashtextextended(?, 0))", key);
        } catch (SQLException e) {
            log.warn("Releasing the scheduler lock failed; it ends with the session", e);
        }
    }

    private static boolean query(Connection c, String sql, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

}
