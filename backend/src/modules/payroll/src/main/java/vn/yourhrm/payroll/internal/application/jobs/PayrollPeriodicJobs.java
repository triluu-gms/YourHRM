package vn.yourhrm.payroll.internal.application.jobs;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.api.PayrollResidencyJobs;
import vn.yourhrm.payroll.api.PayslipJobs;
import vn.yourhrm.payroll.internal.application.jobs.PayrollNightlyJob.Step;
import vn.yourhrm.payroll.internal.infra.jobs.PayJobStore;
import vn.yourhrm.shared.auth.api.EntitlementCheck;

/**
 * The scheduled payroll jobs besides the nightly one (review 2026-12-07 X4), run per tenant by
 * {@code PayrollJobScheduling} until the SaaS job scheduler exists:
 * <ul>
 * <li>{@code PAYSLIP_PUBLISH} (hourly, BR-PAY-101, US-PAY-094): {@link PayslipJobs#publishDue} issues the payslips of
 * approved runs that have none and publishes the payslips whose time has come. Idempotent: a payslip is published and
 * delivered once (a second instance finds it no longer PENDING). A report is stored only when the run did something
 * or failed, so the hourly beat does not flood {@code pay.job_report}.</li>
 * <li>{@code RESIDENCY_CHECK} (monthly, BR-PAY-065, US-PAY-077): {@link PayrollResidencyJobs#runMonthly} for every
 * legal entity as of the last day of the previous month (the month just ended, so the January run still closes the
 * previous tax year). Re-runnable; always reported. A flagged check (People's residency differs) is an incident for
 * C&amp;B to send or dismiss.</li>
 * </ul>
 * Background work honours the subscription (BR-SAAS-010, like the nightly reminders): a tenant without
 * {@code module.pay} today is skipped, and inside a tenant only the legal entities entitled today get new work
 * (payslips of other legal entities stay PENDING, their residency is not checked).
 * The manual triggers stay where they were: {@code POST /payslips/publish-due} and
 * {@code POST /pit/residency-checks/run} (per legal entity).
 */
@Service
public class PayrollPeriodicJobs {

    public static final String PAYSLIP_PUBLISH = "PAYSLIP_PUBLISH";
    public static final String RESIDENCY_CHECK = "RESIDENCY_CHECK";
    private static final String MODULE = "module.pay";
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Logger log = LoggerFactory.getLogger(PayrollPeriodicJobs.class);

    /** A stored report of one tenant ({@code id} null when nothing happened and nothing was stored). */
    public record JobRun(UUID id, String jobCode, LocalDate runOn, String outcome, int incidentCount, Step step) {
    }

    private final PayJobStore store;
    private final PayslipJobs payslips;
    private final PayrollResidencyJobs residency;
    private final PayrollJobSupport tenants;
    private final JsonMapper json;
    private final EntitlementCheck entitlement;

    PayrollPeriodicJobs(PayJobStore store, PayslipJobs payslips, PayrollResidencyJobs residency,
            PayrollJobSupport tenants, JsonMapper json, EntitlementCheck entitlement) {
        this.entitlement = entitlement;
        this.store = store;
        this.payslips = payslips;
        this.residency = residency;
        this.tenants = tenants;
        this.json = json;
    }

    // ------------------------------------------------------------------------------------------ PAYSLIP_PUBLISH

    /** The hourly publication of every tenant. */
    public void publishPayslipsAllTenants(Instant now) {
        tenants.forEach("pay-payslip-job", tenant -> {
            if (!entitlement.isEnabled(MODULE, null)) {
                log.debug("Payslip publication of tenant {} skipped: payroll is not entitled", tenant);
                return;
            }
            JobRun r = publishPayslips(now);
            if (r.id() != null) {
                log.info("Payslip publication of tenant {} at {}: {} ({})", tenant, now, r.outcome(), r.step());
            }
        });
    }

