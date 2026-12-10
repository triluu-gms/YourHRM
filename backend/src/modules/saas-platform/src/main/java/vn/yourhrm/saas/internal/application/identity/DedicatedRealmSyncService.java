package vn.yourhrm.saas.internal.application.identity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.identity.RealmTemplateSync.RealmState;
import vn.yourhrm.saas.internal.application.tenant.IdentityProvisioning;
import vn.yourhrm.saas.internal.application.tenant.TenantLifecycleService;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore;
import vn.yourhrm.saas.internal.infra.tenant.TenantStore.DedicatedRealm;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Brings the own identity realm of every DEDICATED tenant (SP-8 decision c) to the shared realm's configuration
 * ({@link RealmTemplateSync}): nightly ({@code DedicatedRealmSyncScheduling}) and on demand from the operator
 * back-office (role PLATFORM_OPS). Only realms whose recorded fingerprint differs from the template's are synced,
 * unless forced. One realm at a time, each under a transaction-scoped advisory lock (two instances never sync the
 * same realm together), each sync or failure written to the platform audit ({@code IDENTITY_REALM_SYNCED} /
 * {@code IDENTITY_REALM_SYNC_FAILED}). A realm that fails does not stop the others.
 *
 * <p>The sync also puts the realm's sign-in back in line with the tenant's state (closed while TERMINATING, open
 * otherwise; see {@code TenantLifecycleService}), should a transition's commit have failed after the identity provider
 * call: {@code IDENTITY_REALM_DISABLED} / {@code IDENTITY_REALM_ENABLED} with {@code reconciled = true}.
 */
@Service
public class DedicatedRealmSyncService {

    private static final Logger log = LoggerFactory.getLogger(DedicatedRealmSyncService.class);

    /**
     * One realm. {@code status}: UP_TO_DATE, OUTDATED (status only), MISSING (the realm is not in Keycloak), SYNCED,
     * FAILED, BUSY (another instance holds it), UNREADABLE (its state could not be read).
     */
    public record RealmStatus(UUID tenantId, String slug, String tenantState, String realm, String status,
            String appliedFingerprint, String error, Boolean enabled) {
    }

    /** The template's fingerprint and every dedicated realm. */
    public record Report(String templateFingerprint, List<RealmStatus> realms) {

        public long count(String status) {
            return realms.stream().filter(r -> r.status().equals(status)).count();
        }
    }

    private final TenantStore store;
    private final RealmTemplateSync sync;
    private final IdentityProvisioning identity;
    private final PlatformAudit audit;
    private final TransactionTemplate tx;

    public DedicatedRealmSyncService(TenantStore store, RealmTemplateSync sync, IdentityProvisioning identity,
            PlatformAudit audit, @Qualifier(PlatformDb.TX) PlatformTransactionManager tm) {
        this.store = store;
        this.identity = identity;
        this.sync = sync;
        this.audit = audit;
        this.tx = new TransactionTemplate(tm);
    }

    /** Where every dedicated realm stands against the template; changes nothing. */
    public Report status() {
        String template = sync.templateFingerprint();
        List<RealmStatus> out = new ArrayList<>();
        for (DedicatedRealm r : realms(null)) {
            try {
                RealmState s = sync.state(r.realm());
                String status = !s.exists() ? "MISSING" : template.equals(s.appliedFingerprint()) ? "UP_TO_DATE"
                        : "OUTDATED";
                Boolean enabled = s.exists() ? identity.realmEnabled(r.realm()).orElse(null) : null;
                out.add(view(r, status, s.appliedFingerprint(), null, enabled));
            } catch (RuntimeException e) {
                out.add(view(r, "UNREADABLE", null, e.getMessage(), null));
            }
        }
        return new Report(template, out);
    }

