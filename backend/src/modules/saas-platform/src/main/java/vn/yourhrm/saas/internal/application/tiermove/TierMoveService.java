package vn.yourhrm.saas.internal.application.tiermove;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.application.tenant.SaasTenantStates;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.tiermove.TierMoveStore;
import vn.yourhrm.saas.internal.infra.tiermove.TierMoveStore.Cluster;
import vn.yourhrm.saas.internal.infra.tiermove.TierMoveStore.Move;
import vn.yourhrm.saas.internal.infra.tiermove.TierMoveStore.Placement;
import vn.yourhrm.saas.internal.infra.tiermove.TierMoveStore.TenantRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * Dedicated tier and tier moves (BR-SAAS-022, ADR-0036): the cluster registry and the operator procedure that moves a
 * tenant between clusters (pool → pool, pool → dedicated, dedicated → pool) within a downtime window of at most 4 h.
 * <ol>
 *   <li>Plan: target cluster ACTIVE, a DEDICATED cluster empty, the tier follows the cluster's kind, start outside
 *       the 25th–5th payroll window (VN time). A real move needs a DONE rehearsal of the same tenant and cluster
 *       within 30 days whose copy fitted the window ({@code tier-move-not-rehearsed}): the procedure is tested before
 *       it touches a customer.</li>
 *   <li>Freeze (real move): the tenant turns read-only ({@code saas.tenant.maintenance_mode}), its placement MOVING;
 *       the downtime clock starts.</li>
 *   <li>Copy (runbook, outside the application: tenant export / import or logical replication filtered on
 *       {@code tenant_id}), then Verify: the operator posts {@code saas.tenant_row_counts} of the source and the target;
 *       every table must match ({@code tier-move-counts-differ} lists the differences).</li>
 *   <li>Switch (real move): placement RETIRED → new ACTIVE placement, {@code saas.tenant.tier} updated, writes
 *       reopened; a move to / from DEDICATED states how the identity realm was handled. A rehearsal ends DONE without
 *       touching the tenant.</li>
 *   <li>Roll back (any time before DONE): writes reopened, placement ACTIVE on the source again.</li>
 * </ol>
 * Every step is a platform audit event; a downtime over the window is recorded ({@code TIER_MOVE_DOWNTIME_EXCEEDED}).
 * The application itself does not route connections by placement yet: each cluster runs its own deployment of the
 * same release (one code base, one release cycle), so the switch is what the routing layer and the runbook follow.
 */
@Service
public class TierMoveService {

    private static final Logger log = LoggerFactory.getLogger(TierMoveService.class);
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Duration WINDOW = Duration.ofHours(4);
    private static final Duration REHEARSAL_VALIDITY = Duration.ofDays(30);
    private static final Pattern CLUSTER_ID = Pattern.compile("^[a-z0-9][a-z0-9-]{1,62}$");

    public record ClusterRequest(String id, String kind, Integer capacityEmployees, String description) {
    }

    public record ClusterStatusRequest(String status) {
    }

    public record PlanRequest(String toCluster, Instant plannedStart, Boolean rehearsal, Integer maxDowntimeMinutes,
            String reason, String runbookRef) {
    }

    /** @param sourceCounts / targetCounts {@code saas.tenant_row_counts} of each side */
    public record VerifyRequest(Instant copyStartedAt, Instant copyFinishedAt, Map<String, Long> sourceCounts,
            Map<String, Long> targetCounts) {
    }

    public record SwitchRequest(String identityStep) {
    }

    public record CloseRequest(String note) {
    }

    /** @param downtimeMinutes frozen → finished (real move) or copy duration (rehearsal), null while running */
    public record MoveView(UUID id, UUID tenantId, boolean rehearsal, String fromCluster, String fromTier,
            String toCluster, String toTier, String status, Instant plannedStart, long maxDowntimeMinutes,
            String reason, String runbookRef, Instant frozenAt, Instant copyStartedAt, Instant copyFinishedAt,
            Instant verifiedAt, Instant finishedAt, Long downtimeMinutes, boolean withinWindow,
            Map<String, Long> sourceCounts, Map<String, Long> targetCounts, String identityStep, String outcomeNote,
            Instant createdAt, UUID createdBy) {
    }

