package vn.yourhrm.attendance.internal.application.jobs;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendanceJobs;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.api.AttendanceReminderJobs;
import vn.yourhrm.attendance.internal.application.leave.LeaveBalanceService;
import vn.yourhrm.attendance.internal.application.leave.LeaveBalanceService.RunSummary;
import vn.yourhrm.attendance.internal.application.period.CloseHoldService;
import vn.yourhrm.attendance.internal.application.period.PeriodService;
import vn.yourhrm.attendance.internal.application.timesheet.TimesheetProcessor;
import vn.yourhrm.attendance.internal.infra.jobs.AttendanceJobStore;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.tenancy.TenantStates;

/**
 * {@link AttendanceJobs}: the nightly run of T&amp;A, per tenant, as a system actor (no user, so the audit shows
 * SYSTEM), plus the platform step that keeps the partitions ahead. {@link #runAllTenants} and
 * {@link #remindAllTenants} are what the scheduler calls until the SaaS job scheduler takes over; each tenant runs in
 * its own {@code TenantContext}, so RLS confines it, and a failing tenant never stops the others.
 */
@Service
public class NightlyJobService implements AttendanceJobs {

    /** How far back the nightly recalculation reaches at most (the earliest open period otherwise). */
    static final int NIGHTLY_MAX_DAYS = 62;
    /** Without an open period the recalculation covers the last month. */
    static final int NIGHTLY_DEFAULT_DAYS = 31;
    /** Monthly leave runs (accrual, year end) on the first days of a month, so a missed night is caught up. */
    static final int MONTH_START_DAYS = 7;
    private static final String ACTOR = "att-nightly-job";
    private static final Logger log = LoggerFactory.getLogger(NightlyJobService.class);

    private final AttendanceJobStore store;
    private final PeriodService periods;
    private final TimesheetProcessor processor;
    private final LeaveBalanceService leave;
    private final CloseHoldService holds;
    private final AttendanceReminderJobs reminders;
    private final AuthorizationService authz;
    private final ObjectProvider<TenantStates> tenantStates;

    private static final String MODULE = "module.att";
    /** Dev4 ta-p2 (BR-ATT-084); field-injected to keep the constructor unchanged. */
    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<vn.yourhrm.attendance.internal.application.escalation.PendingEscalationService> escalation;
    private final EntitlementCheck entitlement;
    /** Dev4 ta-p2-r2 (D-ta-dev4-08); field-injected to keep the constructor unchanged. */
    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<vn.yourhrm.attendance.internal.application.signoff.TimesheetConfirmationService>
            confirmations;

    /** Dev4 ta-p2-r3 (D-ta-r2-dev4-05); field-injected to keep the constructor unchanged. */
    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<vn.yourhrm.attendance.internal.application.signoff.SignoffBaselineBackfill>
            baselineBackfill;

    NightlyJobService(AttendanceJobStore store, PeriodService periods, TimesheetProcessor processor,
            LeaveBalanceService leave, CloseHoldService holds, AttendanceReminderJobs reminders,
            AuthorizationService authz, ObjectProvider<TenantStates> tenantStates, EntitlementCheck entitlement) {
        this.entitlement = entitlement;
        this.store = store;
        this.periods = periods;
        this.processor = processor;
        this.leave = leave;
        this.holds = holds;
        this.reminders = reminders;
        this.authz = authz;
        this.tenantStates = tenantStates;
    }

    @Override
    public int maintainPartitions() {
        int created = store.maintainPartitions(PARTITION_MONTHS_AHEAD);
        if (created > 0) {
            log.info("T&A partitions: {} created ({} months ahead)", created, PARTITION_MONTHS_AHEAD);
        }
        return created;
    }

