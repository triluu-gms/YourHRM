package vn.yourhrm.saas.internal.application.lifecycle;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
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
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.TenantPurgeParticipant;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.identity.TenantIdentityPurgeService;
import vn.yourhrm.saas.internal.application.identity.TenantIdentityPurgeService.IdentityPurge;
import vn.yourhrm.saas.internal.application.tenant.TenantLifecycleService;
import vn.yourhrm.saas.internal.domain.lifecycle.PurgeGate;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle.Status;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.PurgeRun;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.RoleStatus;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.RowCount;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.TenantDates;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.storage.ObjectStorage;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * The tenant purge (P8 steps 3–5; BR-SAAS-019; D9, DESIGN §3.7) with its certificate.
 * <ol>
 * <li><b>Plan</b> (operator A, {@code PLATFORM_OPS}): only a TERMINATED tenant whose retention date passed and that
 * has no active TENANT legal hold; the plan records the rows per table.</li>
 * <li><b>Approve</b> (operator B, never A: four eyes, DB CHECK too) while the purge window is open (ops granted
 * {@code yhrm_purger} to {@code yhrm_owner}); the run becomes RUNNING and the worker executes it.</li>
 * <li><b>Run</b>: the identity step ({@link TenantIdentityPurgeService}), then batched DELETEs per table in FK order
 * through {@code saas.purge_tenant_rows} (one tenant, append-only triggers opened by {@code sys.purge_bypass} for that
 * tenant only; the keyring rows go with it: crypto-shred), then the object storage prefix, then the
 * {@link TenantPurgeParticipant}s (reporting store, indexes, caches), a check that no purgeable row is left, the export
 * links closed, the tenant moved to PURGED.</li>
 * <li><b>Certificate</b>: counts per table, what the vendor keeps as its own records ({@code saas.tenant_data_policy},
 * audit log), backups, operators and times; SHA-256 of its canonical JSON; written to the platform audit chain
 * ({@code TENANT_PURGE_CERTIFICATE}) and served to the operator and to the owner's contact.</li>
 * </ol>
 * A failure leaves the run FAILED with the error; a second operator resumes it (every step is idempotent).
 * <p>
 * Safeguards of 2026-12-15 ({@link PurgeGate}): a real tenant is not purged while D-dev2-08 waits for legal
 * ({@code purge-block-real-tenants}); every deployed store must have a participant ({@code purge-required-stores},
 * D-dev2-10); the approval names the window ticket, recorded with the platform audit at start and end; the job refuses
 * to run as a superuser and warns when {@code yhrm_purger} is still granted afterwards (D-dev2-11). Runbook:
 * {@code docs/05-deployment/runbooks/tenant-purge.md}.
 */
@Service
public class TenantPurgeService {

    private static final Logger log = LoggerFactory.getLogger(TenantPurgeService.class);
    private static final int MAX_ERROR = 500;

    private final LifecycleStore store;
    private final TenantIdentityPurgeService identity;
    private final ObjectProvider<TenantLifecycleService> lifecycle;
    private final ObjectProvider<ObjectStorage> storage;
    private final ObjectProvider<TenantPurgeParticipant> participants;
    private final PlatformAudit audit;
    private final JsonMapper json;
    private final TransactionTemplate tx;
    private final int batch;
    private final String backupStatement;
    private final java.util.Set<String> requiredStores;
    private final boolean blockRealTenants;

    public TenantPurgeService(LifecycleStore store, TenantIdentityPurgeService identity,
            ObjectProvider<TenantLifecycleService> lifecycle, ObjectProvider<ObjectStorage> storage,
            ObjectProvider<TenantPurgeParticipant> participants, PlatformAudit audit, JsonMapper json,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager tm,
            @Value("${yhrm.saas.lifecycle.purge-batch:10000}") int batch,
            @Value("${yhrm.saas.lifecycle.backup-retention-days:35}") int backupDays,
            @Value("${yhrm.saas.lifecycle.purge-required-stores:}") List<String> requiredStores,
            @Value("${yhrm.saas.lifecycle.purge-block-real-tenants:true}") boolean blockRealTenants) {
        this.store = store;
        this.identity = identity;
        this.lifecycle = lifecycle;
        this.storage = storage;
        this.participants = participants;
        this.audit = audit;
        this.json = json;
        this.tx = new TransactionTemplate(tm);
        this.batch = batch;
        this.backupStatement = "Encrypted backups expire within " + backupDays + " days of the purge [verify-legal]";
        this.requiredStores = PurgeGate.stores(requiredStores);
        this.blockRealTenants = blockRealTenants;
    }

