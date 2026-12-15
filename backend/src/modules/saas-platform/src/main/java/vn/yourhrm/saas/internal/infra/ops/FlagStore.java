package vn.yourhrm.saas.internal.infra.ops;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.domain.flag.FlagRules.Flag;
import vn.yourhrm.saas.internal.domain.flag.FlagRules.Target;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * Feature flags ({@code saas.feature_flag}, global) and operator tenant rules ({@code saas.feature_flag_target}):
 * the tenant side reads on {@link SaasDb} (its own rules under RLS), operators write on {@link PlatformDb}
 * (BR-SAAS-009).
 */
@Repository
public class FlagStore {

    /** A flag row with its bookkeeping. */
    public record FlagRow(Flag flag, String status, int version, Instant killedAt, UUID killedBy, Instant updatedAt,
            UUID updatedBy) {
    }

    /** A tenant rule with the tenant (operator view). */
    public record TargetRow(UUID tenantId, String flagKey, Target target, Instant updatedAt, UUID updatedBy) {
    }

    private static final String COLUMNS = """
            flag_key, module, description_vi, description_en, enabled_globally, rings, plans, effective_from, opt_in,
            rollout_percent, killed, kill_reason, status, version, killed_at, killed_by, updated_at, updated_by""";

    private final SaasDb saas;
    private final PlatformDb platform;

    public FlagStore(SaasDb saas, PlatformDb platform) {
        this.saas = saas;
        this.platform = platform;
    }

    // ---------------------------------------------------------------- tenant side (RLS)

    /** Every flag row (global table, readable by the app role). */
    public List<FlagRow> flagRows() {
        return saas.jdbc().sql("select " + COLUMNS + " from saas.feature_flag")
                .query(FlagStore::flagRow).list();
    }