    @Override
    public NightlySummary runNightly(LocalDate today) {
        List<StepResult> steps = new ArrayList<>();
        // new work only where T&A is entitled (BR-SAAS-008); the hold reconciliation keeps existing data consistent
        List<UUID> les = entitledLegalEntities();
        if (les == null || !les.isEmpty()) {
            steps.add(step("PERIOD_REVIEW", () -> new StepResult("PERIOD_REVIEW",
                    periods.moveEndedPeriodsToReview(les), List.of())));
            // Dev4 ta-p2-r3 (D-ta-r2-dev4-05): baseline figures of answers / sign-offs older than round 2 (a no-op
            // once done), before the recalculation compares against them
            if (baselineBackfill != null && baselineBackfill.getIfAvailable() != null) {
                steps.add(step("SIGNOFF_BASELINE", () -> {
                    var r = baselineBackfill.getObject().run();
                    return new StepResult("SIGNOFF_BASELINE", r.confirmations() + r.signoffs(), List.of());
                }));
            }
            // end Dev4 ta-p2-r3
            steps.add(step("RECALCULATION", () -> recalculate(today, les)));
            steps.add(step("LEAVE_CARRY_EXPIRY", () -> leaveStep("LEAVE_CARRY_EXPIRY", perLegalEntity(les,
                    le -> le == null ? leave.systemExpireCarried(today) : leave.systemExpireCarried(today, le)))));
            if (toil != null) { // Dev3 ta-p2 (BR-ATT-050): expired TOIL is paid or forfeited
                steps.add(step("TOIL_EXPIRY", () -> {
                    var r = toil.systemExpire(today);
                    return new StepResult("TOIL_EXPIRY", r.lots(), List.of());
                }));
            }
            if (today.getDayOfMonth() <= MONTH_START_DAYS) {
                YearMonth current = YearMonth.from(today);
                for (YearMonth m : List.of(current.minusMonths(1), current)) {
                    steps.add(step("LEAVE_ACCRUAL", () -> leaveStep("LEAVE_ACCRUAL", perLegalEntity(les,
                            le -> le == null ? leave.systemAccrual(m) : leave.systemAccrual(m, le)))));
                }
                int year = today.getYear() - 1;
                steps.add(step("LEAVE_YEAR_END", () -> leaveStep("LEAVE_YEAR_END", perLegalEntity(les,
                        le -> le == null ? leave.systemYearEnd(year) : leave.systemYearEnd(year, le)))));
            }
            // Dev4 ta-p2, BR-ATT-084: escalate requests pending before the close
            if (escalation != null && escalation.getIfAvailable() != null) {
                steps.add(step("ESCALATION", () -> {
                    var runs = les == null ? escalation.getObject().run(null, "JOB")
                            : les.stream().flatMap(le -> escalation.getObject().run(le, "JOB").stream()).toList();
                    return new StepResult("ESCALATION", runs.stream().mapToInt(r -> r.escalated()).sum(),
                            runs.stream().flatMap(r -> r.failures().stream()).toList());
                }));
            }
            // Dev4 ta-p2-r2 (D-ta-dev4-08): tell employees their timesheet confirmation window is open
            if (confirmations != null && confirmations.getIfAvailable() != null) {
                steps.add(step("CONFIRM_WINDOW_NOTICE", () -> new StepResult("CONFIRM_WINDOW_NOTICE",
                        confirmations.getObject().notifyOpenWindows(today), List.of())));
            }
        } else {
            log.info("T&A nightly run of tenant {}: T&A is not entitled, only the hold reconciliation runs",
                    TenantContext.current().tenantId());
        }
        steps.add(step("HOLD_RECONCILIATION", () -> {
            List<String> incidents = holds.reconcile();
            incidents.forEach(i -> log.warn("Close-hold reconciliation (tenant {}): {}",
                    TenantContext.current().tenantId(), i));
            return new StepResult("HOLD_RECONCILIATION", incidents.size(), incidents);
        }));
        return new NightlySummary(today, steps);
    }

    // Dev3 ta-p2 (BR-ATT-050)
    private vn.yourhrm.attendance.internal.application.toil.ToilService toil;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setToilService(vn.yourhrm.attendance.internal.application.toil.ToilService toil) {
        this.toil = toil;
    }
    // end Dev3 ta-p2