    /** What the purge would delete and keep, without changing anything. */
    public record Footprint(TenantDates tenant, boolean purgeWindowOpen, boolean legalHold, List<RowCount> tables,
            long purgeableRows, long retainedRows) {
    }

    public Footprint footprint(UUID tenantId) {
        return tx.execute(st -> {
            TenantDates t = store.tenantDates(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
            List<RowCount> counts = store.rowCounts(tenantId).stream().filter(c -> c.rows() > 0).toList();
            long purgeable = counts.stream().filter(RowCount::purgeable).mapToLong(RowCount::rows).sum();
            long kept = counts.stream().filter(c -> !c.purgeable()).mapToLong(RowCount::rows).sum();
            boolean hold = store.holds(tenantId, true).stream().anyMatch(h -> "TENANT".equals(h.scope()));
            return new Footprint(t, store.purgeWindowOpen(), hold, counts, purgeable, kept);
        });
    }

    public List<PurgeRun> runs(UUID tenantId) {
        return tx.execute(st -> store.purgeRuns(tenantId));
    }

    public PurgeRun run(UUID tenantId, UUID runId) {
        return tx.execute(st -> store.purgeRun(tenantId, runId)
                .orElseThrow(() -> ApiException.notFound("purge run", runId)));
    }

    /** Operator A plans the purge. */
    public PurgeRun plan(UUID tenantId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason (ticket, contract) is required");
        }
        UUID operator = requireOperator();
        return tx.execute(st -> {
            TenantDates t = purgeable(tenantId);
            if (PurgeGate.blockedPendingLegal(blockRealTenants, t.sandbox(), t.activatedAt())) {
                throw ApiException.conflict("purge-blocked-pending-legal", "Tenant " + t.slug()
                        + " is a live customer tenant: its purge waits for the legal decision on the audit log "
                        + "(D-dev2-08)");
            }
            Map<String, Long> plan = new LinkedHashMap<>();
            store.rowCounts(tenantId).stream().filter(c -> c.purgeable() && c.rows() > 0)
                    .forEach(c -> plan.put(c.table(), c.rows()));
            UUID id;
            try {
                id = store.insertPurgeRun(tenantId, reason.strip(), operator, json.writeValueAsString(plan));
            } catch (org.springframework.dao.DuplicateKeyException e) {
                throw ApiException.conflict("purge-open", "Tenant " + t.slug() + " already has an open purge run");
            }
            audit.record("TENANT_PURGE_PLANNED", tenantId, Map.of("runId", id.toString(), "reason", reason.strip(),
                    "rows", plan.values().stream().mapToLong(Long::longValue).sum()));
            return store.purgeRun(tenantId, id).orElseThrow();
        });
    }