    /** One table whose counts differ. */
    public record CountDiff(String table, Long source, Long target) {
    }

    private final TierMoveStore store;
    private final PlatformAudit audit;
    private final JsonMapper json;
    private final SaasTenantStates states;

    public TierMoveService(TierMoveStore store, PlatformAudit audit, JsonMapper json, SaasTenantStates states) {
        this.store = store;
        this.audit = audit;
        this.json = json;
        this.states = states;
    }

    // ---------------------------------------------------------------------------------------------- clusters

    @PlatformTransactional(readOnly = true)
    public List<Cluster> clusters() {
        return store.clusters();
    }

    @PlatformTransactional
    public Cluster registerCluster(ClusterRequest r) {
        String id = r == null || r.id() == null ? "" : r.id().strip();
        if (!CLUSTER_ID.matcher(id).matches()) {
            throw ApiException.unprocessable("invalid-cluster-id", "A cluster id is lower-case letters, digits, -");
        }
        String kind = r.kind() == null ? "" : r.kind().strip();
        if (!List.of("POOL", "DEDICATED").contains(kind)) {
            throw ApiException.unprocessable("invalid-cluster-kind", "kind is POOL or DEDICATED");
        }
        if (r.capacityEmployees() != null && r.capacityEmployees() <= 0) {
            throw ApiException.unprocessable("invalid-cluster-capacity", "capacity is a positive number");
        }
        if (!store.insertCluster(id, kind, r.capacityEmployees(), text(r.description(), 500), operator())) {
            throw ApiException.conflict("cluster-exists", "A cluster with this id exists");
        }
        audit.record("CLUSTER_REGISTERED", null, Map.of("cluster", id, "kind", kind));
        return store.cluster(id).orElseThrow();
    }

    @PlatformTransactional
    public Cluster setClusterStatus(String id, ClusterStatusRequest r) {
        Cluster c = store.cluster(id).orElseThrow(() -> ApiException.notFound("cluster", id));
        String status = r == null || r.status() == null ? "" : r.status().strip();
        if (!List.of("ACTIVE", "DRAINING", "RETIRED").contains(status)) {
            throw ApiException.unprocessable("invalid-cluster-status", "status is ACTIVE, DRAINING or RETIRED");
        }
        if ("RETIRED".equals(status) && c.tenants() > 0) {
            throw ApiException.conflict("cluster-not-empty", "Move the cluster's tenants before retiring it");
        }
        store.setClusterStatus(id, status);
        audit.record("CLUSTER_STATUS", null, Map.of("cluster", id, "from", c.status(), "to", status));
        return store.cluster(id).orElseThrow();
    }

    // ---------------------------------------------------------------------------------------------- moves

    @PlatformTransactional(readOnly = true)
    public List<MoveView> moves(UUID tenantId, Integer limit) {
        return store.moves(tenantId, limit).stream().map(this::view).toList();
    }

