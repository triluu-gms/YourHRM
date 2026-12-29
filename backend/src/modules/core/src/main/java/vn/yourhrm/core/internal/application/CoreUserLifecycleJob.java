package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.UserLifecycle;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.tenancy.TenantStates;

/**
 * Core's scheduled effective-date work per tenant (NFR-CORE-015: 00:00 Asia/Ho_Chi_Minh, idempotent, re-runnable),
 * run by the {@code core.DailyLifecycle} task ({@code CoreJobTasks}). Each step is isolated, so one failure never
 * stops the others or another tenant:
 * <ol>
 *   <li>{@code EXPIRED_USERS}: {@link UserLifecycle#deactivateExpiredUsers} (non-employee users past
 *       {@code expires_at}, BR-CORE-030);</li>
 *   <li>{@code ACCESS_REVOCATIONS}: employments whose access plan is due end, the user's tasks are handed over and the
 *       user becomes FORMER_EMPLOYEE (P-04 step 5, US-CORE-032) — also run every 15 minutes, because the default
 *       revocation time is 23:59;</li>
 *   <li>{@code FORMER_EMPLOYEES}: former employees past {@code core.former_employee_access_days} are deactivated;</li>
 *   <li>{@code REORG_ACTIVATION}: approved reorg packages due today are activated (P-02 step 5, Dev1 core-p2);</li>
 *   <li>{@code ORG_UNITS_EFFECTIVE}: {@code core.OrgUnitChanged} for org-unit changes taking effect today.</li>
 *   <li>{@code SYSTEM_ROLES}: system roles built by an older template version are re-synced
 *       ({@link SystemRoleService#syncIfTemplateOutdated}, Dev4 ta-p2-r4).</li>
 * </ol>
 * A suspended or terminating tenant is skipped (ADR-0011 §6).
 */
@Service
public class CoreUserLifecycleJob {

    private static final Logger log = LoggerFactory.getLogger(CoreUserLifecycleJob.class);
    private static final String ACTOR = "core-user-lifecycle-job";

    private final UserLifecycle lifecycle;
    private final UserProvisioningService provisioning;
    private final OrgUnitService orgUnits;
    private final ObjectProvider<ReorgService> reorgs;
    private final ObjectProvider<TenantStates> tenantStates;
    private final JdbcClient jdbc;
    private final TransactionTemplate readTx;

    public CoreUserLifecycleJob(UserLifecycle lifecycle, UserProvisioningService provisioning, OrgUnitService orgUnits,
            ObjectProvider<TenantStates> tenantStates, JdbcClient jdbc, PlatformTransactionManager transactionManager,
            ObjectProvider<ReorgService> reorgs) {
        this.lifecycle = lifecycle;
        this.reorgs = reorgs;
        this.provisioning = provisioning;
        this.orgUnits = orgUnits;
        this.tenantStates = tenantStates;
        this.jdbc = jdbc;
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    // Dev4 ta-p2-r4 (D-ta-r3-dev4-03): field-injected so the constructor stays unchanged
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private SystemRoleService systemRoles;
    // end Dev4 ta-p2-r4

    /** The daily run of one tenant (in its bound context); step name → count, or the error of a failed step. */
    public Map<String, Object> runDaily(LocalDate today) {
        Map<String, Object> steps = new LinkedHashMap<>();
        step(steps, "EXPIRED_USERS", lifecycle::deactivateExpiredUsers);
        step(steps, "ACCESS_REVOCATIONS", provisioning::applyDueRevocations);
        step(steps, "FORMER_EMPLOYEES", provisioning::retireFormerEmployees);
        step(steps, "REORG_ACTIVATION", () -> reorgs.getObject().activateDue(today));
        step(steps, "ORG_UNITS_EFFECTIVE", () -> orgUnits.publishTakingEffect(today));
        // Dev4 ta-p2-r4 (D-ta-r3-dev4-03): system roles of a tenant provisioned on an older template version
        if (systemRoles != null) {
            step(steps, "SYSTEM_ROLES", systemRoles::syncIfTemplateOutdated);
        }
        // end Dev4 ta-p2-r4
        return steps;
    }

    /** The daily run of every tenant with Core data. */
    public void runAllTenants(LocalDate today) {
        for (UUID tenant : runnableTenants()) {
            inTenant(tenant, () -> log.info("Core daily job of tenant {} on {}: {}", tenant, today, runDaily(today)));
        }
    }

    /** Due access revocations of every tenant (between the daily runs). */
    public void revocationsAllTenants() {
        for (UUID tenant : runnableTenants()) {
            inTenant(tenant, () -> {
                int n = provisioning.applyDueRevocations();
                if (n > 0) {
                    log.info("Core access revocations of tenant {}: {}", tenant, n);
                }
            });
        }
    }

    List<UUID> runnableTenants() {
        List<UUID> all;
        try {
            all = PlatformContext.call("core-job-tenants", () -> readTx.execute(s -> jdbc
                    .sql("select * from core.job_tenants()").query(UUID.class).list()));
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        TenantStates states = tenantStates.getIfAvailable();
        if (states == null) {
            return all;
        }
        return all.stream().filter(t -> states.of(t).mayRunJobs()).toList();
    }

    private static void step(Map<String, Object> steps, String name, Supplier<Integer> work) {
        try {
            steps.put(name, work.get());
        } catch (RuntimeException e) {
            log.error("Core daily job step {} failed: {}", name, e.toString());
            steps.put(name, "FAILED: " + e.getClass().getSimpleName());
        }
    }

    private static void inTenant(UUID tenantId, Runnable r) {
        try {
            TenantContext.runWith(new TenantContext(tenantId, null, ACTOR, null, null), r);
        } catch (RuntimeException e) {
            log.error("Core job of tenant {} failed: {}", tenantId, e.toString());
        }
    }
}