    /**
     * Operator B (never the planner) approves, naming the change ticket of the purge window; the worker runs it.
     * Also resumes a FAILED run.
     */
    public PurgeRun approve(UUID tenantId, UUID runId, String ticket) {
        UUID operator = requireOperator();
        if (ticket == null || ticket.isBlank()) {
            throw ApiException.unprocessable("ticket-required",
                    "Name the change ticket of the purge window (GRANT yhrm_purger, two-person)");
        }
        String tk = ticket.strip();
        return tx.execute(st -> {
            PurgeRun r = store.lockPurgeRun(tenantId, runId)
                    .orElseThrow(() -> ApiException.notFound("purge run", runId));
            if (operator.equals(r.plannedBy())) {
                throw new ApiException(HttpStatus.FORBIDDEN, "four-eyes",
                        "The purge must be approved by another operator than the one who planned it", Map.of());
            }
            if ("PLANNED".equals(r.status())) {
                purgeable(tenantId);
                requireWindow();
                requireSafeRoles();
                requireStoresCovered();
                store.purgeApproved(tenantId, runId, operator, tk);
                audit.record("TENANT_PURGE_APPROVED", tenantId, Map.of("runId", runId.toString(), "ticket", tk));
            } else if ("FAILED".equals(r.status())) {
                requireWindow();
                requireSafeRoles();
                requireStoresCovered();
                store.purgeRestarted(tenantId, runId, tk);
                audit.record("TENANT_PURGE_RESUMED", tenantId, Map.of("runId", runId.toString(), "ticket", tk));
            } else {
                throw ApiException.conflict("invalid-state", "The purge run is " + r.status());
            }
            return store.purgeRun(tenantId, runId).orElseThrow();
        });
    }

    public PurgeRun cancel(UUID tenantId, UUID runId, String reason) {
        requireOperator();
        return tx.execute(st -> {
            PurgeRun r = store.lockPurgeRun(tenantId, runId)
                    .orElseThrow(() -> ApiException.notFound("purge run", runId));
            if (!"PLANNED".equals(r.status())) {
                throw ApiException.conflict("invalid-state", "Only a PLANNED purge can be cancelled (" + r.status()
                        + ")");
            }
            store.purgeFinished(tenantId, runId, "CANCELLED", null, null, null, null, null, null);
            audit.record("TENANT_PURGE_CANCELLED", tenantId, Map.of("runId", runId.toString(),
                    "reason", String.valueOf(reason)));
            return store.purgeRun(tenantId, runId).orElseThrow();
        });
    }

    private TenantDates purgeable(UUID tenantId) {
        TenantDates t = store.tenantDates(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        if (!TenantLifecycle.TERMINATED.equals(t.state())) {
            throw ApiException.conflict("tenant-not-terminated", "Tenant " + t.slug() + " is " + t.state()
                    + ": only a TERMINATED tenant is purged");
        }
        if (t.purgeDueAt() == null || t.purgeDueAt().isAfter(Instant.now())) {
            throw ApiException.conflict("retention-not-ended", "Tenant " + t.slug()
                    + " is in its retention period until " + t.purgeDueAt());
        }
        if (store.holds(tenantId, true).stream().anyMatch(h -> "TENANT".equals(h.scope()))) {
            throw ApiException.conflict("legal-hold", "Tenant " + t.slug() + " is under a legal hold");
        }
        return t;
    }

    private void requireWindow() {
        if (!store.purgeWindowOpen()) {
            throw ApiException.conflict("purge-window-closed",
                    "The purge window is closed: ops must grant yhrm_purger to yhrm_owner (two-person) first");
        }
    }

    private void requireSafeRoles() {
        RoleStatus roles = store.roleStatus();
        String problem = PurgeGate.superuserProblem(roles.ownerRole(), roles.ownerSuperuser(), roles.sessionRole(),
                roles.sessionSuperuser());
        if (problem != null) {
            throw ApiException.conflict("purge-superuser", "The purge never runs as a superuser: " + problem);
        }
    }

    private void requireStoresCovered() {
        List<String> missing = PurgeGate.uncovered(requiredStores,
                participants.orderedStream().map(TenantPurgeParticipant::store).toList(),
                storage.getIfAvailable() != null);
        if (!missing.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "purge-store-uncovered",
                    "Deployed stores without a purge participant: " + missing, Map.of("stores", missing));
        }
    }