    @PlatformTransactional
    public MoveView plan(UUID tenantId, PlanRequest r) {
        if (r == null || r.toCluster() == null || r.plannedStart() == null) {
            throw ApiException.unprocessable("tier-move-incomplete", "toCluster and plannedStart are required");
        }
        String reason = text(r.reason(), 500);
        if (reason == null || reason.length() < 3) {
            throw ApiException.unprocessable("tier-move-reason-required", "Say why the tenant moves");
        }
        boolean rehearsal = Boolean.TRUE.equals(r.rehearsal());
        Duration window = r.maxDowntimeMinutes() == null ? WINDOW : Duration.ofMinutes(r.maxDowntimeMinutes());
        if (window.isNegative() || window.isZero() || window.compareTo(WINDOW) > 0) {
            throw ApiException.unprocessable("tier-move-window", "The downtime window is 1 to 240 minutes");
        }
        TenantRow tenant = store.tenant(tenantId).orElseThrow(() -> ApiException.notFound("tenant", tenantId));
        if (!List.of("TRIAL", "ACTIVE", "SUSPENDED").contains(tenant.state())) {
            throw ApiException.conflict("tier-move-tenant-state", "Only a live tenant can move");
        }
        Placement from = store.currentPlacement(tenantId)
                .orElseThrow(() -> ApiException.conflict("tenant-not-placed", "The tenant has no current placement"));
        Cluster to = store.cluster(r.toCluster().strip())
                .orElseThrow(() -> ApiException.notFound("cluster", r.toCluster()));
        if (to.id().equals(from.clusterId())) {
            throw ApiException.unprocessable("tier-move-same-cluster", "The tenant is already on this cluster");
        }
        if (!"ACTIVE".equals(to.status())) {
            throw ApiException.conflict("cluster-not-active", "The target cluster takes no new tenants");
        }
        if ("DEDICATED".equals(to.kind()) && to.tenants() > 0) {
            throw ApiException.conflict("dedicated-cluster-not-empty", "A dedicated cluster holds one tenant only");
        }
        String toTier = "DEDICATED".equals(to.kind()) ? "DEDICATED" : "SHARED";
        int day = r.plannedStart().atZone(VN).getDayOfMonth();
        if (!rehearsal && (day >= 25 || day <= 5)) {
            throw ApiException.unprocessable("tier-move-payroll-window",
                    "Moves start between the 6th and the 24th (VN time): payroll runs from the 25th to the 5th");
        }
        if (!rehearsal) {
            Move tested = store.rehearsal(tenantId, to.id(), Instant.now().minus(REHEARSAL_VALIDITY))
                    .orElseThrow(() -> ApiException.conflict("tier-move-not-rehearsed",
                            "Rehearse this move (same tenant and cluster) within the last 30 days first"));
            Duration copy = Duration.between(tested.copyStartedAt(), tested.copyFinishedAt());
            if (copy.compareTo(window) > 0) {
                throw ApiException.unprocessable("tier-move-rehearsal-too-slow",
                        "The rehearsal's copy took " + copy.toMinutes() + " min, over the " + window.toMinutes()
                                + " min window", Map.of("copyMinutes", copy.toMinutes()));
            }
        }
        UUID id;
        try {
            id = store.insertMove(tenantId, rehearsal, from.clusterId(), from.tier(), to.id(), toTier,
                    r.plannedStart(), window, reason, text(r.runbookRef(), 500), operator());
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("tier-move-open", "The tenant has a move in progress");
        }
        audit.record("TIER_MOVE_PLANNED", tenantId, detail(id, rehearsal, from.clusterId(), to.id()));
        return view(store.move(id).orElseThrow());
    }

    /** Real move: writes refused from now on (downtime starts). A rehearsal copies from a snapshot, no freeze. */
    @PlatformTransactional
    public MoveView freeze(UUID moveId) {
        Move m = open(moveId, "PLANNED");
        if (m.rehearsal()) {
            throw ApiException.conflict("tier-move-rehearsal-no-freeze", "A rehearsal never freezes the tenant");
        }
        store.tenant(m.tenantId()).orElseThrow();
        store.setMaintenance(m.tenantId(), "READ_ONLY");
        store.setPlacementState(m.tenantId(), "MOVING");
        store.frozen(moveId, operator());
        audit.record("TIER_MOVE_FROZEN", m.tenantId(), detail(m));
        evictAfterCommit(m.tenantId());
        return view(store.move(moveId).orElseThrow());
    }

