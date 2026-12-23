package vn.yourhrm.people.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.people.api.AssignmentJobs;
import vn.yourhrm.people.api.ContractJobs;
import vn.yourhrm.people.api.EmploymentJobs;
import vn.yourhrm.people.api.ExpenseJobs;
import vn.yourhrm.people.api.LifecycleJobs;
import vn.yourhrm.people.api.PersonJobs;
import vn.yourhrm.people.api.ProfileDocumentJobs;
import vn.yourhrm.people.api.ReportJobs;
import vn.yourhrm.people.api.SeparationJobs;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.tenancy.TenantStates;

/**
 * People's daily run for every tenant (AC audit 2026-12-10): the streams' daily jobs existed but nothing in production
 * called them, so future-dated changes, hire activations, terminations, contract expiry and every People alert never
 * happened outside the tests. Each tenant runs in its own {@link TenantContext} (RLS confines it), each step on its
 * own, so a failing step or tenant never stops the others. Every step is idempotent per tenant and day.
 *
 * <p>Order matters: activations first (a hire dated today is ACTIVE before its assignment events), then due
 * assignment and salary changes, contracts (expiry, suspensions), separations (LWD + 1 → TERMINATED), then the
 * document and report alerts.
 */
@Service
public class PeopleDailyJob {

    private static final String ACTOR = "hr-daily-job";
    private static final Logger log = LoggerFactory.getLogger(PeopleDailyJob.class);

    /** One step's outcome in one tenant: its summary, or the error that stopped it. */
    public record Step(String name, Object result, String error) {
        public boolean failed() {
            return error != null;
        }
    }

    private final HrDb db;
    private final TransactionTemplate tx;
    private final EmploymentJobs employments;
    private final AssignmentJobs assignments;
    private final ContractJobs contracts;
    private final SeparationJobs separations;
    private final PersonJobs persons;
    private final ReportJobs reports;
    private final ObjectProvider<TenantStates> tenantStates;
    private final ObjectProvider<ProfileDocumentJobs> profileDocuments; // Dev2 ppl-p2
    private final ObjectProvider<LifecycleJobs> lifecycle; // Dev3 ppl-p2
    private final ExpenseJobs cashAdvances; // Dev4 ppl-p2

    PeopleDailyJob(HrDb db, @Qualifier(HrDb.TX) PlatformTransactionManager hrTm, EmploymentJobs employments,
            AssignmentJobs assignments, ContractJobs contracts, SeparationJobs separations, PersonJobs persons,
            ReportJobs reports, ObjectProvider<TenantStates> tenantStates,
            ObjectProvider<ProfileDocumentJobs> profileDocuments, ObjectProvider<LifecycleJobs> lifecycle,
            ExpenseJobs cashAdvances) {
        this.cashAdvances = cashAdvances;
        this.db = db;
        this.tx = new TransactionTemplate(hrTm);
        this.tx.setReadOnly(true);
        this.employments = employments;
        this.assignments = assignments;
        this.contracts = contracts;
        this.separations = separations;
        this.persons = persons;
        this.reports = reports;
        this.tenantStates = tenantStates;
        this.profileDocuments = profileDocuments;
        this.lifecycle = lifecycle;
    }

    /** The daily run of every tenant whose jobs may run. */
    public void runAllTenants(LocalDate today) {
        for (UUID tenant : runnableTenants()) {
            try {
                List<Step> steps = TenantContext.callWith(new TenantContext(tenant, null, ACTOR, null, null),
                        () -> runDaily(today));
                if (steps.stream().anyMatch(Step::failed)) {
                    log.warn("People daily job of tenant {} on {} had failures: {}", tenant, today,
                            steps.stream().filter(Step::failed).toList());
                } else {
                    log.info("People daily job of tenant {} on {}: {}", tenant, today, steps);
                }
            } catch (Exception e) {
                log.error("People daily job of tenant {} failed: {}", tenant, e.toString());
            }
        }
    }

    /** The daily run of the current tenant (bound {@link TenantContext}). */
    public List<Step> runDaily(LocalDate today) {
        List<Step> steps = new ArrayList<>();
        steps.add(step("employments", () -> employments.runDaily(today)));
        steps.add(step("assignments", () -> assignments.publishDueChanges(today)));
        steps.add(step("contracts", () -> contracts.runDaily(today)));
        steps.add(step("separations", () -> separations.runDaily(today)));
        steps.add(step("identityDocuments", () -> persons.identityDocumentExpiryAlerts(today)));
        steps.add(step("workPermits", () -> persons.workPermitExpiryAlerts(today)));
        steps.add(step("statutoryReports", () -> reports.runDaily(today)));
        // Dev2 ppl-p2: certificates, e-signature refresh, document retention and retention purge
        profileDocuments.ifAvailable(j -> steps.add(step("profileDocuments", () -> j.runDaily(today))));
        // Dev3 ppl-p2: checklist / post-separation reminders, pre-hire expiry, suspensions, discipline expungement
        LifecycleJobs lifecycleJobs = lifecycle.getIfAvailable();
        if (lifecycleJobs != null) {
            steps.add(step("lifecycle", () -> lifecycleJobs.runDaily(today)));
        }
        // Dev4 ppl-p2 (BR-PPL-151): overdue cash advances with consent go to payroll
        steps.add(step("cashAdvances", () -> cashAdvances.requestOverdueDeductionsDue(today)));
        return steps;
    }

    private static Step step(String name, Supplier<?> work) {
        try {
            return new Step(name, work.get(), null);
        } catch (RuntimeException e) {
            log.error("People daily step {} failed: {}", name, e.toString());
            return new Step(name, null, e.toString());
        }
    }

    /** Tenants with People data; a SUSPENDED or TERMINATING tenant's scheduled work waits (ADR-0011 §6). */
    public List<UUID> runnableTenants() {
        List<UUID> all;
        try {
            all = PlatformContext.call("hr-job-tenants", () -> tx.execute(s -> db.jdbc()
                    .sql("select * from hr.job_tenants()").query(UUID.class).list()));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        TenantStates states = tenantStates.getIfAvailable();
        if (states == null) {
            return all;
        }
        return all.stream().filter(t -> {
            boolean run = states.of(t).mayRunJobs();
            if (!run) {
                log.info("Tenant {} is suspended: its People jobs are paused", t);
            }
            return run;
        }).toList();
    }
}
