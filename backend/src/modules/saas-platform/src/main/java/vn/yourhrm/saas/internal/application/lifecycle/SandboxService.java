package vn.yourhrm.saas.internal.application.lifecycle;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.ExportAuditTrail;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.lifecycle.LifecycleJobs.LifecycleTask;
import vn.yourhrm.saas.internal.application.tenant.TenantLifecycleService;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle.Status;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore;
import vn.yourhrm.saas.internal.infra.lifecycle.SandboxStore;
import vn.yourhrm.saas.internal.infra.lifecycle.SandboxStore.PlanRow;
import vn.yourhrm.saas.internal.infra.lifecycle.SandboxStore.SandboxRow;
import vn.yourhrm.saas.internal.infra.lifecycle.SandboxStore.Source;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.delivery.TenantNotices;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Tenant sandboxes (BR-SAAS-031). A Tenant Admin requests one (one open per tenant); the lifecycle worker creates a
 * separate tenant ({@code is_sandbox}, {@code source_tenant_id}, ACTIVE but never activated, no subscription so never
 * billed) and copies the module data in one platform transaction through {@code saas.copy_tenant_rows} (no
 * ciphertext, personal data masked unless the requester opted out). After {@code yhrm.saas.sandbox.days} the sandbox
 * expires: it is moved to TERMINATING with no retention, then TERMINATED and purged like any tenant (the purge is not
 * blocked for a sandbox, D-dev2-08).
 */
@Service
public class SandboxService implements LifecycleTask {

    private static final Logger log = LoggerFactory.getLogger(SandboxService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    public record SandboxRequest(Boolean maskPii, String reason) {
    }

    private final SandboxStore store;
    private final LifecycleStore lifecycleStore;
    private final ObjectProvider<TenantLifecycleService> lifecycle;
    private final ObjectProvider<TenantNotices> notices;
    private final ObjectProvider<AuthorizationService> authz;
    private final ObjectProvider<ExportAuditTrail> auditTrail;
    private final PlatformAudit audit;
    private final TransactionTemplate platformTx;
    private final TransactionTemplate saasTx;
    private final int days;
    private final int maxAttempts;
    private final String sharedCluster;

    public SandboxService(SandboxStore store, LifecycleStore lifecycleStore,
            ObjectProvider<TenantLifecycleService> lifecycle, ObjectProvider<TenantNotices> notices,
            ObjectProvider<AuthorizationService> authz, ObjectProvider<ExportAuditTrail> auditTrail,
            PlatformAudit audit, @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm,
            @Qualifier(SaasDb.TX) PlatformTransactionManager saasTm,
            @Value("${yhrm.saas.sandbox.days:30}") int days,
            @Value("${yhrm.saas.sandbox.max-attempts:3}") int maxAttempts,
            @Value("${yhrm.saas.provisioning.cluster-id:pool-hcm-01}") String sharedCluster) {
        this.store = store;
        this.lifecycleStore = lifecycleStore;
        this.lifecycle = lifecycle;
        this.notices = notices;
        this.authz = authz;
        this.auditTrail = auditTrail;
        this.audit = audit;
        this.platformTx = new TransactionTemplate(platformTm);
        this.saasTx = new TransactionTemplate(saasTm);
        this.days = days;
        this.maxAttempts = maxAttempts;
        this.sharedCluster = sharedCluster;
    }

    // ------------------------------------------------------------------------------------------ tenant

    public List<SandboxRow> mine() {
        return saasTx.execute(st -> store.mine());
    }

    public SandboxRow request(SandboxRequest r) {
        if (r == null || r.reason() == null || r.reason().isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required");
        }
        boolean mask = r.maskPii() == null || r.maskPii();
        if (!mask) {
            requireOwnerOrAdmin();
        }
        UUID id = saasTx.execute(st -> {
            if (store.iAmSandbox()) {
                throw ApiException.conflict("sandbox-of-sandbox", "A sandbox cannot request a sandbox");
            }
            if (store.openOfMine().isPresent()) {
                throw ApiException.conflict("sandbox-open", "The tenant already has an open sandbox");
            }
            try {
                return store.request(mask, r.reason().strip(), TenantContext.current().userAccountId());
            } catch (DataIntegrityViolationException e) {
                throw ApiException.conflict("sandbox-open", "The tenant already has an open sandbox");
            }
        });
        if (!mask) {
            auditUnmasked(id, r.reason().strip());
        }
        return saasTx.execute(st -> store.mine().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow());
    }

    /**
     * D-dev2-18: an unmasked copy is requested only by the Tenant Owner (the tenant's owner identity) or a Tenant
     * Admin (tenant-wide {@code saas.tenant_settings.update}).
     */
    private void requireOwnerOrAdmin() {
        TenantContext ctx = TenantContext.current();
        boolean owner = ctx.identityId() != null && saasTx.execute(st -> store.ownerIdentity())
                .map(o -> o.toString().equalsIgnoreCase(ctx.identityId())).orElse(false);
        AuthorizationService a = authz.getIfAvailable();
        boolean admin = a != null && a.hasTenantWidePermission(SaasPermissions.TENANT_SETTINGS_UPDATE);
        if (!owner && !admin) {
            throw new ApiException(HttpStatus.FORBIDDEN, "unmask-owner-or-admin",
                    "Only the Tenant Owner or a Tenant Admin may request a sandbox without masking");
        }
    }

    /** The unmasked request in the tenant audit (as the requester): personal data copied in clear. */
    private void auditUnmasked(UUID id, String reason) {
        ExportAuditTrail trail = auditTrail.getIfAvailable();
        if (trail == null) {
            log.warn("No tenant audit trail: unmasked sandbox request {} not audited", id);
            return;
        }
        trail.record(new ExportAuditTrail.Entry("SANDBOX_UNMASKED_REQUESTED", "saas", "tenant_sandbox", id, null,
                false, Map.of("maskPii", "false", "reason", reason)));
    }

    // ------------------------------------------------------------------------------------------ operator

    public List<SandboxRow> all(UUID tenantId, Integer limit) {
        return platformTx.execute(st -> store.all(tenantId, limit));
    }

    /** Ends a READY sandbox now (operator, with a reason). */
    public SandboxRow expireNow(UUID tenantId, UUID id, String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required");
        }
        SandboxRow s = platformTx.execute(st -> store.one(tenantId, id)
                .orElseThrow(() -> ApiException.notFound("sandbox", id)));
        if (!"READY".equals(s.status())) {
            throw ApiException.conflict("sandbox-not-ready", "Only a READY sandbox can be ended");
        }
        end(s, reason.strip());
        return platformTx.execute(st -> store.one(tenantId, id).orElseThrow());
    }

