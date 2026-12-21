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
import vn.yourhrm.saas.internal.application.entitlement.EntitlementService;
import vn.yourhrm.saas.internal.application.lifecycle.LifecycleJobs.LifecycleTask;
import vn.yourhrm.saas.internal.application.tenant.IdentityProvisioning;
import vn.yourhrm.saas.internal.application.tenant.TenantLifecycleService;
import vn.yourhrm.saas.internal.domain.entitlement.Capabilities;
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
    private static final java.time.ZoneId VIETNAM = java.time.ZoneId.of("Asia/Ho_Chi_Minh");
    /** The plan limit {@code sandbox.days} as resolved (D-dev2-21). */
    static final String SANDBOX_DAYS = "limit.sandbox.days";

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
    private final ObjectProvider<EntitlementService> entitlements;
    private final int maxAttempts;
    private final String sharedCluster;
    private final ObjectProvider<IdentityProvisioning> identity;

    public SandboxService(SandboxStore store, LifecycleStore lifecycleStore,
            ObjectProvider<TenantLifecycleService> lifecycle, ObjectProvider<TenantNotices> notices,
            ObjectProvider<AuthorizationService> authz, ObjectProvider<ExportAuditTrail> auditTrail,
            ObjectProvider<EntitlementService> entitlements, PlatformAudit audit, @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm,
            @Qualifier(SaasDb.TX) PlatformTransactionManager saasTm,
            @Value("${yhrm.saas.sandbox.days:30}") int days,
            @Value("${yhrm.saas.sandbox.max-attempts:3}") int maxAttempts,
            @Value("${yhrm.saas.provisioning.cluster-id:pool-hcm-01}") String sharedCluster,
            ObjectProvider<IdentityProvisioning> identity) {
        this.store = store;
        this.lifecycleStore = lifecycleStore;
        this.lifecycle = lifecycle;
        this.notices = notices;
        this.authz = authz;
        this.entitlements = entitlements;
        this.auditTrail = auditTrail;
        this.audit = audit;
        this.platformTx = new TransactionTemplate(platformTm);
        this.saasTx = new TransactionTemplate(saasTm);
        this.days = days;
        this.maxAttempts = maxAttempts;
        this.sharedCluster = sharedCluster;
        this.identity = identity;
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
        n += remind();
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
            Provisioned done = call(() -> platformTx.execute(st -> {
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
                // D-dev2-21: the plan's sandbox.days when the source's plan has one, else the configured days
                Capabilities caps = sourceCapabilities(r.tenantId());
                int lifetime = caps == null ? days : caps.limit(SANDBOX_DAYS).map(v -> v.intValue())
                        .filter(v -> v > 0 && v <= 365).orElse(days);
                Instant expires = Instant.now().plus(Duration.ofDays(lifetime));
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
                detail.put("days", lifetime);
                detail.put("expiresAt", expires.toString());
                audit.record("TENANT_SANDBOX_CREATED", r.tenantId(), detail);
                return new Provisioned(sandbox, caps, expires, src);
            }));
            copyEntitlements(done.sandbox(), done.caps(), done.expires());
            openOwnerSignIn(r, done);
            notifyReady(r.tenantId(), r.id());
        } catch (RuntimeException e) {
            boolean last = r.attempts() >= maxAttempts;
            log.warn("Sandbox {} of tenant {} failed (attempt {}): {}", r.id(), r.tenantId(), r.attempts(),
                    org.springframework.core.NestedExceptionUtils.getMostSpecificCause(e).getMessage());
            Throwable cause = org.springframework.core.NestedExceptionUtils.getMostSpecificCause(e);
            String msg = cause.getClass().getSimpleName() + ": " + String.valueOf(cause.getMessage());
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
            if (s.sandboxTenantId() != null) {
                inSandbox(s.sandboxTenantId(), () -> saasTx.execute(st2 -> store.endOverrides()));
            }
            audit.record("TENANT_SANDBOX_ENDED", s.tenantId(), Map.of("sandboxId", s.id().toString(),
                    "sandboxTenantId", String.valueOf(s.sandboxTenantId()), "reason", reason));
            return null;
        }));
    }

    /** The source's tenant-wide capabilities today (null without an entitlement service: tests / stand-ins). */
    private Capabilities sourceCapabilities(UUID source) {
        EntitlementService e = entitlements.getIfAvailable();
        if (e == null) {
            return null;
        }
        try {
            return TenantContext.callWith(new TenantContext(source, null, "sandbox", "sandbox-entitlements", null),
                    () -> e.capabilities(null, null));
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    /**
     * D-dev2-20: the sandbox has no subscription (never billed). It gets the source's capabilities (plan, add-ons,
     * overrides; not the baseline, which every tenant resolves anyway) as OVERRIDE entitlements that end with the
     * sandbox. Tenant-wide only: a module the source has for some legal entities only is not opened.
     */
    private int copyEntitlements(UUID sandbox, Capabilities caps, Instant expires) {
        if (caps == null) {
            return 0;
        }
        java.time.LocalDate today = java.time.LocalDate.now(VIETNAM);
        java.time.LocalDate end = expires.atZone(VIETNAM).toLocalDate().plusDays(1);
        int n = inSandbox(sandbox, () -> saasTx.execute(st -> {
            if (store.hasOverrides()) {
                return 0;      // a retried copy: written already
            }
            int count = 0;
            for (var f : caps.features().entrySet()) {
                if (!Capabilities.SOURCE_BASELINE.equals(f.getValue().source())) {
                    store.insertOverride(f.getKey(), f.getValue().enabled(), null, today, end);
                    count++;
                }
            }
            for (var l : caps.limits().entrySet()) {
                store.insertOverride(l.getKey(), true, l.getValue().value(), today, end);
                count++;
            }
            return count;
        }));
        log.info("Sandbox tenant {}: {} entitlement override(s) until {}", sandbox, n, end);
        EntitlementService e = entitlements.getIfAvailable();
        if (e != null) {
            e.evict(sandbox);
        }
        return n;
    }

    private record Provisioned(UUID sandbox, Capabilities caps, Instant expires, Source source) {
    }

    /**
     * D-dev2-19: the source's owner, and only the owner, signs in to the sandbox with the same account: the sandbox
     * gets its own Organization in the shared realm and the owner's identity becomes a member (BR-SAAS-044: one
     * identity, several tenants; at sign-in the person picks the Organization). Nobody else's account is copied. A
     * source in a DEDICATED realm has its owner there, not in the shared realm: no sign-in is opened (audited). Runs
     * once, after the copy is READY; a failure is logged and audited, the copy stays (the operator may end it and the
     * tenant request a new one).
     */
    private void openOwnerSignIn(SandboxRow r, Provisioned done) {
        IdentityProvisioning idp = identity.getIfAvailable();
        Source src = done.source();
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("sandboxId", r.id().toString());
        detail.put("sandboxTenantId", done.sandbox().toString());
        String outcome;
        if (idp == null || src.ownerIdentityId() == null) {
            outcome = "NO_OWNER";
        } else if (src.identityRealm() != null) {
            outcome = "DEDICATED_REALM";
        } else {
            try {
                String slug = slug(src.slug(), done.sandbox());
                String org = idp.createOrganization(null, done.sandbox(), slug, src.name() + " (sandbox)");
                idp.addOrganizationMember(null, org, src.ownerIdentityId());
                detail.put("organizationId", org);
                outcome = "OPENED";
            } catch (RuntimeException e) {
                log.warn("Sandbox {} of tenant {}: the owner's sign-in could not be opened: {}", r.id(), r.tenantId(),
                        e.getClass().getSimpleName());
                outcome = "FAILED";
            }
        }
        detail.put("outcome", outcome);
        call(() -> platformTx.execute(st -> {
            audit.record("TENANT_SANDBOX_SIGN_IN", r.tenantId(), detail);
            return null;
        }));
    }

    /** Runs {@code op} in the sandbox tenant's context, as the system (saas pool writes, audited in the sandbox). */
    private static <T> T inSandbox(UUID sandbox, Callable<T> op) {
        try {
            return TenantContext.callWith(new TenantContext(sandbox, null, "sandbox", "sandbox:" + sandbox, null), op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** D-dev2-21: reminds the requester 7 days and 1 day before the sandbox ends (once each). */
    int remind() {
        int n = 0;
        for (int step : new int[] {1, 7}) {
            for (SandboxRow s : call(() -> platformTx.execute(st -> store.toRemind(step)))) {
                call(() -> {
                    platformTx.executeWithoutResult(st -> store.reminded(s.tenantId(), s.id(), step));
                    return null;
                });
                notifyExpiring(s, step);
                n++;
            }
        }
        return n;
    }

    private void notifyExpiring(SandboxRow s, int step) {
        TenantNotices n = notices.getIfAvailable();
        if (n == null || s.requestedBy() == null) {
            return;
        }
        try {
            TenantContext.callWith(new TenantContext(s.tenantId(), null, "lifecycle", s.id().toString(), null), () ->
                    n.notifyUsers(new TenantNotices.Notice(TenantNotices.TENANT_SANDBOX_EXPIRING,
                            vn.yourhrm.saas.api.SaasPermissions.SANDBOX_CREATE,
                            Map.of("sandbox", String.valueOf(s.sandboxSlug()), "days", String.valueOf(step),
                                    "expiresAt", String.valueOf(s.expiresAt())),
                            "saas.tenant_sandbox", s.id(), "/saas/sandbox", "tenant-sandbox-expiring:" + s.id() + ":"
                                    + step), List.of(s.requestedBy())));
        } catch (Exception e) {
            log.warn("Could not remind tenant {} that sandbox {} ends: {}", s.tenantId(), s.id(),
                    e.getClass().getSimpleName());
        }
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
