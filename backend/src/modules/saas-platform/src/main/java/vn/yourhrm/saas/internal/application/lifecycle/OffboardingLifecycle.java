package vn.yourhrm.saas.internal.application.lifecycle;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.tenant.TenantLifecycleService;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle.Status;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.TenantDates;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * The offboarding timeline (P8, BR-SAAS-018/019). Entering TERMINATING ("Terminated – retention") starts the
 * retention window: {@code purge_due_at = now + retention_days} (contract value, else
 * {@code yhrm.saas.lifecycle.retention-days}, default 90) and the full export is requested automatically (trigger
 * CONTRACT_END) unless one is open. Going back to ACTIVE clears the date. When the window is over the tenant moves to
 * TERMINATED (SYSTEM transition, nightly), which is when the purge may run.
 */
@Service
public class OffboardingLifecycle {

    private static final Logger log = LoggerFactory.getLogger(OffboardingLifecycle.class);

    private final LifecycleStore store;
    private final TenantExportService exports;
    private final ObjectProvider<TenantLifecycleService> lifecycle;
    private final PlatformAudit audit;
    private final TransactionTemplate tx;
    private final int defaultRetentionDays;
    private final boolean autoExport;

    public OffboardingLifecycle(LifecycleStore store, TenantExportService exports,
            ObjectProvider<TenantLifecycleService> lifecycle, PlatformAudit audit,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager tm,
            @Value("${yhrm.saas.lifecycle.retention-days:90}") int defaultRetentionDays,
            @Value("${yhrm.saas.lifecycle.auto-export:true}") boolean autoExport) {
        this.store = store;
        this.exports = exports;
        this.lifecycle = lifecycle;
        this.audit = audit;
        this.tx = new TransactionTemplate(tm);
        this.defaultRetentionDays = defaultRetentionDays;
        this.autoExport = autoExport;
    }

    /** Called inside the transition's platform transaction, after the state was written. */
    public void onTransition(UUID tenantId, String from, String to) {
        if (TenantLifecycle.TERMINATING.equals(to) && !TenantLifecycle.TERMINATING.equals(from)) {
            TenantDates t = store.tenantDates(tenantId).orElseThrow();
            int days = t.retentionDays() == null ? defaultRetentionDays : t.retentionDays();
            store.setRetention(tenantId, t.retentionDays(), Instant.now().plus(Duration.ofDays(days)));
            if (autoExport && !t.sandbox() && !TenantLifecycle.PROVISIONING.equals(from)) {   // BR-SAAS-031: no hand-over
                exports.request(tenantId, "CONTRACT_END", null, PlatformContext.operatorId(),
                        "Automatic export at termination");
            }
        } else if (TenantLifecycle.ACTIVE.equals(to) || TenantLifecycle.TRIAL.equals(to)) {
            TenantDates t = store.tenantDates(tenantId).orElseThrow();
            if (t.purgeDueAt() != null) {
                store.setRetention(tenantId, t.retentionDays(), null);
            }
        }
    }

    /** The contract's retention days after termination (operator); recomputes the purge date of a terminating tenant. */
    public TenantDates setRetentionDays(UUID tenantId, Integer days) {
        if (days != null && (days < 0 || days > 3650)) {
            throw ApiException.unprocessable("invalid-retention", "retention days are 0..3650");
        }
        return tx.execute(st -> {
            TenantDates t = store.tenantDates(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
            Instant due = t.purgeDueAt();
            if (TenantLifecycle.TERMINATING.equals(t.state()) || TenantLifecycle.TERMINATED.equals(t.state())) {
                Instant start = t.stateChangedAt() == null ? Instant.now() : t.stateChangedAt();
                if (TenantLifecycle.TERMINATED.equals(t.state()) && t.purgeDueAt() != null) {
                    start = t.purgeDueAt().minus(Duration.ofDays(t.retentionDays() == null ? defaultRetentionDays
                            : t.retentionDays()));
                }
                due = start.plus(Duration.ofDays(days == null ? defaultRetentionDays : days));
            }
            store.setRetention(tenantId, days, due);
            audit.record("TENANT_RETENTION_SET", tenantId, Map.of("retentionDays", String.valueOf(days),
                    "purgeDueAt", String.valueOf(due)));
            return store.tenantDates(tenantId).orElseThrow();
        });
    }

    /** TERMINATING tenants whose window is over move to TERMINATED. Returns how many. */
    public int advanceRetentionEnded() {
        List<TenantDates> due = call(() -> tx.execute(st -> store.retentionEnded()));
        int n = 0;
        for (TenantDates t : due) {
            try {
                call(() -> tx.execute(st -> lifecycle.getObject().transition(t.id(),
                        new Status(TenantLifecycle.TERMINATED, null),
                        "Retention period ended (purge due " + t.purgeDueAt() + ")", true)));
                n++;
            } catch (RuntimeException e) {
                log.warn("Tenant {} could not move to TERMINATED: {}", t.slug(), e.getMessage());
            }
        }
        return n;
    }

    private static <T> T call(java.util.concurrent.Callable<T> op) {
        try {
            return PlatformContext.isBound() ? op.call() : PlatformContext.call("offboarding", op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