    @PlatformTransactional
    public MoveView verify(UUID moveId, VerifyRequest r) {
        Move m = store.move(moveId).orElseThrow(() -> ApiException.notFound("tier move", moveId));
        String needed = m.rehearsal() ? "PLANNED" : "FROZEN";
        if (!needed.equals(m.status())) {
            throw ApiException.conflict("tier-move-wrong-step", "Verification follows " + needed + "; the move is "
                    + m.status());
        }
        if (r == null || r.copyStartedAt() == null || r.copyFinishedAt() == null
                || r.copyFinishedAt().isBefore(r.copyStartedAt())) {
            throw ApiException.unprocessable("tier-move-copy-times", "copyStartedAt <= copyFinishedAt are required");
        }
        if (!m.rehearsal() && r.copyStartedAt().isBefore(m.frozenAt())) {
            throw ApiException.unprocessable("tier-move-copy-before-freeze",
                    "The copy of a real move starts after the freeze (no write may be missed)");
        }
        Map<String, Long> source = r.sourceCounts() == null ? Map.of() : r.sourceCounts();
        Map<String, Long> target = r.targetCounts() == null ? Map.of() : r.targetCounts();
        if (source.isEmpty()) {
            throw ApiException.unprocessable("tier-move-no-counts", "Post saas.tenant_row_counts of both sides");
        }
        List<CountDiff> diffs = diffs(source, target);
        if (!diffs.isEmpty()) {
            throw ApiException.unprocessable("tier-move-counts-differ",
                    diffs.size() + " table(s) differ between the source and the target",
                    Map.of("differences", diffs));
        }
        store.verified(moveId, r.copyStartedAt(), r.copyFinishedAt(), json.writeValueAsString(new TreeMap<>(source)),
                json.writeValueAsString(new TreeMap<>(target)), operator());
        Map<String, Object> d = new LinkedHashMap<>(detail(m));
        d.put("tables", source.size());
        d.put("copyMinutes", Duration.between(r.copyStartedAt(), r.copyFinishedAt()).toMinutes());
        audit.record("TIER_MOVE_VERIFIED", m.tenantId(), d);
        return view(store.move(moveId).orElseThrow());
    }

    @PlatformTransactional
    public MoveView switchOver(UUID moveId, SwitchRequest r) {
        Move m = open(moveId, "VERIFIED");
        String identity = text(r == null ? null : r.identityStep(), 500);
        if (m.rehearsal()) {
            store.done(moveId, identity, operator());
            audit.record("TIER_MOVE_REHEARSED", m.tenantId(), detail(m));
            return view(store.move(moveId).orElseThrow());
        }
        if (!m.fromTier().equals(m.toTier()) && identity == null) {
            throw ApiException.unprocessable("tier-move-identity-step",
                    "A move between SHARED and DEDICATED states how the identity realm was moved");
        }
        TenantRow tenant = store.tenant(m.tenantId()).orElseThrow();
        Cluster to = store.cluster(m.toCluster()).orElseThrow();
        if ("DEDICATED".equals(to.kind()) && to.tenants() > 0) {
            throw ApiException.conflict("dedicated-cluster-not-empty", "A dedicated cluster holds one tenant only");
        }
        store.setPlacementState(m.tenantId(), "RETIRED");
        store.insertActivePlacement(m.tenantId(), m.toCluster(), m.toTier());
        if (!m.toTier().equals(tenant.tier())) {
            store.setTier(m.tenantId(), m.toTier());
        }
        store.setMaintenance(m.tenantId(), null);
        store.done(moveId, identity, operator());
        Move done = store.move(moveId).orElseThrow();
        Duration downtime = Duration.between(done.frozenAt(), done.finishedAt());
        Map<String, Object> d = new LinkedHashMap<>(detail(m));
        d.put("downtimeMinutes", downtime.toMinutes());
        audit.record("TIER_MOVE_SWITCHED", m.tenantId(), d);
        if (downtime.compareTo(m.maxDowntime()) > 0) {
            log.warn("Tier move {} of tenant {} took {} min, over its {} min window", moveId, m.tenantId(),
                    downtime.toMinutes(), m.maxDowntime().toMinutes());
            audit.record("TIER_MOVE_DOWNTIME_EXCEEDED", m.tenantId(), d);
        }
        evictAfterCommit(m.tenantId());
        return view(done);
    }

