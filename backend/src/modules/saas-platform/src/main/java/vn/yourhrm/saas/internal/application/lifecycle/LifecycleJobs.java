package vn.yourhrm.saas.internal.application.lifecycle;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * One pass of the data-lifecycle background work (scheduled by {@link LifecycleScheduling}, or
 * {@code POST /api/v1/platform/ops/lifecycle/run}): tenant exports, export expiry, end of retention windows, purges,
 * and the other {@link LifecycleTask}s (retention job, asynchronous and scheduled report exports). Each step is
 * isolated: a failure is logged and the next step runs.
 */
@Service
public class LifecycleJobs {

    private static final Logger log = LoggerFactory.getLogger(LifecycleJobs.class);

    /** Another piece of background lifecycle work, run on every pass. */
    public interface LifecycleTask {

        String name();

        /** Does the due work; returns how many items were handled. */
        int run();
    }

    private final TenantExportService exports;
    private final OffboardingLifecycle offboarding;
    private final TenantPurgeService purge;
    private final List<LifecycleTask> tasks;

    public LifecycleJobs(TenantExportService exports, OffboardingLifecycle offboarding, TenantPurgeService purge,
            List<LifecycleTask> tasks) {
        this.exports = exports;
        this.offboarding = offboarding;
        this.purge = purge;
        this.tasks = tasks;
    }

    /** Runs every step once; returns the count per step (-1 = failed). */
    public Map<String, Integer> runAll() {
        Map<String, Integer> out = new LinkedHashMap<>();
        step(out, "tenantExports", exports::drain);
        step(out, "tenantExportExpiry", exports::expire);
        step(out, "retentionWindows", offboarding::advanceRetentionEnded);
        step(out, "tenantPurges", purge::drain);
        for (LifecycleTask t : tasks) {
            step(out, t.name(), t::run);
        }
        return out;
    }

    private static void step(Map<String, Integer> out, String name, java.util.function.IntSupplier op) {
        try {
            out.put(name, op.getAsInt());
        } catch (RuntimeException e) {
            log.error("Lifecycle step {} failed", name, e);
            out.put(name, -1);
        }
    }
}
