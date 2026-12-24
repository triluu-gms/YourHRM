package vn.yourhrm.shared.common.scheduling;

import java.time.Duration;
import java.time.Instant;

/**
 * SPI of the SaaS job scheduler (ADR-0011 decision 4, PR-17): a module declares a recurring platform task as a bean
 * and the SaaS scheduler runs it on its cron or fixed delay. SaaS finds every implementation through this shared
 * interface (it imports no module), like {@code BusConsumer}.
 *
 * <p><b>Single runner:</b> however many application instances run the scheduler, at most one executes a given task at
 * a time (a PostgreSQL session advisory lock per task name, taken on the SaaS pool); an instance that finds the lock
 * held skips that tick. Tasks must still be idempotent and re-runnable (NFR-CORE-015): a crashed run is simply
 * repeated on the next tick.
 *
 * <p>Tasks run without a tenant context. A task that works per tenant binds each tenant itself (see Core's
 * {@code core.job_tenants()}).
 */
public interface ScheduledTask {

    /** Vietnam business time zone, the default for cron schedules. */
    String VN_ZONE = "Asia/Ho_Chi_Minh";

    /** Unique task name {@code <module>.<Task>}, e.g. {@code core.AuditSeal}; the lock key. */
    String name();

    /** Spring cron expression (six fields), or null when {@link #fixedDelay()} is used. */
    default String cron() {
        return null;
    }

    /** Delay between the end of one run and the start of the next, or null when {@link #cron()} is used. */
    default Duration fixedDelay() {
        return null;
    }

    /** Zone of {@link #cron()}. */
    default String zone() {
        return VN_ZONE;
    }

    /** Executes one run; an exception is logged and recorded as the run's failure (the next tick runs again). */
    void run(Run run);

    /**
     * One execution.
     *
     * @param scheduledAt the tick that triggered it (now for a manual run)
     * @param manual      started by an operator ("run now"), not by the schedule
     */
    record Run(String name, Instant scheduledAt, boolean manual) {
    }
}