    /**
     * Syncs the realms that differ from the template ({@code force}: every realm), all of them or only
     * {@code tenantId}'s.
     */
    public Report sync(UUID tenantId, boolean force) {
        String template = sync.templateFingerprint();
        List<RealmStatus> out = new ArrayList<>();
        for (DedicatedRealm r : realms(tenantId)) {
            out.add(syncOne(r, template, force));
        }
        Report report = new Report(template, out);
        if (!out.isEmpty()) {
            log.info("Dedicated identity realms: {} synced, {} up to date, {} failed, {} missing, {} busy",
                    report.count("SYNCED"), report.count("UP_TO_DATE"), report.count("FAILED"),
                    report.count("MISSING"), report.count("BUSY"));
        }
        return report;
    }

    private RealmStatus syncOne(DedicatedRealm r, String template, boolean force) {
        return tx.execute(st -> {
            if (!store.tryLock(TenantLifecycleService.realmLock(r.realm()))) {
                return view(r, "BUSY", null, null, null);
            }
            String before = null;
            Boolean enabled = null;
            try {
                RealmState s = sync.state(r.realm());
                before = s.appliedFingerprint();
                if (!s.exists()) {
                    log.warn("Dedicated realm {} of tenant {} is missing in the identity provider", r.realm(), r.slug());
                    return view(r, "MISSING", null, null, null);
                }
                enabled = followState(r);
                if (!force && template.equals(before)) {
                    return view(r, "UP_TO_DATE", before, null, enabled);
                }
                String applied = sync.apply(r.realm());
                audit.record("IDENTITY_REALM_SYNCED", r.tenantId(), detail(r, before, applied, null));
                return view(r, "SYNCED", applied, null, enabled);
            } catch (RuntimeException e) {
                log.error("Sync of the dedicated realm {} of tenant {} failed", r.realm(), r.slug(), e);
                String error = e.getClass().getSimpleName() + ": " + e.getMessage();
                audit.record("IDENTITY_REALM_SYNC_FAILED", r.tenantId(), detail(r, before, null, error));
                return view(r, "FAILED", before, error, enabled);
            }
        });
    }

    /** Opens / closes the realm when its sign-in does not match the tenant's state; returns whether it is open. */
    private Boolean followState(DedicatedRealm r) {
        Boolean enabled = identity.realmEnabled(r.realm()).orElse(null);
        boolean wanted = TenantLifecycleService.signInOpen(r.state());
        if (enabled == null || enabled == wanted) {
            return enabled;
        }
        identity.setRealmEnabled(r.realm(), wanted);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("realm", r.realm());
        d.put("tenantState", r.state());
        d.put("reconciled", true);
        audit.record(wanted ? "IDENTITY_REALM_ENABLED" : "IDENTITY_REALM_DISABLED", r.tenantId(), d);
        log.warn("The identity realm {} of tenant {} ({}) was {}: {} it", r.realm(), r.slug(), r.state(),
                enabled ? "open" : "closed", wanted ? "opened" : "closed");
        return wanted;
    }

    private List<DedicatedRealm> realms(UUID tenantId) {
        List<DedicatedRealm> all = tx.execute(st -> store.dedicatedRealms());
        if (tenantId == null) {
            return all;
        }
        List<DedicatedRealm> one = all.stream().filter(r -> r.tenantId().equals(tenantId)).toList();
        if (one.isEmpty()) {
            throw ApiException.notFound("dedicated-realm", tenantId);
        }
        return one;
    }

    private static Map<String, Object> detail(DedicatedRealm r, String from, String to, String error) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("realm", r.realm());
        d.put("fromFingerprint", from);
        d.put("toFingerprint", to);
        if (error != null) {
            d.put("error", error.length() > 500 ? error.substring(0, 500) : error);
        }
        return d;
    }

    private static RealmStatus view(DedicatedRealm r, String status, String applied, String error, Boolean enabled) {
        return new RealmStatus(r.tenantId(), r.slug(), r.state(), r.realm(), status, applied, error, enabled);
    }
}
