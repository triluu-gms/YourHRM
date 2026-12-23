package vn.yourhrm.core.internal.application;

import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.SecurityEvent;
import vn.yourhrm.core.api.AuditLog.SecurityEventType;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.storage.ObjectStorage;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Verification of the tenant audit chains with a report that flags every break (US-CORE-092, BR-CORE-092):
 * <ul>
 *   <li>the hash chain of the sealed events ({@code audit.chain_breaks}: GAP = deleted rows, LINK = a row removed,
 *       inserted or re-hashed, CONTENT = an edited row), continuing after each break;</li>
 *   <li>every daily anchor against the chain row it names (MISSING_ROW, HASH_MISMATCH);</li>
 *   <li>every anchor exported to WORM storage against its locked copy (WORM_MISSING, WORM_CONTENT): the check that
 *       still holds when someone rewrote the database and recomputed the chain.</li>
 * </ul>
 * After a retention purge (BR-CORE-094) the chain restarts after the purged prefix, from the boundary hash recorded
 * in {@code audit.retention_purge_log}; anchors inside the purged prefix are skipped.
 *
 * <p>Each run writes {@code audit.chain_verification}. The scheduled job ({@link #verifyAll}) runs on the sealer
 * connection for every tenant. CORE-P2-25: incremental every day (from the last intact report) and FULL on the day of
 * the week in {@code yhrm.audit.verify.full-day} (default SUNDAY; {@code ALL} = full every day). An old row edited
 * since the last intact report is therefore found on the next full day at the latest. A run that finds anything records the security event
 * {@code AUDIT_CHAIN_BROKEN} and notifies the holders of {@code core.audit.view}. The manual check
 * ({@code POST /audit/chain/verify}) runs the same code in the caller's transaction.
 */
@Component
public class AuditChainVerifier {

    private static final Logger log = LoggerFactory.getLogger(AuditChainVerifier.class);

    public static final String SCHEDULED = "SCHEDULED";
    public static final String MANUAL = "MANUAL";
    public static final String FULL = "FULL";
    public static final String INCREMENTAL = "INCREMENTAL";

    public record Break(long seq, String kind, long toSeq) {
    }

    public record AnchorIssue(LocalDate date, long lastSeq, String reason) {
    }

    /** What to verify; {@code fromSeq}/{@code toSeq} null = by mode. */
    public record Request(String trigger, String mode, Long fromSeq, Long toSeq, UUID requestedBy) {
    }

    public record Report(UUID id, UUID tenantId, String trigger, String mode, Instant startedAt, Instant finishedAt,
            long fromSeq, long toSeq, long lastSealedSeq, long unsealedCount, Instant oldestUnsealedAt,
            List<Break> breaks, int anchorsChecked, List<AnchorIssue> anchorMismatches, int wormChecked,
            List<AnchorIssue> wormMismatches, boolean intact, Long purgedThroughSeq) {
    }

    private record Boundary(long seq, byte[] hash) {
    }

    private final ObjectProvider<ObjectStorage> storage;
    private final CoreJson json;
    private final AuditLog auditLog;
    private final Notifications notifications;
    private final TransactionTemplate tx;
    private final String fullDay;

    public AuditChainVerifier(ObjectProvider<ObjectStorage> storage, CoreJson json, AuditLog auditLog,
            Notifications notifications, PlatformTransactionManager txManager,
            @Value("${yhrm.audit.verify.full-day:SUNDAY}") String fullDay) {
        this.storage = storage;
        this.json = json;
        this.auditLog = auditLog;
        this.notifications = notifications;
        this.tx = new TransactionTemplate(txManager);
        this.fullDay = fullDay;
        scheduledMode(fullDay, LocalDate.now()); // fail at start-up on a misspelt day
    }

    /** CORE-P2-25: FULL on {@code fullDay} (a day of the week, or ALL = every day), otherwise INCREMENTAL. */
    static String scheduledMode(String fullDay, LocalDate today) {
        String day = fullDay == null || fullDay.isBlank() ? "SUNDAY" : fullDay.trim().toUpperCase(java.util.Locale.ROOT);
        return "ALL".equals(day) || today.getDayOfWeek() == DayOfWeek.valueOf(day) ? FULL : INCREMENTAL;
    }

    /** The scheduled job: every tenant with a chain. Returns the reports (one per tenant). */
    public List<Report> verifyAll(JdbcTemplate sealer, LocalDate today) {
        String mode = scheduledMode(fullDay, today);
        List<UUID> tenants = sealer.queryForList("select tenant_id from audit.chain_head order by tenant_id",
                UUID.class);
        List<Report> out = new ArrayList<>();
        for (UUID t : tenants) {
            try {
                Report r = verify(sealer, t, new Request(SCHEDULED, mode, null, null, null));
                out.add(r);
                if (!r.intact()) {
                    alert(r);
                }
            } catch (RuntimeException e) {
                log.error("Audit chain verification of tenant {} failed; retried on the next run", t, e);
            }
        }
        return out;
    }

    /**
     * Verifies one tenant's chain with {@code db} (the sealer connection, or a template on the application data source
     * inside the caller's tenant transaction) and stores the report.
     */
    public Report verify(JdbcTemplate db, UUID tenant, Request req) {
        Instant started = Instant.now();
        long last = db.queryForObject(
                "select coalesce(max(chain_seq), 0) from audit.audit_event where tenant_id = ? and chain_seq is not null",
                Long.class, tenant);
        Boundary boundary = db.query("""
                select max_seq, boundary_hash from audit.retention_purge_log
                 where tenant_id = ? and max_seq is not null order by max_seq desc limit 1""",
                (rs, n) -> new Boundary(rs.getLong(1), rs.getBytes(2)), tenant).stream().findFirst().orElse(null);
        long floor = boundary == null ? 1 : boundary.seq() + 1;

        String mode = req.mode() == null ? FULL : req.mode();
        long from;
        if (req.fromSeq() != null) {
            from = Math.max(req.fromSeq(), floor);
        } else if (INCREMENTAL.equals(mode)) {
            Long lastIntact = db.query("""
                    select to_seq from audit.chain_verification
                     where tenant_id = ? and intact and mode in ('FULL', 'INCREMENTAL') and trigger_type = 'SCHEDULED'
                     order by started_at desc limit 1""", (rs, n) -> rs.getLong(1), tenant)
                    .stream().findFirst().orElse(null);
            from = lastIntact == null ? floor : Math.max(lastIntact + 1, floor);
            if (lastIntact == null) {
                mode = FULL;
            }
        } else {
            from = floor;
        }
        long to = req.toSeq() == null ? last : Math.min(req.toSeq(), last);

        List<Break> breaks = new ArrayList<>();
        if (last > 0 && from <= to) {
            byte[] prev = boundary != null && from == boundary.seq() + 1 ? boundary.hash() : null;
            breaks.addAll(db.query("select seq, kind, to_seq from audit.chain_breaks(?, ?, ?, cast(? as bytea))",
                    (rs, n) -> new Break(rs.getLong(1), rs.getString(2), rs.getLong(3)), tenant, from, to, prev));
        }

        // anchors (all of them: one row per day) and their WORM copies
        record Anchor(LocalDate day, long lastSeq, byte[] head, byte[] rowHash, String uri, String sha) {
        }
        List<Anchor> anchors = db.query("""
                select a.anchor_date, a.last_seq, a.head_hash, e.row_hash, a.exported_uri, a.exported_sha256
                  from audit.chain_anchor a
                  left join audit.audit_event e on e.tenant_id = a.tenant_id and e.chain_seq = a.last_seq
                 where a.tenant_id = ? and a.last_seq >= ?
                 order by a.anchor_date""",
                (rs, n) -> new Anchor(rs.getObject(1, LocalDate.class), rs.getLong(2), rs.getBytes(3), rs.getBytes(4),
                        rs.getString(5), rs.getString(6)), tenant, floor);
        List<AnchorIssue> anchorIssues = new ArrayList<>();
        List<AnchorIssue> wormIssues = new ArrayList<>();
        int wormChecked = 0;
        ObjectStorage store = storage.getIfAvailable();
        for (Anchor a : anchors) {
            if (a.rowHash() == null) {
                anchorIssues.add(new AnchorIssue(a.day(), a.lastSeq(), "MISSING_ROW"));
            } else if (!Arrays.equals(a.rowHash(), a.head())) {
                anchorIssues.add(new AnchorIssue(a.day(), a.lastSeq(), "HASH_MISMATCH"));
            }
            if (a.uri() != null && a.uri().startsWith("worm:") && store != null) {
                wormChecked++;
                String reason = wormCheck(store, tenant, a.day(), a.lastSeq(), a.head(), a.uri().substring(5), a.sha());
                if (reason != null) {
                    wormIssues.add(new AnchorIssue(a.day(), a.lastSeq(), reason));
                }
            }
        }

        record Unsealed(long count, Instant oldest) {
        }
        Unsealed unsealed = db.queryForObject("""
                select count(*), min(occurred_at) from audit.audit_event where tenant_id = ? and sealed_at is null""",
                (rs, n) -> new Unsealed(rs.getLong(1), rs.getObject(2) == null ? null
                        : rs.getObject(2, OffsetDateTime.class).toInstant()), tenant);
        boolean intact = breaks.isEmpty() && anchorIssues.isEmpty() && wormIssues.isEmpty();
        Instant finished = Instant.now();
        UUID id = vn.yourhrm.shared.common.id.Ids.newId();
        db.update("""
                insert into audit.chain_verification (tenant_id, id, trigger_type, mode, started_at, finished_at,
                       from_seq, to_seq, last_sealed_seq, unsealed_count, breaks, anchors_checked, anchor_mismatches,
                       worm_checked, worm_mismatches, intact, requested_by)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, cast(? as jsonb), ?, cast(? as jsonb), ?, ?)""",
                tenant, id, req.trigger(), mode, Timestamp.from(started), Timestamp.from(finished), from,
                Math.max(to, from - 1), last, unsealed.count(), json.write(breaks.stream().map(AuditChainVerifier::map)
                        .toList()), anchors.size(), json.write(anchorIssues.stream().map(AuditChainVerifier::map)
                        .toList()), wormChecked, json.write(wormIssues.stream().map(AuditChainVerifier::map).toList()),
                intact, req.requestedBy());
        return new Report(id, tenant, req.trigger(), mode, started, finished, from, Math.max(to, from - 1), last,
                unsealed.count(), unsealed.oldest(), List.copyOf(breaks), anchors.size(), List.copyOf(anchorIssues),
                wormChecked, List.copyOf(wormIssues), intact, boundary == null ? null : boundary.seq());
    }

    /** null when the WORM copy matches the anchor row, else the reason. */
    private static String wormCheck(ObjectStorage store, UUID tenant, LocalDate day, long lastSeq, byte[] head,
            String key, String sha) {
        byte[] stored;
        try {
            stored = store.get(tenant, key);
        } catch (RuntimeException e) {
            return "WORM_MISSING";
        }
        byte[] expected = AuditAnchorExporter.content(tenant, day, lastSeq, head);
        if (!Arrays.equals(stored, expected) || (sha != null && !sha.equals(AuditAnchorExporter.sha256(stored)))) {
            return "WORM_CONTENT";
        }
        return null;
    }

    private static Map<String, Object> map(Break b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("seq", b.seq());
        m.put("kind", b.kind());
        m.put("toSeq", b.toSeq());
        return m;
    }

    private static Map<String, Object> map(AnchorIssue a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("date", a.date().toString());
        m.put("lastSeq", a.lastSeq());
        m.put("reason", a.reason());
        return m;
    }

    /** Security event + notification of the auditors for a failed scheduled verification. */
    private void alert(Report r) {
        log.error("Audit chain of tenant {} is NOT intact: {} breaks, {} anchor and {} WORM mismatches (report {})",
                r.tenantId(), r.breaks().size(), r.anchorMismatches().size(), r.wormMismatches().size(), r.id());
        try {
            auditLog.recordSecurityEvent(new SecurityEvent(r.tenantId(), SecurityEventType.AUDIT_CHAIN_BROKEN, null,
                    null, null, null, null, Map.of("reportId", r.id().toString(),
                    "breaks", String.valueOf(r.breaks().size()),
                    "firstBreak", r.breaks().isEmpty() ? "" : String.valueOf(r.breaks().getFirst().seq()),
                    "anchorMismatches", String.valueOf(r.anchorMismatches().size()),
                    "wormMismatches", String.valueOf(r.wormMismatches().size()))));
            TenantContext.callWith(new TenantContext(r.tenantId(), null, "audit-verify", null, null),
                    () -> tx.execute(s -> notifications.send(new Notifications.SendRequest(
                            RecordsNotificationTemplates.AUDIT_CHAIN_BROKEN, "core",
                            new Notifications.Recipients(null, List.of(Notifications.Audience.permission(
                                    CorePermissions.AUDIT_VIEW, AuthorizationTarget.tenant()))),
                            Map.of("breakCount", r.breaks().size(),
                                    "anchorMismatchCount", r.anchorMismatches().size() + r.wormMismatches().size()),
                            "audit.chain_verification", r.id(), "/core/audit/verifications/" + r.id(),
                            "audit-chain-broken:" + r.id(), null))));
        } catch (Exception e) {
            log.error("Alerting the auditors of tenant {} about the broken chain failed", r.tenantId(), e);
        }
    }

    static String hex(byte[] b) {
        return b == null ? null : HexFormat.of().formatHex(b);
    }
}
