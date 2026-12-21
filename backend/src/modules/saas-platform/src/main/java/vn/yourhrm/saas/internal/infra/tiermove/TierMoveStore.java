package vn.yourhrm.saas.internal.infra.tiermove;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.infra.PlatformDb;

/** {@code saas.cluster}, {@code saas.tier_move}, placements and the tenant's maintenance flag (BR-SAAS-022). */
@Component
public class TierMoveStore {

    public record Cluster(String id, String kind, String region, String status, Integer capacityEmployees,
            String description, long tenants, Instant createdAt) {
    }

    public record Placement(String clusterId, String tier, String state) {
    }

    public record TenantRow(UUID id, String slug, String state, String tier, String maintenanceMode,
            String identityRealm) {
    }

    public record Move(UUID id, UUID tenantId, boolean rehearsal, String fromCluster, String fromTier,
            String toCluster, String toTier, String status, Instant plannedStart, Duration maxDowntime, String reason,
            String runbookRef, Instant frozenAt, Instant copyStartedAt, Instant copyFinishedAt, Instant verifiedAt,
            Instant finishedAt, String sourceCounts, String targetCounts, String identityStep, String outcomeNote,
            Instant createdAt, UUID createdBy, UUID updatedBy) {
    }

    private static final String MOVE_COLUMNS = """
            id, tenant_id, rehearsal, from_cluster, from_tier, to_cluster, to_tier, status, planned_start,
            extract(epoch from max_downtime)::bigint, reason, runbook_ref, frozen_at, copy_started_at, copy_finished_at,
            verified_at, finished_at, source_counts::text, target_counts::text, identity_step, outcome_note, created_at,
            created_by, updated_by""";

    private final PlatformDb db;

    public TierMoveStore(PlatformDb db) {
        this.db = db;
    }

    // ---------------------------------------------------------------------------------------------- clusters

    public List<Cluster> clusters() {
        return db.jdbc().sql("""
                        select c.id, c.kind, c.region, c.status, c.capacity_employees, c.description,
                               (select count(*) from saas.tenant_placement p
                                 where p.cluster_id = c.id and p.state in ('PROVISIONING','ACTIVE','MOVING')),
                               c.created_at
                          from saas.cluster c order by c.id""")
                .query(TierMoveStore::cluster).list();
    }

    public Optional<Cluster> cluster(String id) {
        return clusters().stream().filter(c -> c.id().equals(id)).findFirst();
    }

    public boolean insertCluster(String id, String kind, Integer capacity, String description, UUID actor) {
        return db.jdbc().sql("""
                        insert into saas.cluster (id, kind, capacity_employees, description, created_by)
                        values (:id, :k, :c, :d, :a) on conflict (id) do nothing""")
                .param("id", id).param("k", kind).param("c", capacity).param("d", description).param("a", actor)
                .update() > 0;
    }

    public void setClusterStatus(String id, String status) {
        db.jdbc().sql("update saas.cluster set status = :s, updated_at = now() where id = :id")
                .param("s", status).param("id", id).update();
    }

    // ---------------------------------------------------------------------------------------------- tenant

