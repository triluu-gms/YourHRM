package vn.yourhrm.payroll.internal.application.jobs;

import vn.yourhrm.shared.common.tenancy.TenantStates;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.PayrollRetentionPolicies.Policy;
import vn.yourhrm.payroll.internal.application.jobs.HoldReconciliation.Incident;
import vn.yourhrm.payroll.internal.application.paygroup.PayCalendarReminderService;
import vn.yourhrm.payroll.internal.application.paygroup.PayrollNotifications;
import vn.yourhrm.payroll.internal.application.retention.PayrollRetentionService;
import vn.yourhrm.payroll.internal.application.retention.PayrollRetentionService.ArchiveResult;
import vn.yourhrm.payroll.internal.infra.jobs.PayJobStore;
import vn.yourhrm.payroll.internal.infra.jobs.PayJobStore.Expired;
import vn.yourhrm.payroll.internal.infra.jobs.PayJobStore.Report;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The payroll nightly job per tenant (BR-PAY-084, BR-PAY-123; decisions P21-01, P21-02), run by
 * {@code PayrollJobScheduling} until the SaaS job scheduler exists, or by hand ({@code pay.job.run}). Steps, each
 * isolated so one failure never stops the others:
 * <ol>
 * <li>{@code HOLD_RECONCILIATION}: run states against T&amp;A holds and periods ({@link HoldReconciliation}); every
 * drift is an incident.</li>
 * <li>{@code RESULT_ARCHIVE}: result lines of frozen runs older than 36 months are compacted into
 * {@code pay.result_archive} (US-PAY-113). Dropping the monthly partition stays an operations step.</li>
 * <li>{@code RETENTION_REVIEW}: per legal entity and retention class, the records whose retention period (years from
 * LPS as of today) has ended, and the classes whose period is unresolved (missing LPS value: kept). Nothing is ever
 * deleted here: disposal belongs to the SaaS retention scheduler (legal holds, DSR, archive manifest).</li>
 * </ol>
 * Each run writes one {@code pay.job_report}; a report with incidents notifies the holders of {@code pay.job.view}.
 *
 * <p>These steps keep existing data consistent and retained, so they run whatever the subscription says (an ended
 * module's data stays read-only, not unattended). The pay-calendar reminders create new work: only where payroll is
 * entitled (BR-SAAS-008).
 */
@Service
public class PayrollNightlyJob {

    public static final String JOB = "NIGHTLY";
    private static final String ACTOR = "pay-nightly-job";
    private static final int MAX_REPORTS = 100;
    private static final DateTimeFormatter VN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Logger log = LoggerFactory.getLogger(PayrollNightlyJob.class);

    /** One step: {@code count} = items handled, {@code incidents} = drifts, {@code items} = information. */
    public record Step(String step, int count, List<Map<String, Object>> incidents, List<Map<String, Object>> items,
            List<String> failures) {
    }

    public record NightlyReport(UUID id, LocalDate runOn, String trigger, String outcome, int incidentCount,
            List<Step> steps) {
    }

    private final PayJobStore store;
    private final HoldReconciliation holds;
    private final PayrollRetentionService retention;
    private final PayCalendarReminderService reminders;
    private final ObjectProvider<Notifications> notifications;
    private final AuthorizationService authz;
    private final ObjectProvider<TenantStates> tenantStates;
    private final JsonMapper json;

    private final EntitlementCheck entitlement;

    PayrollNightlyJob(PayJobStore store, HoldReconciliation holds, PayrollRetentionService retention,
            PayCalendarReminderService reminders, ObjectProvider<Notifications> notifications,
            AuthorizationService authz, JsonMapper json, ObjectProvider<TenantStates> tenantStates,
            EntitlementCheck entitlement) {
        this.entitlement = entitlement;
        this.store = store;
        this.holds = holds;
        this.retention = retention;
        this.reminders = reminders;
        this.notifications = notifications;
        this.authz = authz;
        this.json = json;
        this.tenantStates = tenantStates;
    }

    // ------------------------------------------------------------------------------------------------ entry points

    /** The manual run for the caller's tenant: {@code pay.job.run} with tenant-wide scope. */
    public NightlyReport runInScope(LocalDate today) {
        requireTenantWide(PayrollPermissions.JOB_RUN);
        return run(today, "MANUAL", TenantContext.current().userAccountId());
    }

    /** The nightly run of every tenant with payroll data; a failing tenant never stops the others. */
    public void runAllTenants(LocalDate today) {
        for (UUID tenant : runnable(store.tenants())) {
            inTenant(tenant, () -> {
                NightlyReport r = run(today, "SCHEDULED", null);
                if ("OK".equals(r.outcome())) {
                    log.info("Payroll nightly job of tenant {} on {}: OK", tenant, today);
                } else {
                    log.warn("Payroll nightly job of tenant {} on {}: {} ({} incidents)", tenant, today,
                            r.outcome(), r.incidentCount());
                }
            });
        }
    }

    /** The pay-calendar approval reminders of every tenant (US-PAY-019), until the SaaS scheduler exists. */
    public void remindAllTenants(LocalDate today) {
        for (UUID tenant : runnable(store.tenants())) {
            inTenant(tenant, () -> {
                if (!entitlement.isEnabled("module.pay", null)) {
                    log.info("Payroll reminders of tenant {} skipped: payroll is not entitled", tenant);
                    return;
                }
                log.info("Payroll reminders of tenant {} on {}: {}", tenant, today, reminders.runDaily(today));
            });
        }
    }

    public List<Report> reports(Integer limit) {
        requireTenantWide(PayrollPermissions.JOB_VIEW);
        int n = limit == null || limit < 1 ? 30 : Math.min(limit, MAX_REPORTS);
        return store.reports(JOB, n);
    }

    public Report report(UUID id) {
        requireTenantWide(PayrollPermissions.JOB_VIEW);
        return store.report(id).orElseThrow(() -> ApiException.notFound("Job report", id));
    }

    // ------------------------------------------------------------------------------------------------ the run

    /** Runs every step in the current tenant and stores the report. */
    NightlyReport run(LocalDate today, String trigger, UUID by) {
        Instant started = Instant.now();
        List<Step> steps = new ArrayList<>();
        steps.add(step("HOLD_RECONCILIATION", () -> reconciliation(today)));
        steps.add(step("RESULT_ARCHIVE", () -> archive(today)));
        steps.add(step("RETENTION_REVIEW", () -> retentionReview(today)));
        int incidents = steps.stream().mapToInt(s -> s.incidents().size()).sum();
        boolean failed = steps.stream().anyMatch(s -> !s.failures().isEmpty());
        String outcome = failed ? "FAILED" : incidents > 0 ? "INCIDENTS" : "OK";
        UUID id = store.insertReport(JOB, today, trigger, outcome, incidents, json.writeValueAsString(steps), started,
                by);
        NightlyReport report = new NightlyReport(id, today, trigger, outcome, incidents, steps);
        if (!"OK".equals(outcome)) {
            notify(report);
        }
        return report;
    }

    private Step reconciliation(LocalDate today) {
        List<Incident> found = holds.reconcile(today);
        List<Map<String, Object>> incidents = new ArrayList<>();
        for (Incident i : found) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("code", i.code());
            m.put("runId", i.runId());
            m.put("runNo", i.runNo());
            m.put("runStatus", i.runStatus());
            m.put("attPeriodId", i.attPeriodId());
            m.put("employmentId", i.employmentId());
            m.put("resultVersion", i.resultVersion());
            m.put("detail", i.detail());
            incidents.add(m);
        }
        return new Step("HOLD_RECONCILIATION", found.size(), incidents, List.of(), List.of());
    }

    private Step archive(LocalDate today) {
        ArchiveResult r = retention.archiveDue(today);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("beforeMonth", r.beforeMonth().toString());
        item.put("runs", r.runs());
        item.put("employees", r.employees());
        return new Step("RESULT_ARCHIVE", r.employees(), List.of(), List.of(item), List.of());
    }

    private Step retentionReview(LocalDate today) {
        List<Map<String, Object>> items = new ArrayList<>();
        int expired = 0;
        for (UUID le : store.retentionLegalEntities()) {
            for (Policy p : retention.policies(le, today)) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("legalEntityId", le);
                m.put("category", p.category());
                m.put("paramKey", p.paramKey());
                if (!p.resolved()) {
                    m.put("code", "RETENTION_UNRESOLVED");
                    items.add(m);
                    continue;
                }
                LocalDate cutoff = today.minusYears(p.years());
                Expired e = store.expired(p.category(), le, cutoff);
                if (e.count() > 0) {
                    m.put("code", "RETENTION_ENDED");
                    m.put("years", p.years());
                    m.put("anchoredBefore", cutoff.toString());
                    m.put("records", e.count());
                    m.put("oldestAnchor", e.oldestAnchor() == null ? null : e.oldestAnchor().toString());
                    items.add(m);
                    expired += e.count();
                }
            }
        }
        return new Step("RETENTION_REVIEW", expired, List.of(), items, List.of());
    }

    private void notify(NightlyReport r) {
        Notifications n = notifications.getIfAvailable();
        if (n == null) {
            return;
        }
        try {
            n.send(new SendRequest(PayrollNotifications.JOB_INCIDENTS, "pay",
                    new Recipients(null, List.of(Audience.permission(PayrollPermissions.JOB_VIEW,
                            new AuthorizationTarget.Tenant()))),
                    Map.of("runOn", VN_DATE.format(r.runOn()), "outcome", r.outcome(),
                            "incidents", String.valueOf(r.incidentCount())),
                    "pay.job_report", r.id(), "/payroll/jobs/" + r.id(), "pay-job-" + r.id(), null));
        } catch (RuntimeException e) {
            log.warn("Notifying the payroll job report {} failed: {}", r.id(), e.toString());
        }
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private void requireTenantWide(String permission) {
        if (!authz.hasTenantWidePermission(permission)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "tenant-scope-required",
                    "The payroll nightly job needs " + permission + " for the whole tenant");
        }
    }

    private static Step step(String name, Supplier<Step> s) {
        try {
            return s.get();
        } catch (RuntimeException e) {
            log.warn("Payroll nightly step {} failed: {}", name, e.toString());
            return new Step(name, 0, List.of(), List.of(), List.of(e.getClass().getSimpleName() + ": "
                    + e.getMessage()));
        }
    }

    private static void inTenant(UUID tenantId, Runnable r) {
        try {
            TenantContext.runWith(new TenantContext(tenantId, null, ACTOR, null, null), r);
        } catch (RuntimeException e) {
            log.error("Payroll job of tenant {} failed: {}", tenantId, e.toString());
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