    @PlatformTransactional
    public MoveView rollBack(UUID moveId, CloseRequest r) {
        Move m = store.move(moveId).orElseThrow(() -> ApiException.notFound("tier move", moveId));
        if (!List.of("PLANNED", "FROZEN", "VERIFIED").contains(m.status())) {
            throw ApiException.conflict("tier-move-closed", "The move is " + m.status());
        }
        String note = text(r == null ? null : r.note(), 500);
        if (note == null) {
            throw ApiException.unprocessable("tier-move-note-required", "Say why the move stops");
        }
        boolean frozen = m.frozenAt() != null;
        if (frozen) {
            store.tenant(m.tenantId()).orElseThrow();
            store.setPlacementState(m.tenantId(), "ACTIVE");
            store.setMaintenance(m.tenantId(), null);
            evictAfterCommit(m.tenantId());
        }
        String status = frozen ? "ROLLED_BACK" : "CANCELLED";
        store.closed(moveId, status, note, operator());
        Map<String, Object> d = new LinkedHashMap<>(detail(m));
        d.put("note", note);
        audit.record(frozen ? "TIER_MOVE_ROLLED_BACK" : "TIER_MOVE_CANCELLED", m.tenantId(), d);
        return view(store.move(moveId).orElseThrow());
    }

    // ---------------------------------------------------------------------------------------------- helpers

    static List<CountDiff> diffs(Map<String, Long> source, Map<String, Long> target) {
        TreeSet<String> tables = new TreeSet<>(source.keySet());
        tables.addAll(target.keySet());
        return tables.stream()
                .filter(t -> !java.util.Objects.equals(source.get(t), target.get(t)))
                .map(t -> new CountDiff(t, source.get(t), target.get(t)))
                .toList();
    }

    private Move open(UUID moveId, String status) {
        Move m = store.move(moveId).orElseThrow(() -> ApiException.notFound("tier move", moveId));
        if (!status.equals(m.status())) {
            throw ApiException.conflict("tier-move-wrong-step", "The move is " + m.status() + ", not " + status);
        }
        return m;
    }

    private MoveView view(Move m) {
        Long downtime = null;
        if (m.rehearsal() && m.copyStartedAt() != null && m.copyFinishedAt() != null) {
            downtime = Duration.between(m.copyStartedAt(), m.copyFinishedAt()).toMinutes();
        } else if (!m.rehearsal() && m.frozenAt() != null && m.finishedAt() != null) {
            downtime = Duration.between(m.frozenAt(), m.finishedAt()).toMinutes();
        }
        return new MoveView(m.id(), m.tenantId(), m.rehearsal(), m.fromCluster(), m.fromTier(), m.toCluster(),
                m.toTier(), m.status(), m.plannedStart(), m.maxDowntime().toMinutes(), m.reason(), m.runbookRef(),
                m.frozenAt(), m.copyStartedAt(), m.copyFinishedAt(), m.verifiedAt(), m.finishedAt(), downtime,
                downtime == null || downtime <= m.maxDowntime().toMinutes(), counts(m.sourceCounts()),
                counts(m.targetCounts()), m.identityStep(), m.outcomeNote(), m.createdAt(), m.createdBy());
    }

    private Map<String, Long> counts(String text) {
        return text == null ? null : json.readValue(text, new TypeReference<TreeMap<String, Long>>() {
        });
    }

    private static Map<String, Object> detail(UUID id, boolean rehearsal, String from, String to) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("move", id.toString());
        d.put("rehearsal", rehearsal);
        d.put("from", from);
        d.put("to", to);
        return d;
    }

    private static Map<String, Object> detail(Move m) {
        return detail(m.id(), m.rehearsal(), m.fromCluster(), m.toCluster());
    }

    /** The tenant-state cache of this instance follows at once; others within its TTL. */
    private void evictAfterCommit(UUID tenantId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    states.evict(tenantId);
                }
            });
        } else {
            states.evict(tenantId);
        }
    }

    private static String text(String s, int max) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.strip();
        if (t.length() > max) {
            throw ApiException.unprocessable("text-too-long", "At most " + max + " characters");
        }
        return t;
    }

    private static UUID operator() {
        return Optional.ofNullable(PlatformContext.operatorId())
                .orElseThrow(() -> new IllegalStateException("A tier move step needs an operator"));
    }
}