    public Optional<TenantRow> tenant(UUID id) {
        return db.jdbc().sql("""
                        select id, slug, state, tier, maintenance_mode, identity_realm from saas.tenant where id = :id
                         for update""")
                .param("id", id)
                .query((rs, n) -> new TenantRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6)))
                .optional();
    }

    public Optional<Placement> currentPlacement(UUID tenant) {
        return db.jdbc().sql("""
                        select cluster_id, tier, state from saas.tenant_placement
                         where tenant_id = :t and state in ('PROVISIONING','ACTIVE','MOVING')""")
                .param("t", tenant)
                .query((rs, n) -> new Placement(rs.getString(1), rs.getString(2), rs.getString(3))).optional();
    }

    public void setPlacementState(UUID tenant, String state) {
        db.jdbc().sql("""
                        update saas.tenant_placement
                           set state = :s, retired_at = case when :s = 'RETIRED' then now() end
                         where tenant_id = :t and state in ('ACTIVE','MOVING')""")
                .param("s", state).param("t", tenant).update();
    }

    public void insertActivePlacement(UUID tenant, String cluster, String tier) {
        db.jdbc().sql("""
                        insert into saas.tenant_placement (tenant_id, cluster_id, tier, state)
                        values (:t, :c, :tier, 'ACTIVE')""")
                .param("t", tenant).param("c", cluster).param("tier", tier).update();
    }

    public void setMaintenance(UUID tenant, String mode) {
        db.jdbc().sql("update saas.tenant set maintenance_mode = :m where id = :id")
                .param("m", mode).param("id", tenant).update();
    }

    public void setTier(UUID tenant, String tier) {
        db.jdbc().sql("update saas.tenant set tier = :t where id = :id").param("t", tier).param("id", tenant).update();
    }

    // ---------------------------------------------------------------------------------------------- moves

    public UUID insertMove(UUID tenant, boolean rehearsal, String fromCluster, String fromTier, String toCluster,
            String toTier, Instant plannedStart, Duration maxDowntime, String reason, String runbookRef,
            UUID actor) {
        return db.jdbc().sql("""
                        insert into saas.tier_move (tenant_id, rehearsal, from_cluster, from_tier, to_cluster, to_tier,
                               planned_start, max_downtime, reason, runbook_ref, created_by)
                        values (:t, :r, :fc, :ft, :tc, :tt, :ps, cast(:md as bigint) * interval '1 second', :reason, :rb, :a)
                        returning id""")
                .param("t", tenant).param("r", rehearsal).param("fc", fromCluster).param("ft", fromTier)
                .param("tc", toCluster).param("tt", toTier).param("ps", Timestamp.from(plannedStart))
                .param("md", maxDowntime.toSeconds()).param("reason", reason)
                .param("rb", runbookRef).param("a", actor)
                .query(UUID.class).single();
    }

    public Optional<Move> move(UUID id) {
        return db.jdbc().sql("select " + MOVE_COLUMNS + " from saas.tier_move where id = :id for update")
                .param("id", id).query(TierMoveStore::move).optional();
    }

    public List<Move> moves(UUID tenant, Integer limit) {
        return db.jdbc().sql("select " + MOVE_COLUMNS + " from saas.tier_move"
                        + " where (cast(:t as uuid) is null or tenant_id = :t) order by created_at desc limit :l")
                .param("t", tenant).param("l", limit == null ? 100 : Math.min(limit, 500))
                .query(TierMoveStore::move).list();
    }

    /** The latest DONE rehearsal of the tenant to that cluster since {@code since}. */
    public Optional<Move> rehearsal(UUID tenant, String toCluster, Instant since) {
        return db.jdbc().sql("select " + MOVE_COLUMNS + """
                         from saas.tier_move
                        where tenant_id = :t and to_cluster = :c and rehearsal and status = 'DONE'
                          and finished_at >= :since
                        order by finished_at desc limit 1""")
                .param("t", tenant).param("c", toCluster).param("since", Timestamp.from(since))
                .query(TierMoveStore::move).optional();
    }

    public void frozen(UUID id, UUID actor) {
        db.jdbc().sql("update saas.tier_move set status = 'FROZEN', frozen_at = now(), updated_by = :a where id = :id")
                .param("id", id).param("a", actor).update();
    }

    public void verified(UUID id, Instant copyStarted, Instant copyFinished, String source, String target,
            UUID actor) {
        db.jdbc().sql("""
                        update saas.tier_move set status = 'VERIFIED', verified_at = now(), copy_started_at = :cs,
                               copy_finished_at = :cf, source_counts = cast(:s as jsonb),
                               target_counts = cast(:tg as jsonb), updated_by = :a
                         where id = :id""")
                .param("id", id).param("cs", Timestamp.from(copyStarted)).param("cf", Timestamp.from(copyFinished))
                .param("s", source).param("tg", target).param("a", actor).update();
    }

    public void done(UUID id, String identityStep, UUID actor) {
        db.jdbc().sql("""
                        update saas.tier_move set status = 'DONE', finished_at = now(), identity_step = :i,
                               updated_by = :a where id = :id""")
                .param("id", id).param("i", identityStep).param("a", actor).update();
    }

    public void closed(UUID id, String status, String note, UUID actor) {
        db.jdbc().sql("""
                        update saas.tier_move set status = :s, finished_at = now(), outcome_note = :n,
                               updated_by = :a where id = :id""")
                .param("id", id).param("s", status).param("n", note).param("a", actor).update();
    }

    private static Cluster cluster(ResultSet rs, int n) throws SQLException {
        return new Cluster(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                (Integer) rs.getObject(5), rs.getString(6), rs.getLong(7), rs.getTimestamp(8).toInstant());
    }

    private static Move move(ResultSet rs, int n) throws SQLException {
        return new Move(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getBoolean(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), ts(rs, 9),
                Duration.ofSeconds(rs.getLong(10)), rs.getString(11), rs.getString(12), ts(rs, 13), ts(rs, 14),
                ts(rs, 15), ts(rs, 16), ts(rs, 17), rs.getString(18), rs.getString(19), rs.getString(20),
                rs.getString(21), ts(rs, 22), rs.getObject(23, UUID.class), rs.getObject(24, UUID.class));
    }

    private static Instant ts(ResultSet rs, int i) throws SQLException {
        Timestamp t = rs.getTimestamp(i);
        return t == null ? null : t.toInstant();
    }
}