    /** The bound tenant's operator rules: flag key → rule. */
    public Map<String, Target> targets() {
        return saas.jdbc().sql("select flag_key, enabled, user_groups, reason from saas.feature_flag_target")
                .query((rs, n) -> Map.entry(rs.getString(1), new Target(rs.getBoolean(2), set(rs.getArray(3)),
                        rs.getString(4))))
                .list().stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    /** Plan code of the bound tenant's running subscription, if any. */
    public Optional<String> planCode(LocalDate asOf) {
        return saas.jdbc().sql("""
                        select p.code
                          from saas.subscription s
                          join saas.plan_version pv on pv.id = s.plan_version_id
                          join saas.plan p on p.id = pv.plan_id
                         where s.status in ('TRIAL', 'ACTIVE', 'PAST_DUE')
                           and s.start_date <= :d and (s.end_date is null or s.end_date >= :d)
                         order by s.start_date desc, s.id desc limit 1""")
                .param("d", asOf).query(String.class).optional();
    }

    // ---------------------------------------------------------------- operator side

    public List<FlagRow> allFlags() {
        return platform.jdbc().sql("select " + COLUMNS + " from saas.feature_flag order by flag_key")
                .query(FlagStore::flagRow).list();
    }

    public Optional<FlagRow> flag(String key, boolean lock) {
        return platform.jdbc().sql("select " + COLUMNS + " from saas.feature_flag where flag_key = :k"
                        + (lock ? " for update" : ""))
                .param("k", key).query(FlagStore::flagRow).optional();
    }

    public void insert(Flag f, UUID operator) {
        platform.jdbc().sql("""
                        insert into saas.feature_flag (flag_key, module, description_vi, description_en,
                               enabled_globally, rings, plans, effective_from, opt_in, rollout_percent,
                               created_by, updated_by)
                        values (:k, :m, :vi, :en, :g, cast(:rings as text[]), cast(:plans as text[]), :from, :opt, :pct, :op, :op)""")
                .param("k", f.key()).param("m", f.module()).param("vi", f.descriptionVi())
                .param("en", f.descriptionEn()).param("g", f.enabledGlobally())
                .param("rings", f.rings().toArray(String[]::new)).param("plans", f.plans().toArray(String[]::new))
                .param("from", f.effectiveFrom()).param("opt", f.optIn()).param("pct", f.rolloutPercent())
                .param("op", operator).update();
    }

    /** Updates the rules (not the kill-switch) when {@code version} still matches; false = changed meanwhile. */
    public boolean update(Flag f, String status, int version, UUID operator) {
        return platform.jdbc().sql("""
                        update saas.feature_flag
                           set module = :m, description_vi = :vi, description_en = :en, enabled_globally = :g,
                               rings = cast(:rings as text[]), plans = cast(:plans as text[]), effective_from = :from, opt_in = :opt,
                               rollout_percent = :pct, status = :st, version = version + 1, updated_at = now(),
                               updated_by = :op
                         where flag_key = :k and version = :v""")
                .param("k", f.key()).param("m", f.module()).param("vi", f.descriptionVi())
                .param("en", f.descriptionEn()).param("g", f.enabledGlobally())
                .param("rings", f.rings().toArray(String[]::new)).param("plans", f.plans().toArray(String[]::new))
                .param("from", f.effectiveFrom()).param("opt", f.optIn()).param("pct", f.rolloutPercent())
                .param("st", status).param("v", version).param("op", operator).update() == 1;
    }

    /** Removes the operator row (back to the configured toggle, D-dev3-02); tenant rules are kept. */
    public void delete(String key) {
        platform.jdbc().sql("delete from saas.feature_flag where flag_key = :k").param("k", key).update();
    }

    public void kill(String key, boolean killed, String reason, UUID operator) {
        platform.jdbc().sql("""
                        update saas.feature_flag
                           set killed = :killed, kill_reason = case when :killed then :why end,
                               killed_at = case when :killed then now() end, killed_by = case when :killed then :op end,
                               version = version + 1, updated_at = now(), updated_by = :op
                         where flag_key = :k""")
                .param("k", key).param("killed", killed).param("why", reason).param("op", operator).update();
    }

    public List<TargetRow> targetsOf(String key) {
        return platform.jdbc().sql("""
                        select tenant_id, flag_key, enabled, user_groups, reason, updated_at, updated_by
                          from saas.feature_flag_target where flag_key = :k order by updated_at desc""")
                .param("k", key).query(FlagStore::targetRow).list();
    }

    public Map<String, Target> targetsOfTenant(UUID tenantId) {
        return platform.jdbc().sql("""
                        select tenant_id, flag_key, enabled, user_groups, reason, updated_at, updated_by
                          from saas.feature_flag_target where tenant_id = :t""")
                .param("t", tenantId).query(FlagStore::targetRow).list().stream()
                .collect(Collectors.toMap(TargetRow::flagKey, TargetRow::target));
    }

    public Optional<String> planCodeOf(UUID tenantId, LocalDate asOf) {
        return platform.jdbc().sql("""
                        select p.code
                          from saas.subscription s
                          join saas.plan_version pv on pv.id = s.plan_version_id
                          join saas.plan p on p.id = pv.plan_id
                         where s.tenant_id = :t and s.status in ('TRIAL', 'ACTIVE', 'PAST_DUE')
                           and s.start_date <= :d and (s.end_date is null or s.end_date >= :d)
                         order by s.start_date desc, s.id desc limit 1""")
                .param("t", tenantId).param("d", asOf).query(String.class).optional();
    }

    public void setTarget(UUID tenantId, String key, Target t, UUID operator) {
        platform.jdbc().sql("""
                        insert into saas.feature_flag_target (tenant_id, flag_key, enabled, user_groups, reason,
                                                               updated_by)
                        values (:t, :k, :on, cast(:groups as text[]), :why, :op)
                        on conflict (tenant_id, flag_key)
                        do update set enabled = excluded.enabled, user_groups = excluded.user_groups,
                                      reason = excluded.reason, updated_at = now(), updated_by = excluded.updated_by""")
                .param("t", tenantId).param("k", key).param("on", t.enabled())
                .param("groups", t.userGroups().toArray(String[]::new)).param("why", t.reason())
                .param("op", operator).update();
    }

    public boolean removeTarget(UUID tenantId, String key) {
        return platform.jdbc().sql("delete from saas.feature_flag_target where tenant_id = :t and flag_key = :k")
                .param("t", tenantId).param("k", key).update() > 0;
    }

    // ---------------------------------------------------------------- mapping

    private static FlagRow flagRow(ResultSet rs, int n) throws SQLException {
        Flag f = new Flag(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getBoolean(5),
                List.copyOf(set(rs.getArray(6))), List.copyOf(set(rs.getArray(7))),
                rs.getObject(8, LocalDate.class), rs.getBoolean(9), rs.getInt(10), rs.getBoolean(11),
                rs.getString(12), "DATABASE");
        return new FlagRow(f, rs.getString(13), rs.getInt(14),
                rs.getTimestamp(15) == null ? null : rs.getTimestamp(15).toInstant(), rs.getObject(16, UUID.class),
                rs.getTimestamp(17).toInstant(), rs.getObject(18, UUID.class));
    }

    private static TargetRow targetRow(ResultSet rs, int n) throws SQLException {
        return new TargetRow(rs.getObject(1, UUID.class), rs.getString(2),
                new Target(rs.getBoolean(3), set(rs.getArray(4)), rs.getString(5)),
                rs.getTimestamp(6).toInstant(), rs.getObject(7, UUID.class));
    }

    private static Set<String> set(Array a) throws SQLException {
        return a == null ? Set.of() : new LinkedHashSet<>(Arrays.asList((String[]) a.getArray()));
    }
}
