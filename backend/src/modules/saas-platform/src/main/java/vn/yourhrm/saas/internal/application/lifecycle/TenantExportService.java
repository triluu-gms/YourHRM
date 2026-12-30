package vn.yourhrm.saas.internal.application.lifecycle;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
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
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.ExportAuditTrail;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.saas.api.TenantExportExclusion;
import vn.yourhrm.saas.api.TenantExportExclusions;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.identity.StepUp;
import vn.yourhrm.saas.internal.domain.lifecycle.ArchiveCipher;
import vn.yourhrm.saas.internal.domain.tenant.TenantLifecycle;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.lifecycle.ExportSecretCipher;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.ColumnInfo;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.DataTable;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.ExportRow;
import vn.yourhrm.saas.internal.infra.lifecycle.OffboardingStore;
import vn.yourhrm.saas.internal.infra.lifecycle.OffboardingStore.OwnTenant;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore.NewAccess;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.delivery.TenantNotices;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.storage.ObjectStorage;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The full tenant export at offboarding (P8a; BR-SAAS-018, NFR-SAAS-019).
 * <ul>
 * <li><b>Who.</b> The Tenant Owner (permission {@code saas.tenant_export.execute} and the owner identity of the tenant,
 * {@code yhrm.saas.lifecycle.export-owner-only}), an operator ({@code PLATFORM_OPS}), or automatically when the tenant
 * enters TERMINATING (contract end; {@link OffboardingLifecycle}). One open export per tenant: a second request
 * returns the open one.</li>
 * <li><b>When.</b> Due 72 hours after the request ({@code due_at}); built in the background by
 * {@link #runOnce} (scheduler or {@code POST /api/v1/platform/ops/lifecycle/run}); a failed attempt is retried up to
 * {@code max-attempts} times.</li>
 * <li><b>What.</b> Every row of the tenant in every module schema (the {@code saas.tenant_data_tables} plan, read
 * through {@code saas.export_tenant_rows}: one tenant only, no ciphertext, no P3 column), the clear values of the
 * encrypted / P3 columns that their modules supply ({@link TenantExportContributor}, D-dev2-02; the rest is listed as
 * omitted), the tenant's audit log, the data dictionary from the column comments, and the documents the rows point
 * to, in the documented archive format
 * ({@link TenantExportWriter#FORMAT}).</li>
 * <li><b>Protection.</b> The archive is encrypted with a random passphrase (OpenSSL format, {@link ArchiveCipher});
 * the passphrase is stored only sealed with the tenant's key ({@link ExportSecretCipher}, D-dev2-03), is shown to the
 * owner on a separate call after an MFA step-up ({@link StepUp}, acr >= 2) and to an operator only with a reason
 * (operator access log + platform audit); the file is downloaded through a short-lived signed link
 * (5 minutes) during {@code export-link-days} (default 30, P8 step 2), then the export EXPIRES and its file and
 * passphrase are deleted.</li>
 * <li><b>Audit.</b> Every request, completion, link and passphrase reveal: Core's audit (tenant side, through
 * {@link ExportAuditTrail}) or the platform audit (operator side).</li>
 * </ul>
 */
@Service
public class TenantExportService {

    private static final Logger log = LoggerFactory.getLogger(TenantExportService.class);
    static final Duration DUE = Duration.ofHours(72);
    static final Duration LINK_TTL = Duration.ofMinutes(5);
    static final int PAGE = 5_000;
    private static final int MAX_ERROR = 500;

    /** A download: the signed link (valid {@link #LINK_TTL}) and what to check. */
    public record Link(URI url, String fileName, String sha256, Instant linkExpiresAt, Instant exportExpiresAt,
            String decryptCommand) {
    }

    public record Passphrase(UUID exportId, String passphrase, String decryptCommand) {
    }

    private final LifecycleStore store;
    private final OffboardingStore tenantStore;
    private final ObjectProvider<ObjectStorage> storage;
    private final ObjectProvider<ExportAuditTrail> auditTrail;
    private final ObjectProvider<TenantNotices> notices;
    private final ObjectProvider<TenantExportContributor> contributors;
    private final ObjectProvider<TenantExportExclusions> exclusions;
    private final PlatformAudit platformAudit;
    private final ExportSecretCipher cipher;
    private final StepUp stepUp;
    private final SupportGrantStore accessLog;
    private final JsonMapper json;
    private final TransactionTemplate platformTx;
    private final TransactionTemplate saasTx;
    private final boolean ownerOnly;
    private final int linkDays;
    private final int maxAttempts;

    public TenantExportService(LifecycleStore store, OffboardingStore tenantStore, ObjectProvider<ObjectStorage> storage,
            ObjectProvider<ExportAuditTrail> auditTrail, ObjectProvider<TenantNotices> notices,
            ObjectProvider<TenantExportContributor> contributors, ObjectProvider<TenantExportExclusions> exclusions,
            PlatformAudit platformAudit, ExportSecretCipher cipher, StepUp stepUp, SupportGrantStore accessLog,
            JsonMapper json,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTm,
            @Qualifier(SaasDb.TX) PlatformTransactionManager saasTm,
            @Value("${yhrm.saas.lifecycle.export-owner-only:true}") boolean ownerOnly,
            @Value("${yhrm.saas.lifecycle.export-link-days:30}") int linkDays,
            @Value("${yhrm.saas.lifecycle.export-max-attempts:3}") int maxAttempts, Environment env) {
        requireOwnerOnlyOutsideDev(ownerOnly, env);
        this.store = store;
        this.tenantStore = tenantStore;
        this.storage = storage;
        this.auditTrail = auditTrail;
        this.notices = notices;
        this.contributors = contributors;
        this.exclusions = exclusions;
        this.platformAudit = platformAudit;
        this.cipher = cipher;
        this.stepUp = stepUp;
        this.accessLog = accessLog;
        this.json = json;
        this.platformTx = new TransactionTemplate(platformTm);
        this.saasTx = new TransactionTemplate(saasTm);
        this.ownerOnly = ownerOnly;
        this.linkDays = linkDays;
        this.maxAttempts = maxAttempts;
    }

    /**
     * D-dev2-01 (BA 2026-12-15): only the Tenant Owner exports the whole tenant. {@code export-owner-only=false} is
     * for local development and tests only; any other environment refuses to start with it.
     */
    static void requireOwnerOnlyOutsideDev(boolean ownerOnly, Environment env) {
        if (!ownerOnly && !env.matchesProfiles("dev | test")) {
            throw new IllegalStateException("yhrm.saas.lifecycle.export-owner-only=false is allowed only with the dev "
                    + "or test profile (D-dev2-01): the full tenant export is for the Tenant Owner only");
        }
    }

    // ============================================================================================ tenant side

    /** The bound tenant's exports (newest first). */
    public List<ExportRow> myExports() {
        return saasTx.execute(st -> tenantStore.exports());
    }

    /** The Tenant Owner requests the full export (idempotent while one is open). */
    public ExportRow requestAsOwner(String reason) {
        TenantContext ctx = TenantContext.current();
        ExportRow row = saasTx.execute(st -> {
            requireOwner();
            Optional<ExportRow> open = tenantStore.openExport();
            if (open.isPresent()) {
                return open.get();
            }
            UUID id = tenantStore.insertExport("OWNER_REQUEST", ctx.userAccountId(), clean(reason),
                    Instant.now().plus(DUE));
            return tenantStore.export(id).orElseThrow();
        });
        audit("REQUEST", row, Map.of());
        return row;
    }

    /** A signed link to the archive (owner only), counted and audited. */
    public Link linkAsOwner(UUID exportId) {
        ExportRow row = saasTx.execute(st -> {
            requireOwner();
            ExportRow r = tenantStore.export(exportId).orElseThrow(() -> ApiException.notFound("export", exportId));
            requireReady(r);
            tenantStore.countDownload(exportId);
            return r;
        });
        Link link = link(row);
        audit("DOWNLOAD", row, Map.of("sha256", row.sha256()));
        return link;
    }

    /** The archive passphrase (owner only, MFA step-up acr >= 2 within the step-up age), audited. */
    public Passphrase passphraseAsOwner(UUID exportId) {
        record Found(ExportRow row, byte[] sealed) {
        }
        Found f = saasTx.execute(st -> {
            requireOwner();
            ExportRow r = tenantStore.export(exportId).orElseThrow(() -> ApiException.notFound("export", exportId));
            requireReady(r);
            return new Found(r, tenantStore.passphrase(exportId));
        });
        if (f.sealed() == null) {
            throw ApiException.conflict("export-not-ready", "The export has no passphrase (expired)");
        }
        String evidence = stepUp.require();
        String passphrase = cipher.open(f.row().tenantId(), exportId, f.sealed());
        audit("PASSPHRASE_REVEALED", f.row(), Map.of("stepUp", evidence));
        return new Passphrase(exportId, passphrase, ArchiveCipher.COMMAND);
    }

    private void requireOwner() {
        TenantContext ctx = TenantContext.current();
        OwnTenant t = tenantStore.ownTenant().orElseThrow(() -> ApiException.notFound("tenant", ctx.tenantId()));
        if (TenantLifecycle.PURGED.equals(t.state())) {
            throw ApiException.conflict("tenant-purged", "The tenant's data was purged");
        }
        if (ownerOnly && (t.ownerIdentityId() == null || ctx.identityId() == null
                || !t.ownerIdentityId().toString().equalsIgnoreCase(ctx.identityId()))) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "owner-only",
                    "Only the Tenant Owner may export the whole tenant", Map.of());
        }
    }

    private void audit(String what, ExportRow r, Map<String, String> more) {
        ExportAuditTrail trail = auditTrail.getIfAvailable();
        if (trail == null) {
            log.warn("No export audit trail: tenant export {} {} not audited", r.id(), what);
            return;
        }
        Map<String, String> d = new LinkedHashMap<>();
        d.put("event", what);
        d.put("status", r.status());
        d.put("trigger", r.triggerType());
        d.putAll(more);
        trail.record(new ExportAuditTrail.Entry("EXPORT", "saas", "tenant_export", r.id(), null, true, d));
    }

    // ============================================================================================ operator side

    /** An operator requests the export of {@code tenantId} (idempotent while one is open). */
    public ExportRow requestAsOperator(UUID tenantId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required");
        }
        return platformTx.execute(st -> request(tenantId, "OPERATOR", null, PlatformContext.operatorId(), reason));
    }

    /** Inside a platform transaction: a new export of the tenant unless one is open. */
    ExportRow request(UUID tenantId, String trigger, UUID user, UUID operator, String reason) {
        LifecycleStore.TenantDates t = store.tenantDates(tenantId)
                .orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        if (TenantLifecycle.PURGED.equals(t.state()) || TenantLifecycle.PROVISIONING.equals(t.state())) {
            throw ApiException.conflict("invalid-state", "Tenant " + t.slug() + " is " + t.state());
        }
        Optional<ExportRow> open = store.openExport(tenantId);
        if (open.isPresent()) {
            return open.get();
        }
        UUID id = store.insertExport(tenantId, trigger, user, operator, clean(reason), Instant.now().plus(DUE));
        platformAudit.record("TENANT_EXPORT_REQUESTED", tenantId,
                Map.of("exportId", id.toString(), "trigger", trigger));
        return store.export(tenantId, id).orElseThrow();
    }

    public List<ExportRow> exports(UUID tenantId, String status, Integer limit) {
        return platformTx.execute(st -> tenantId != null ? store.exports(tenantId)
                : store.allExports(status, limit == null ? 100 : Math.clamp(limit, 1, 500)));
    }

    /**
     * A signed link for the operator to hand to the owner (e.g. once sign-in is closed): a reason, an EXPORT row in
     * the tenant-visible operator access log and the platform audit.
     */
    public Link linkAsOperator(UUID tenantId, UUID exportId, String reason, String operatorName) {
        String why = requireReason(reason);
        ExportRow row = platformTx.execute(st -> {
            ExportRow r = store.export(tenantId, exportId).orElseThrow(() -> ApiException.notFound("export", exportId));
            requireReady(r);
            store.countDownload(tenantId, exportId);
            logOperatorAccess(tenantId, exportId, "EXPORT", why, operatorName, "LINK_ISSUED");
            platformAudit.record("TENANT_EXPORT_LINK_ISSUED", tenantId,
                    Map.of("exportId", exportId.toString(), "reason", why));
            return r;
        });
        return link(row);
    }

    /**
     * The passphrase for the operator to hand over out of band (D-dev2-05): a reason, an UNMASK row in the
     * tenant-visible operator access log and the platform audit, in the same transaction as the read.
     */
    public Passphrase passphraseAsOperator(UUID tenantId, UUID exportId, String reason, String operatorName) {
        String why = requireReason(reason);
        byte[] sealed = platformTx.execute(st -> {
            ExportRow r = store.export(tenantId, exportId).orElseThrow(() -> ApiException.notFound("export", exportId));
            requireReady(r);
            byte[] p = store.passphrase(tenantId, exportId);
            if (p == null) {
                throw ApiException.conflict("export-not-ready", "The export has no passphrase (expired)");
            }
            logOperatorAccess(tenantId, exportId, "UNMASK", why, operatorName, "PASSPHRASE_REVEALED");
            platformAudit.record("TENANT_EXPORT_PASSPHRASE_REVEALED", tenantId,
                    Map.of("exportId", exportId.toString(), "reason", why));
            return p;
        });
        return new Passphrase(exportId, cipher.open(tenantId, exportId, sealed), ArchiveCipher.COMMAND);
    }

    private static String requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required");
        }
        return reason.strip();
    }

    /** One row of the tenant-visible operator access log (no support grant: the offboarding hand-over). */
    private void logOperatorAccess(UUID tenantId, UUID exportId, String action, String reason, String operatorName,
            String event) {
        UUID operator = PlatformContext.operatorId();
        if (operator == null) {
            throw new IllegalStateException("A signed-in platform operator is required");
        }
        String name = operatorName == null || operatorName.isBlank() ? operator.toString() : operatorName.strip();
        accessLog.insertAccessAsPlatform(new NewAccess(tenantId, operator, name, "OFFBOARDING_HANDOVER", null,
                Ids.newId(), null, reason, action, java.util.Set.of("saas"), "tenant_export", null,
                json.writeValueAsString(Map.of("exportId", exportId.toString(), "event", event)), null,
                Instant.now()));
    }

    private static void requireReady(ExportRow r) {
        if (!"READY".equals(r.status()) || r.expiresAt() == null || r.expiresAt().isBefore(Instant.now())) {
            throw ApiException.conflict("export-not-ready", "The export is " + r.status());
        }
    }

    private Link link(ExportRow r) {
        ObjectStorage s = storage.getIfAvailable();
        if (s == null) {
            throw new IllegalStateException("No object storage configured");
        }
        URI url = s.signedDownloadUrl(r.tenantId(), r.objectKey(), r.fileName(), "application/octet-stream",
                LINK_TTL);
        return new Link(url, r.fileName(), r.sha256(), Instant.now().plus(LINK_TTL), r.expiresAt(),
                ArchiveCipher.COMMAND);
    }

    // ============================================================================================ worker

    /** Builds the next requested export; false when there was none. */
    public boolean runOnce() {
        Optional<ExportRow> claimed = platform("tenant-export-claim", () -> platformTx.execute(st -> {
            store.failExhausted(maxAttempts);
            return store.claimExport(Instant.now().minus(Duration.ofMinutes(30)), maxAttempts);
        }));
        if (claimed.isEmpty()) {
            return false;
        }
        ExportRow r = claimed.get();
        try {
            platform("tenant-export", () -> {
                build(r);
                return null;
            });
        } catch (RuntimeException e) {
            log.error("Tenant export {} of tenant {} failed (attempt {})", r.id(), r.tenantId(), r.attempts(), e);
            String error = e.getClass().getSimpleName() + ": " + e.getMessage();
            String cut = error.length() > MAX_ERROR ? error.substring(0, MAX_ERROR) : error;
            boolean last = r.attempts() + 1 >= maxAttempts;
            platform("tenant-export-failed", () -> platformTx.execute(st -> {
                store.exportFailed(r.tenantId(), r.id(), cut, last);
                if (last) {
                    platformAudit.record("TENANT_EXPORT_FAILED", r.tenantId(), Map.of("exportId", r.id().toString()));
                }
                return null;
            }));
        }
        return true;
    }

    /** Builds every requested export (tests, catching up); returns how many were attempted. */
    public int drain() {
        int n = 0;
        while (runOnce()) {
            n++;
        }
        return n;
    }

    private void build(ExportRow r) {
        UUID tenant = r.tenantId();
        ObjectStorage s = storage.getIfAvailable();
        if (s == null) {
            throw new IllegalStateException("No object storage configured for tenant exports");
        }
        LifecycleStore.TenantDates t = platformTx.execute(st -> store.tenantDates(tenant).orElseThrow());
        List<DataTable> tables = platformTx.execute(st -> store.tables()).stream()
                .filter(DataTable::exportable).toList();
        Path zipFile = null;
        Path encFile = null;
        try {
            zipFile = Files.createTempFile("yhrm-tenant-export-", ".zip");
            encFile = Files.createTempFile("yhrm-tenant-export-", ".zip.enc");
            TenantExportWriter w;
            try (OutputStream out = Files.newOutputStream(zipFile);
                    TenantExportWriter writer = new TenantExportWriter(out, json, tenant)) {
                w = writer;
                List<ExportExclusions.Excl> declaredExclusions = ExportExclusions.declared(contributors, exclusions);
                for (DataTable table : tables) {
                    var columns = platformTx.execute(st -> store.columns(table.name()));
                    String comment = platformTx.execute(st -> store.tableComment(table.name()));
                    List<TenantExportContributor> mine = table.hasId() ? contributors.orderedStream()
                            .filter(c -> table.name().equals(c.table())).toList() : List.of();
                    // SAAS-P2C-01/02: *_bidx and declared secrets are never written, whatever their type
                    Map<String, TenantExportExclusion> excluded = ExportExclusions.forTable(table.name(),
                            columns.stream().map(ColumnInfo::name).toList(), declaredExclusions);
                    java.util.Set<String> clear = new java.util.HashSet<>();
                    mine.forEach(c -> clear.addAll(c.columns()));
                    clear.removeAll(excluded.keySet());
                    List<String> leaveOut = List.copyOf(excluded.keySet());
                    writer.table(table.name(), comment, columns, clear, excluded, sink -> {
                        UUID[] after = {null};
                        int n;
                        do {
                            UUID from = after[0];
                            List<String> lines = new java.util.ArrayList<>();
                            List<UUID> ids = new java.util.ArrayList<>();
                            n = platformTx.execute(st -> store.rows(tenant, table.name(), from,
                                    table.hasId() ? PAGE : null, leaveOut, (line, id) -> {
                                        lines.add(line);
                                        ids.add(id);
                                        after[0] = id;
                                    }));
                            ExportRowMerger.merge(json, lines, ids, contributed(tenant, mine, ids), clear)
                                    .forEach(sink);
                        } while (table.hasId() && n == PAGE);
                    });
                    platformTx.executeWithoutResult(st -> store.heartbeat(tenant, r.id()));
                }
                writer.documents(key -> {
                    try {
                        return s.get(tenant, key);
                    } catch (RuntimeException e) {
                        return null;
                    }
                });
                writer.finish(r.id(), t.slug(), Instant.now());
            }
            String passphrase = ArchiveCipher.newPassphrase();
            byte[] sealed = cipher.seal(tenant, r.id(), passphrase);
            MessageDigest sha = TenantExportWriter.sha256();
            try (InputStream in = Files.newInputStream(zipFile);
                    OutputStream out = new DigestOutputStream(Files.newOutputStream(encFile), sha)) {
                ArchiveCipher.encrypt(in, out, passphrase);
            }
            String hash = HexFormat.of().formatHex(sha.digest());
            String fileName = "yourhrm-" + t.slug() + "-export-" + r.id().toString().substring(0, 8) + ".zip.enc";
            String key = tenant + "/offboarding/exports/" + r.id() + "/" + fileName;
            s.put(tenant, key, "application/octet-stream", Files.readAllBytes(encFile), false);
            long size = Files.size(encFile);
            Instant expires = Instant.now().plus(Duration.ofDays(linkDays));
            platformTx.executeWithoutResult(st -> {
                store.exportReady(tenant, r.id(), TenantExportWriter.FORMAT, key, fileName, hash, size,
                        w.tableCount(), w.totalRows(), w.documentCount(), sealed, expires, w.omittedColumns(),
                        w.decryptedColumns(), w.excludedColumns().stream()
                                .map(x -> new LifecycleStore.ExcludedColumn(x.column(), x.reason().name())).toList());
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("exportId", r.id().toString());
                d.put("tables", w.tableCount());
                d.put("rows", w.totalRows());
                d.put("documents", w.documentCount());
                d.put("sha256", hash);
                d.put("late", Instant.now().isAfter(r.dueAt()));
                // D-dev2-02: complete only when no encrypted / pii:P3 column was left out
                d.put("complete", w.omittedColumns().isEmpty());
                d.put("omittedColumns", w.omittedColumns().size());
                d.put("decryptedColumns", w.decryptedColumns().size());
                d.put("excludedColumns", w.excludedColumns().size());
                platformAudit.record("TENANT_EXPORT_READY", tenant, d);
            });
            log.info("Tenant export {} of {} ready: {} tables, {} rows, {} documents, {} bytes", r.id(), t.slug(),
                    w.tableCount(), w.totalRows(), w.documentCount(), size);
            notifyReady(tenant, r.id(), expires, t.purgeDueAt());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            delete(zipFile);
            delete(encFile);
        }
    }

    /** The clear values of one page from the table's contributors, each called in the tenant's context. */
    private Map<UUID, Map<String, Object>> contributed(UUID tenant, List<TenantExportContributor> mine, List<UUID> ids) {
        if (mine.isEmpty() || ids.isEmpty()) {
            return Map.of();
        }
        List<UUID> rowIds = ids.stream().filter(java.util.Objects::nonNull).toList();
        Map<UUID, Map<String, Object>> all = new java.util.HashMap<>();
        for (TenantExportContributor c : mine) {
            try {
                ExportRowMerger.add(all, TenantContext.callWith(
                        new TenantContext(tenant, null, "tenant-export", "tenant-export", null),
                        () -> c.values(tenant, rowIds)));
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException("Export contributor of " + c.table() + " failed", e);
            }
        }
        return all;
    }

    private void notifyReady(UUID tenant, UUID exportId, Instant expires, Instant purgeDueAt) {
        TenantNotices n = notices.getIfAvailable();
        if (n == null) {
            return;
        }
        try {
            TenantContext.callWith(new TenantContext(tenant, null, "lifecycle", exportId.toString(), null), () ->
                    n.notify(new TenantNotices.Notice(TenantNotices.TENANT_EXPORT_READY,
                            vn.yourhrm.saas.api.SaasPermissions.TENANT_EXPORT,
                            Map.of("expiresAt", expires.toString(), "purgeDueAt",
                                    purgeDueAt == null ? "-" : purgeDueAt.toString()), "saas.tenant_export", exportId,
                            "/saas/offboarding", "tenant-export:" + exportId)));
        } catch (Exception e) {
            log.warn("Could not notify tenant {} that export {} is ready: {}", tenant, exportId,
                    e.getClass().getSimpleName());
        }
    }

    /** READY exports past their window: EXPIRED, file and passphrase deleted. Returns how many. */
    public int expire() {
        List<String[]> expired = platform("tenant-export-expiry", () -> platformTx.execute(st -> {
            List<String[]> rows = store.expireExports();
            rows.forEach(x -> platformAudit.record("TENANT_EXPORT_EXPIRED", UUID.fromString(x[0]),
                    Map.of("objectKey", String.valueOf(x[1]))));
            return rows;
        }));
        ObjectStorage s = storage.getIfAvailable();
        for (String[] x : expired) {
            if (s != null && x[1] != null) {
                UUID tenant = UUID.fromString(x[0]);
                String prefix = x[1].substring(0, x[1].lastIndexOf('/') + 1);
                s.deletePrefix(tenant, prefix);
            }
        }
        return expired.size();
    }

    private static String clean(String reason) {
        return reason == null || reason.isBlank() ? null : reason.strip();
    }

    private static <T> T platform(String purpose, Callable<T> op) {
        try {
            return PlatformContext.isBound() ? op.call() : PlatformContext.call(purpose, op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void delete(Path p) {
        if (p != null) {
            try {
                Files.deleteIfExists(p);
            } catch (IOException ignored) {
                // temporary file
            }
        }
    }
}