    /** One tenant (the current {@code TenantContext}). */
    public JobRun publishPayslips(Instant now) {
        Instant started = Instant.now();
        LocalDate runOn = LocalDate.ofInstant(now, VN);
        Step step;
        try {
            PayslipJobs.Summary s = payslips.publishDue(now);
            if (s.issuedRuns() == 0 && s.published() == 0 && s.failures() == 0) {
                return new JobRun(null, PAYSLIP_PUBLISH, runOn, "OK", 0, null);
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("at", s.at().toString());
            item.put("issuedRuns", s.issuedRuns());
            item.put("published", s.published());
            item.put("needsPrint", s.needsPrint());
            item.put("failures", s.failures());
            List<Map<String, Object>> incidents = s.failures() == 0 ? List.of()
                    : List.of(Map.of("code", "PAYSLIP_NOT_DELIVERED", "count", s.failures()));
            step = new Step(PAYSLIP_PUBLISH, s.published(), incidents, List.of(item), List.of());
        } catch (RuntimeException e) {
            log.warn("Payslip publication failed: {}", e.toString());
            step = failed(PAYSLIP_PUBLISH, e);
        }
        return store(PAYSLIP_PUBLISH, runOn, step, started);
    }

    // ------------------------------------------------------------------------------------------ RESIDENCY_CHECK

    /** The monthly residency check of every tenant, as of the last day of the month before {@code today}. */
    public void residencyCheckAllTenants(LocalDate today) {
        LocalDate asOf = asOf(today);
        tenants.forEach("pay-residency-job", tenant -> {
            if (!entitlement.isEnabled(MODULE, null)) {
                log.info("Residency check of tenant {} skipped: payroll is not entitled", tenant);
                return;
            }
            JobRun r = residencyCheck(today, asOf);
            log.info("Residency check of tenant {} as of {}: {} ({} flagged)", tenant, asOf, r.outcome(),
                    r.incidentCount());
        });
    }

    /** The as-of date of a monthly run on {@code today}: the last day of the previous month. */
    public static LocalDate asOf(LocalDate today) {
        return today.withDayOfMonth(1).minusDays(1);
    }

    /** One tenant (the current {@code TenantContext}). */
    public JobRun residencyCheck(LocalDate today, LocalDate asOf) {
        Instant started = Instant.now();
        Step step;
        try {
            PayrollResidencyJobs.Summary s = residency.runMonthly(asOf);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("asOf", s.asOf().toString());
            item.put("taxYear", s.asOf().getYear());
            item.put("legalEntities", s.legalEntities());
            item.put("checked", s.checked());
            item.put("flagged", s.flagged());
            List<Map<String, Object>> incidents = s.flagged() == 0 ? List.of()
                    : List.of(Map.of("code", "RESIDENCY_MISMATCH", "count", s.flagged()));
            List<String> failures = s.failedLegalEntities().stream()
                    .map(le -> "legal entity " + le + ": residency check failed").toList();
            step = new Step(RESIDENCY_CHECK, s.checked(), incidents, List.of(item), failures);
        } catch (RuntimeException e) {
            log.warn("Residency check failed: {}", e.toString());
            step = failed(RESIDENCY_CHECK, e);
        }
        return store(RESIDENCY_CHECK, today, step, started);
    }

    // ------------------------------------------------------------------------------------------ helpers

    private JobRun store(String job, LocalDate runOn, Step step, Instant started) {
        int incidents = step.incidents().stream()
                .mapToInt(i -> i.get("count") instanceof Integer n ? n : 1).sum();
        String outcome = !step.failures().isEmpty() ? "FAILED" : incidents > 0 ? "INCIDENTS" : "OK";
        UUID id = store.insertReport(job, runOn, "SCHEDULED", outcome, incidents,
                json.writeValueAsString(List.of(step)), started, null);
        return new JobRun(id, job, runOn, outcome, incidents, step);
    }

    private static Step failed(String name, RuntimeException e) {
        return new Step(name, 0, List.of(), List.of(), List.of(e.getClass().getSimpleName() + ": " + e.getMessage()));
    }
}
