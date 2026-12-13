package vn.yourhrm.payroll.internal.application.jobs;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.jobs.PayJobStore;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.tenancy.TenantStates;

/**
 * The tenant iteration shared by the scheduled payroll jobs (nightly, payslip publication, residency check) until the
 * SaaS job scheduler exists: the tenants with payroll data ({@code pay.job_tenants()}) whose jobs may run, each one
 * inside its own {@link TenantContext} (no user: RLS confines the work to the tenant). A failing tenant is logged and
 * never stops the others.
 */
@Component
class PayrollJobSupport {

    private static final Logger log = LoggerFactory.getLogger(PayrollJobSupport.class);

    private final PayJobStore store;
    private final ObjectProvider<TenantStates> tenantStates;

    PayrollJobSupport(PayJobStore store, ObjectProvider<TenantStates> tenantStates) {
        this.store = store;
        this.tenantStates = tenantStates;
    }

    /** Runs {@code work} for every runnable tenant, as {@code actor}. */
    void forEach(String actor, Consumer<UUID> work) {
        for (UUID tenant : runnable(store.tenants())) {
            try {
                TenantContext.runWith(new TenantContext(tenant, null, actor, null, null), () -> work.accept(tenant));
            } catch (RuntimeException e) {
                log.error("Payroll job {} of tenant {} failed: {}", actor, tenant, e.toString());
            }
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