    /** The manual run for the caller's tenant: {@code att.job.run} with tenant-wide scope. */
    public NightlySummary runInScope(LocalDate today) {
        if (!authz.hasTenantWidePermission(AttendancePermissions.JOB_RUN)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "tenant-scope-required",
                    "Running the nightly job needs att.job.run for the whole tenant");
        }
        maintainPartitions();
        return runNightly(today);
    }

    /** Partitions, then the nightly run of every tenant with T&amp;A data. */
    public void runAllTenants(LocalDate today) {
        try {
            maintainPartitions();
        } catch (RuntimeException e) {
            log.error("T&A partition maintenance failed: {}", e.toString());
        }
        for (UUID tenant : runnable(store.tenants())) {
            inTenant(tenant, () -> {
                NightlySummary s = runNightly(today);
                if (s.failed()) {
                    log.warn("T&A nightly run of tenant {} on {} had failures: {}", tenant, today, s.steps().stream()
                            .filter(x -> !x.failures().isEmpty()).toList());
                } else {
                    log.info("T&A nightly run of tenant {} on {}: {}", tenant, today, s.steps());
                }
            });
        }
    }

    /** The morning reminders of every tenant with T&amp;A data (BR-ATT-082). */
    public void remindAllTenants(LocalDate today) {
        for (UUID tenant : runnable(store.tenants())) {
            inTenant(tenant, () -> {
                if (!entitlement.isEnabled(MODULE, null)) {
                    log.info("T&A reminders of tenant {} skipped: T&A is not entitled", tenant);
                    return;
                }
                var s = reminders.runDaily(today);
                log.info("T&A reminders of tenant {} on {}: {}", tenant, today, s);
            });
        }
    }

    // ------------------------------------------------------------------------------------------------ steps

    /**
     * The legal entities T&amp;A is entitled for today, or null when that is every one of them (the runs then go
     * tenant-wide, as before entitlements); empty when none.
     */
    private List<UUID> entitledLegalEntities() {
        List<UUID> all = store.legalEntities();
        List<UUID> on = all.stream().filter(le -> entitlement.isEnabled(MODULE, le)).toList();
        if (all.isEmpty()) {
            return entitlement.isEnabled(MODULE, null) ? null : List.of();
        }
        return on.size() == all.size() ? null : on;
    }

    /** {@code run} tenant-wide (null) or once per entitled legal entity, as one summary. */
    private static RunSummary perLegalEntity(List<UUID> les, Function<UUID, RunSummary> run) {
        if (les == null) {
            return run.apply(null);
        }
        RunSummary total = null;
        for (UUID le : les) {
            RunSummary r = run.apply(le);
            if (total == null) {
                total = r;
                continue;
            }
            List<String> flagged = new ArrayList<>(total.flagged());
            flagged.addAll(r.flagged());
            Map<UUID, String> failures = new LinkedHashMap<>(total.failures());
            failures.putAll(r.failures());
            total = new RunSummary(total.run(), total.employments() + r.employments(), total.written() + r.written(),
                    total.skipped() + r.skipped(), flagged, failures);
        }
        return total != null ? total : new RunSummary(null, 0, 0, 0, List.of(), Map.of());
    }

    private StepResult recalculate(LocalDate today, List<UUID> les) {
        LocalDate floor = today.minusDays(NIGHTLY_MAX_DAYS);
        LocalDate from = store.earliestOpenPeriodStart().orElse(today.minusDays(NIGHTLY_DEFAULT_DAYS));
        if (from.isBefore(floor)) {
            from = floor;
        }
        LocalDate start = from;
        List<UUID> emps = store.employmentsBetween(start, today, les);
        var summary = processor.recomputeAll(emps, from, today);
        return new StepResult("RECALCULATION", emps.size(), summary.failures());
    }

    private static StepResult leaveStep(String name, RunSummary r) {
        List<String> failures = r.failures().entrySet().stream().map(e -> e.getKey() + ": " + e.getValue()).toList();
        return new StepResult(name, r.written(), failures);
    }

    private static StepResult step(String name, Supplier<StepResult> s) {
        try {
            return s.get();
        } catch (RuntimeException e) {
            log.warn("T&A nightly step {} failed: {}", name, e.toString());
            return new StepResult(name, 0, List.of(e.getClass().getSimpleName() + ": " + e.getMessage()));
        }
    }

    private static void inTenant(UUID tenantId, Runnable r) {
        try {
            TenantContext.runWith(new TenantContext(tenantId, null, ACTOR, null, null), r);
        } catch (RuntimeException e) {
            log.error("T&A job of tenant {} failed: {}", tenantId, e.toString());
        }
    }

    /**
     * Tenants whose jobs may run: a SUSPENDED or TERMINATING tenant's scheduled work waits until it is reactivated
     * (ADR-0011 §6, US-SAAS-002).
     */
    private List<UUID> runnable(List<UUID> tenants) {
        TenantStates states = tenantStates.getIfAvailable();
        if (states == null) {
            return tenants;
        }
        return tenants.stream().filter(t -> {
            boolean run = states.of(t).mayRunJobs();
            if (!run) {
                log.info("Tenant {} is suspended: its scheduled jobs are paused", t);
            }
            return run;
        }).toList();
    }
}
