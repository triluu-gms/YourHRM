package vn.yourhrm.core.internal.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Date;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.storage.ObjectStorage;

/**
 * Copies each tenant's daily audit chain anchor to WORM object storage (BR-CORE-092, ADR-0027 decision 4): the SaaS
 * {@link ObjectStorage} in object-lock mode (compliance retention, second VN data centre). Once copied, even someone
 * who can rewrite the database (and so recompute the whole hash chain) cannot change history unnoticed: the scheduled
 * verification ({@link AuditChainVerifier}) compares every anchor with its WORM copy.
 *
 * <p>Runs on the sealer connection (the only role that may write {@code audit.chain_anchor}). Idempotent: anchors
 * without {@code exported_uri} are exported, oldest first; storing the same bytes under a locked key again is a no-op,
 * so a crash between the upload and the update is repaired on the next run. When the store has no object lock (dev,
 * or the production adapter not yet built) nothing is exported and the anchors stay pending.
 *
 * <p>Object: {@code <tenant>/audit/anchors/<yyyy>/<yyyy-MM-dd>.json}, a canonical one-line JSON
 * ({@link #content}). Retention: anchor date + {@code yhrm.audit.anchor.worm-retention-years} (default 11, i.e. longer
 * than the longest audit floor of 10 years [verify-legal]).
 */
@Component
public class AuditAnchorExporter {

    private static final Logger log = LoggerFactory.getLogger(AuditAnchorExporter.class);
    /** Format tag in every exported anchor. */
    public static final String FORMAT = "yhrm.audit.anchor.v1";
    private static final int BATCH = 500;

    /** One exported anchor. */
    public record Exported(UUID tenantId, LocalDate anchorDate, String objectKey, String sha256, LocalDate retainUntil) {
    }

    private final ObjectProvider<ObjectStorage> storage;
    private final int retentionYears;
    private final AtomicBoolean warned = new AtomicBoolean();

    public AuditAnchorExporter(ObjectProvider<ObjectStorage> storage,
            @Value("${yhrm.audit.anchor.worm-retention-years:11}") int retentionYears) {
        this.storage = storage;
        this.retentionYears = retentionYears;
    }

    /** The object key of a tenant's anchor of {@code day}. */
    public static String objectKey(UUID tenant, LocalDate day) {
        return tenant + "/audit/anchors/" + day.getYear() + "/" + day + ".json";
    }

    /** The canonical exported content of an anchor (deterministic: the verification recomputes and compares it). */
    public static byte[] content(UUID tenant, LocalDate day, long lastSeq, byte[] headHash) {
        return ("{\"format\":\"" + FORMAT + "\",\"tenantId\":\"" + tenant + "\",\"anchorDate\":\"" + day
                + "\",\"lastSeq\":" + lastSeq + ",\"headHash\":\"" + HexFormat.of().formatHex(headHash) + "\"}")
                .getBytes(StandardCharsets.UTF_8);
    }

    /** Exports the pending anchors (all tenants); returns what was exported. */
    public List<Exported> exportPending(JdbcTemplate sealer) {
        ObjectStorage store = storage.getIfAvailable();
        if (store == null || !store.supportsObjectLock()) {
            if (warned.compareAndSet(false, true)) {
                log.warn("Object storage without object lock (WORM): audit anchors are not exported (BR-CORE-092)");
            }
            return List.of();
        }
        record Pending(UUID tenant, LocalDate day, long lastSeq, byte[] head) {
        }
        List<Pending> pending = sealer.query("""
                select tenant_id, anchor_date, last_seq, head_hash from audit.chain_anchor
                 where exported_uri is null order by anchor_date, tenant_id limit ?""",
                (rs, n) -> new Pending(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class), rs.getLong(3),
                        rs.getBytes(4)), BATCH);
        List<Exported> out = new java.util.ArrayList<>();
        for (Pending p : pending) {
            String key = objectKey(p.tenant(), p.day());
            byte[] bytes = content(p.tenant(), p.day(), p.lastSeq(), p.head());
            LocalDate retainUntil = p.day().plusYears(retentionYears);
            try {
                store.putLocked(p.tenant(), key, "application/json", bytes, retainUntil);
            } catch (RuntimeException e) {
                log.error("WORM export of the audit anchor {} of tenant {} failed; retried on the next run", p.day(),
                        p.tenant(), e);
                continue;
            }
            String sha = sha256(bytes);
            sealer.update("""
                    update audit.chain_anchor
                       set exported_uri = ?, exported_at = now(), exported_sha256 = ?, worm_retain_until = ?
                     where tenant_id = ? and anchor_date = ? and exported_uri is null""",
                    "worm:" + key, sha, Date.valueOf(retainUntil), p.tenant(), Date.valueOf(p.day()));
            out.add(new Exported(p.tenant(), p.day(), key, sha, retainUntil));
        }
        if (!out.isEmpty()) {
            log.info("Exported {} audit chain anchors to WORM storage", out.size());
        }
        return out;
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
