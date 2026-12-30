package vn.yourhrm.saas.internal.application.billing;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.api.TrialSampleData;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.billing.TrialStore;
import vn.yourhrm.saas.internal.infra.billing.TrialStore.TrialTenant;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Sample data of a self-service trial (PM D-dev1-16): loaded in the background by every module's
 * {@link TrialSampleData} once the tenant is ready (a failure leaves the trial as it is), removed on the Tenant
 * Owner's request. No module implements the SPI yet (separate stories), so the status is UNAVAILABLE until then.
 */
@Service
public class TrialSampleDataService {

    private static final Logger log = LoggerFactory.getLogger(TrialSampleDataService.class);

    private final ObjectProvider<TrialSampleData> providers;
    private final TrialStore store;
    private final PlatformAudit audit;
    private final TransactionTemplate tx;

    public TrialSampleDataService(ObjectProvider<TrialSampleData> providers, TrialStore store, PlatformAudit audit,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager tm) {
        this.providers = providers;
        this.store = store;
        this.audit = audit;
        this.tx = new TransactionTemplate(tm);
    }

    /** Starts loading on a virtual thread (after the provisioning transaction committed). */
    public void loadInBackground(UUID tenantId) {
        Thread.ofVirtual().name("trial-sample-" + tenantId).start(() -> {
            try {
                PlatformContext.call("trial-sample-data", () -> {
                    load(tenantId);
                    return null;
                });
            } catch (Exception e) {
                log.warn("Sample data of trial tenant {} failed", tenantId, e);
            }
        });
    }

    String load(UUID tenantId) {
        UUID batch = Ids.newId();
        List<TrialSampleData> all = providers.orderedStream().toList();
        if (all.isEmpty()) {
            tx.executeWithoutResult(s -> store.setSample(tenantId, null, "UNAVAILABLE"));
            return "UNAVAILABLE";
        }
        tx.executeWithoutResult(s -> store.setSample(tenantId, batch, "LOADING"));
        int ok = 0;
        for (TrialSampleData p : all) {
            try {
                inTenant(tenantId, () -> p.load(tenantId, batch));
                ok++;
            } catch (Exception e) {
                log.warn("Sample data of module {} for trial tenant {} failed", p.module(), tenantId, e);
            }
        }
        String status = ok == all.size() ? "LOADED" : ok == 0 ? "FAILED" : "PARTIAL";
        int loaded = ok;
        tx.executeWithoutResult(s -> {
            store.setSample(tenantId, batch, status);
            audit.record("TRIAL_SAMPLE_DATA_LOADED", tenantId, Map.of("status", status, "modules", loaded));
        });
        return status;
    }

    /** The Tenant Owner removes the sample data (runs under self-service, platform context bound). */
    public TrialTenant remove(UUID tenantId) {
        TrialTenant t = tx.execute(s -> store.trial(tenantId))
                .orElseThrow(() -> ApiException.notFound("trial", tenantId));
        if (t.sampleBatchId() == null || !List.of("LOADED", "PARTIAL", "FAILED").contains(t.sampleStatus())) {
            throw new ApiException(HttpStatus.CONFLICT, "no-sample-data", "There is no sample data to remove",
                    Map.of());
        }
        for (TrialSampleData p : providers.orderedStream().toList()) {
            try {
                inTenant(tenantId, () -> p.remove(tenantId, t.sampleBatchId()));
            } catch (Exception e) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, "sample-data-removal-failed",
                        "Module " + p.module() + " could not remove its sample data; try again", Map.of());
            }
        }
        return tx.execute(s -> {
            store.setSample(tenantId, null, "REMOVED");
            audit.record("TRIAL_SAMPLE_DATA_REMOVED", tenantId, Map.of("batchId", t.sampleBatchId().toString()));
            return store.trial(tenantId).orElseThrow();
        });
    }

    private static void inTenant(UUID tenantId, Runnable op) throws Exception {
        TenantContext ctx = new TenantContext(tenantId, null, null, "trial-sample-" + Ids.newId(), "vi-VN");
        TenantContext.callWith(ctx, () -> {
            op.run();
            return null;
        });
    }
}