    // ------------------------------------------------------------------------------------------ worker

    @Override
    public String name() {
        return "sandboxes";
    }

    @Override
    public int run() {
        int n = 0;
        for (int i = 0; i < 5; i++) {
            Optional<SandboxRow> next = call(() -> platformTx.execute(st ->
                    store.claim(Instant.now().minus(Duration.ofMinutes(30)), maxAttempts)));
            if (next.isEmpty()) {
                break;
            }
            provision(next.get());
            n++;
        }
        for (SandboxRow s : call(() -> platformTx.execute(st -> store.due()))) {
            try {
                end(s, "Sandbox period ended");
                n++;
            } catch (RuntimeException e) {
                log.warn("Sandbox {} of tenant {} could not be ended: {}", s.id(), s.tenantId(), e.getMessage());
            }
        }
        return n;
    }

    private void provision(SandboxRow r) {
        try {
            call(() -> platformTx.execute(st -> {
                Source src = store.source(r.tenantId()).orElseThrow(() -> new IllegalStateException("source gone"));
                if (!TenantLifecycle.ACTIVE.equals(lifecycleStore.tenantDates(r.tenantId()).orElseThrow().state())
                        && !"TRIAL".equals(lifecycleStore.tenantDates(r.tenantId()).orElseThrow().state())) {
                    throw new IllegalStateException("source tenant is not ACTIVE / TRIAL");
                }
                UUID sandbox = r.sandboxTenantId() != null ? r.sandboxTenantId() : Ids.newId();
                if (r.sandboxTenantId() == null) {
                    store.insertSandboxTenant(sandbox, slug(src.slug(), sandbox), src,
                            "SHARED".equals(src.tier()) && src.clusterId() != null ? src.clusterId() : sharedCluster);
                    store.attach(r.tenantId(), r.id(), sandbox);
                }
                Map<String, Long> copied = new LinkedHashMap<>();
                Map<String, String> skipped = new LinkedHashMap<>();
                for (PlanRow p : store.plan()) {
                    if (!p.copyable()) {
                        skipped.put(p.table(), p.skipReason());
                        continue;
                    }
                    long rows = store.copy(r.tenantId(), sandbox, p.table(), r.maskPii());
                    if (rows > 0) {
                        copied.put(p.table(), rows);
                    }
                }
                // D-dev2-18: the personal data the masked copy keeps as it is, for the DPO (copied tables only)
                Map<String, String> unmasked = new LinkedHashMap<>();
                if (r.maskPii()) {
                    for (String[] c : store.unmaskedColumns()) {
                        if (copied.containsKey(c[0])) {
                            unmasked.put(c[0] + "." + c[1], c[2]);
                        }
                    }
                }
                Instant expires = Instant.now().plus(Duration.ofDays(days));
                store.ready(r.tenantId(), r.id(), JSON.writeValueAsString(copied), JSON.writeValueAsString(skipped),
                        r.maskPii() ? JSON.writeValueAsString(unmasked) : null, expires);
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("sandboxId", r.id().toString());
                detail.put("sandboxTenantId", sandbox.toString());
                detail.put("maskPii", r.maskPii());
                detail.put("tables", copied.size());
                detail.put("rows", copied.values().stream().mapToLong(Long::longValue).sum());
                detail.put("skipped", skipped.keySet());
                detail.put("unmaskedColumns", unmasked.size());
                detail.put("expiresAt", expires.toString());
                audit.record("TENANT_SANDBOX_CREATED", r.tenantId(), detail);
                return sandbox;
            }));
            notifyReady(r.tenantId(), r.id());
        } catch (RuntimeException e) {
            boolean last = r.attempts() >= maxAttempts;
            log.warn("Sandbox {} of tenant {} failed (attempt {}): {}", r.id(), r.tenantId(), r.attempts(),
                    e.getMessage());
            String msg = e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
            call(() -> {
                platformTx.executeWithoutResult(st -> store.failed(r.tenantId(), r.id(),
                        msg.length() > 500 ? msg.substring(0, 500) : msg, last));
                return null;
            });
        }
    }