    private static UUID requireOperator() {
        UUID op = PlatformContext.operatorId();
        if (op == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "operator-required", "An operator is required", Map.of());
        }
        return op;
    }

    // ============================================================================================ worker

    /** Runs the next RUNNING purge; false when none. */
    public boolean runOnce() {
        Optional<PurgeRun> next = call("tenant-purge", () -> tx.execute(st -> store.purgeRuns(null).stream()
                .filter(r -> "RUNNING".equals(r.status())).findFirst()));
        if (next.isEmpty()) {
            return false;
        }
        PurgeRun r = next.get();
        try {
            call("tenant-purge", () -> {
                execute(r);
                return null;
            });
        } catch (RuntimeException e) {
            log.error("Purge {} of tenant {} failed", r.id(), r.tenantId(), e);
            String error = e.getClass().getSimpleName() + ": " + e.getMessage();
            String cut = error.length() > MAX_ERROR ? error.substring(0, MAX_ERROR) : error;
            call("tenant-purge", () -> tx.execute(st -> {
                store.purgeFinished(r.tenantId(), r.id(), "FAILED", null, null, null, null, null, cut);
                audit.record("TENANT_PURGE_FAILED", r.tenantId(), Map.of("runId", r.id().toString(), "error", cut));
                return null;
            }));
        }
        return true;
    }

    public int drain() {
        int n = 0;
        while (runOnce()) {
            n++;
        }
        return n;
    }

    private void execute(PurgeRun r) {
        UUID tenant = r.tenantId();
        TenantDates before = tx.execute(st -> store.tenantDates(tenant).orElseThrow());
        String ticket = tx.execute(st -> {
            requireSafeRoles();
            String tk = String.valueOf(store.windowTicket(tenant, r.id()));
            audit.record("TENANT_PURGE_STARTED", tenant, Map.of("runId", r.id().toString(), "ticket", tk));
            return tk;
        });
        // 1. identities (idempotent)
        IdentityPurge ip = identity.purge(tenant, "Tenant purge " + r.id() + ": " + r.reason());
        if ("FAILED".equals(ip.status())) {
            throw new IllegalStateException("Identity purge failed: " + ip.error());
        }
        // 2. rows, children first, in batches; keyring rows included (crypto-shred)
        Map<String, Long> deleted = new LinkedHashMap<>();
        JsonNode prior = json.readTree(r.deleted() == null ? "{}" : r.deleted());
        prior.properties().forEach(e -> deleted.put(e.getKey(), e.getValue().asLong()));
        List<RowCount> plan = tx.execute(st -> store.rowCounts(tenant)).stream().filter(RowCount::purgeable)
                .sorted(Comparator.comparingInt(RowCount::purgeLevel).thenComparing(RowCount::table)).toList();
        int keys = 0;
        for (RowCount c : plan) {
            long total = deleted.getOrDefault(c.table(), 0L);
            long n;
            do {
                n = tx.execute(st -> store.purgeBatch(tenant, c.table(), batch));
                total += n;
            } while (n > 0);
            if (total > 0) {
                deleted.put(c.table(), total);
                if (c.table().equals("saas.subject_key") || c.table().equals("saas.tenant_key")) {
                    keys += (int) total;
                }
                long sum = deleted.values().stream().mapToLong(Long::longValue).sum();
                String d = json.writeValueAsString(deleted);
                tx.executeWithoutResult(st -> store.purgeProgress(tenant, r.id(), d, sum));
            }
        }
        // 3. object storage
        ObjectStorage s = storage.getIfAvailable();
        int objects = s == null ? -1 : s.deletePrefix(tenant, tenant + "/");
        if (objects < 0 && requiredStores.contains(PurgeGate.OBJECT_STORAGE)) {
            throw new IllegalStateException("The object storage adapter cannot delete a prefix (D-dev2-10)");
        }
        // 4. other stores
        Map<String, Object> others = new LinkedHashMap<>();
        if (objects >= 0) {
            others.put(PurgeGate.OBJECT_STORAGE, objects);
        }
        for (TenantPurgeParticipant p : participants.orderedStream().toList()) {
            others.put(p.store(), p.purge(tenant));
        }
        // 5. verify, close, certify
        List<RowCount> left = tx.execute(st -> store.rowCounts(tenant)).stream()
                .filter(c -> c.purgeable() && c.rows() > 0).toList();
        if (!left.isEmpty()) {
            throw new IllegalStateException("Rows left after the purge: " + left.stream()
                    .map(c -> c.table() + "=" + c.rows()).toList());
        }
        Map<String, Long> retained = new LinkedHashMap<>();
        tx.execute(st -> store.rowCounts(tenant)).stream().filter(c -> !c.purgeable() && c.rows() > 0)
                .forEach(c -> retained.put(c.table(), c.rows()));
        int keysDestroyed = keys;
        int objectsDeleted = objects;
        tx.executeWithoutResult(st -> {
            store.closeExports(tenant);
            lifecycle.getObject().transition(tenant, new Status(TenantLifecycle.PURGED, null),
                    "Tenant purge " + r.id(), true);
            store.markPurged(tenant);
            TenantDates after = store.tenantDates(tenant).orElseThrow();
            PurgeRun now = store.purgeRun(tenant, r.id()).orElseThrow();
            Map<String, Object> cert = new LinkedHashMap<>();
            cert.put("certificateNo", "PURGE-" + r.id());
            cert.put("tenantId", tenant.toString());
            cert.put("tenantSlug", before.slug());
            cert.put("terminatedAt", String.valueOf(before.terminatedAt()));
            cert.put("purgeDueAt", String.valueOf(before.purgeDueAt()));
            cert.put("purgedAt", String.valueOf(after.purgedAt()));
            cert.put("plannedBy", String.valueOf(now.plannedBy()));
            cert.put("approvedBy", String.valueOf(now.approvedBy()));
            cert.put("reason", now.reason());
            cert.put("deletedRows", deleted);
            cert.put("totalDeletedRows", deleted.values().stream().mapToLong(Long::longValue).sum());
            cert.put("keysDestroyed", keysDestroyed);
            cert.put("objectStorage", objectsDeleted < 0 ? "NOT_SUPPORTED_BY_STORE" : objectsDeleted + " objects");
            cert.put("identity", ip.status());
            cert.put("windowTicket", ticket);
            cert.put("otherStores", PurgeGate.coverage(others));
            cert.put("retainedVendorRecords", retained);
            cert.put("auditLog", "audit.audit_event of the tenant is retained pending the legal decision D-dev2-08 "
                    + "(a copy was in the offboarding export) [verify-legal]");
            cert.put("operatorAccessLog", "saas.operator_access_log and saas.support_grant are kept as vendor "
                    + "records for RETENTION.OPERATOR_ACCESS_LOG_YEARS (D-dev2-07) [verify-legal]");
            cert.put("backups", backupStatement);
            List<String> notCovered = new ArrayList<>(PurgeGate.notCovered(others.keySet()));
            cert.put("notCovered", notCovered);
            String canonical = json.writeValueAsString(cert);
            String sha = sha256(canonical);
            store.purgeFinished(tenant, r.id(), "COMPLETED", objectsDeleted, ip.status(), keysDestroyed, canonical,
                    sha, null);
            Map<String, Object> event = new LinkedHashMap<>(cert);
            event.put("certificateSha256", sha);
            audit.record("TENANT_PURGE_CERTIFICATE", tenant, event);
        });
        log.info("Tenant {} purged: {} rows, {} objects", before.slug(),
                deleted.values().stream().mapToLong(Long::longValue).sum(), objects);
        tx.executeWithoutResult(st -> {
            boolean open = store.roleStatus().purgerGranted();
            if (open) {
                log.warn("Purge {} done but yhrm_purger is still granted to the owner: ops must REVOKE it now "
                        + "(ticket {})", r.id(), ticket);
            }
            audit.record("TENANT_PURGE_FINISHED", tenant, Map.of("runId", r.id().toString(), "ticket", ticket,
                    "status", "COMPLETED", "purgeWindowStillOpen", open));
        });
    }

    static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static <T> T call(String purpose, Callable<T> op) {
        try {
            return PlatformContext.isBound() ? op.call() : PlatformContext.call(purpose, op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