    /** EXPIRED; the sandbox tenant goes to TERMINATING with no retention, so it is TERMINATED and purged next. */
    private void end(SandboxRow s, String reason) {
        call(() -> platformTx.execute(st -> {
            if (s.sandboxTenantId() != null) {
                var t = lifecycleStore.tenantDates(s.sandboxTenantId()).orElseThrow();
                if (!t.sandbox()) {
                    throw new IllegalStateException("tenant " + t.slug() + " is not a sandbox");
                }
                lifecycleStore.setRetention(t.id(), 0, null);
                if (TenantLifecycle.ACTIVE.equals(t.state()) || TenantLifecycle.SUSPENDED.equals(t.state())) {
                    lifecycle.getObject().transition(t.id(), new Status(TenantLifecycle.TERMINATING, null),
                            "Sandbox ended: " + reason, true);
                }
            }
            store.expired(s.tenantId(), s.id());
            audit.record("TENANT_SANDBOX_ENDED", s.tenantId(), Map.of("sandboxId", s.id().toString(),
                    "sandboxTenantId", String.valueOf(s.sandboxTenantId()), "reason", reason));
            return null;
        }));
    }

    /** {@code <source>-sbx-<4 hex>}, within the slug rule (3..42 chars, [a-z0-9-]). */
    static String slug(String source, UUID sandbox) {
        String hex = sandbox.toString().replace("-", "");
        String suffix = "-sbx-" + hex.substring(hex.length() - 4);
        String base = source.length() > 42 - suffix.length() ? source.substring(0, 42 - suffix.length()) : source;
        return base.replaceAll("-+$", "") + suffix;
    }

    private void notifyReady(UUID tenant, UUID id) {
        TenantNotices n = notices.getIfAvailable();
        if (n == null) {
            return;
        }
        try {
            SandboxRow s = call(() -> platformTx.execute(st -> store.one(tenant, id).orElseThrow()));
            TenantContext.callWith(new TenantContext(tenant, null, "lifecycle", id.toString(), null), () ->
                    n.notify(new TenantNotices.Notice(TenantNotices.TENANT_SANDBOX_READY,
                            vn.yourhrm.saas.api.SaasPermissions.SANDBOX_CREATE,
                            Map.of("sandbox", String.valueOf(s.sandboxSlug()), "expiresAt",
                                    String.valueOf(s.expiresAt())),
                            "saas.tenant_sandbox", id, "/saas/sandbox", "tenant-sandbox:" + id)));
        } catch (Exception e) {
            log.warn("Could not notify tenant {} that sandbox {} is ready: {}", tenant, id,
                    e.getClass().getSimpleName());
        }
    }

    private static <T> T call(Callable<T> op) {
        try {
            return PlatformContext.isBound() ? op.call() : PlatformContext.call("sandbox", op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
