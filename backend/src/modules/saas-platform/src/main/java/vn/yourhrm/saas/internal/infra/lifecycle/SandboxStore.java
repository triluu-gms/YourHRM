package vn.yourhrm.saas.internal.infra.lifecycle;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@code saas.tenant_sandbox} (BR-SAAS-031): the tenant's own requests on the SaaS pool (RLS), the provisioning worker
 * and the operator view on the platform pool, and the copy through {@code saas.sandbox_copy_plan} /
 * {@code saas.copy_tenant_rows}.
 */
@Repository
public class SandboxStore {

    public record SandboxRow(UUID id, UUID tenantId, UUID sandboxTenantId, String sandboxSlug, String status,
            boolean maskPii, String reason, UUID requestedBy, UUID requestedByOperator, Instant requestedAt,
            Instant startedAt, Instant completedAt, Instant expiresAt, int attempts, String copied, String skipped,
            String error, String unmasked) {
    }

    public record PlanRow(String table, int level, boolean copyable, String skipReason) {
    }

    /** The source tenant as the sandbox copies it. */
    public record Source(UUID id, String slug, String name, String tier, String identityRealm, String locale,
            String timeZone, UUID ownerIdentityId, String clusterId) {
    }

    static final String COLS = """
            s.id, s.tenant_id, s.sandbox_tenant_id, t.slug, s.status, s.mask_pii, s.reason, s.requested_by,
            s.requested_by_operator, s.requested_at, s.started_at, s.completed_at, s.expires_at, s.attempts,
            s.copied::text, s.skipped::text, s.error, s.unmasked::text
              from saas.tenant_sandbox s left join saas.tenant t on t.id = s.sandbox_tenant_id
            """;

    private final SaasDb saas;
    private final PlatformDb platform;

    public SandboxStore(SaasDb saas, PlatformDb platform) {
        this.saas = saas;
        this.platform = platform;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    // ------------------------------------------------------------------------------------------ tenant side

    public List<SandboxRow> mine() {
        return saas.jdbc().sql("select s.id, s.tenant_id, s.sandbox_tenant_id, null, s.status, s.mask_pii, s.reason,"
                        + " s.requested_by, s.requested_by_operator, s.requested_at, s.started_at, s.completed_at,"
                        + " s.expires_at, s.attempts, s.copied::text, s.skipped::text, s.error, s.unmasked::text"
                        + " from saas.tenant_sandbox s where s.tenant_id = :t order by s.requested_at desc limit 50")
                .param("t", tenant()).query(SandboxStore::row).list();
    }

    public Optional<UUID> openOfMine() {
        return saas.jdbc().sql("""
                        select id from saas.tenant_sandbox
                         where tenant_id = :t and status in ('REQUESTED', 'PROVISIONING', 'READY')""")
                .param("t", tenant()).query(UUID.class).optional();
    }

    public UUID request(boolean mask, String reason, UUID user) {
        return saas.jdbc().sql("""
                        insert into saas.tenant_sandbox (tenant_id, mask_pii, reason, requested_by)
                        values (:t, :m, :r, :u) returning id""")
                .param("t", tenant()).param("m", mask).param("r", reason).param("u", user).query(UUID.class)
                .single();
    }

    /** The Keycloak identity of the bound tenant's owner. */
    public Optional<UUID> ownerIdentity() {
        return saas.jdbc().sql("select owner_identity_id from saas.tenant where id = :t").param("t", tenant())
                .query(UUID.class).optional();
    }

    /** The bound tenant's own row (true when it is a sandbox: a sandbox cannot request a sandbox). */
    public boolean iAmSandbox() {
        return Boolean.TRUE.equals(saas.jdbc().sql("select is_sandbox from saas.tenant where id = :t")
                .param("t", tenant()).query(Boolean.class).optional().orElse(false));
    }

    // ------------------------------------------------------------------------------------------ platform side

    public List<SandboxRow> all(UUID tenantId, Integer limit) {
        return platform.jdbc().sql("select " + COLS + " where (cast(:t as uuid) is null or s.tenant_id = :t)"
                        + " order by s.requested_at desc limit :n")
                .param("t", tenantId).param("n", limit == null ? 100 : limit).query(SandboxStore::row).list();
    }

    public Optional<SandboxRow> one(UUID tenantId, UUID id) {
        return platform.jdbc().sql("select " + COLS + " where s.tenant_id = :t and s.id = :id")
                .param("t", tenantId).param("id", id).query(SandboxStore::row).optional();
    }

    /** The next REQUESTED (or stale PROVISIONING) request, now PROVISIONING. */
    public Optional<SandboxRow> claim(Instant staleBefore, int maxAttempts) {
        Optional<UUID[]> k = platform.jdbc().sql("""
                        update saas.tenant_sandbox s set status = 'PROVISIONING', started_at = now(),
                               attempts = attempts + 1, version = version + 1
                         where (s.tenant_id, s.id) = (
                               select tenant_id, id from saas.tenant_sandbox
                                where (status = 'REQUESTED' or (status = 'PROVISIONING' and updated_at < :stale))
                                  and attempts < :max
                                order by requested_at limit 1 for update skip locked)
                        returning s.tenant_id, s.id""")
                .param("stale", Timestamp.from(staleBefore)).param("max", maxAttempts)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).optional();
        return k.flatMap(x -> one(x[0], x[1]));
    }

    public Optional<Source> source(UUID tenantId) {
        return platform.jdbc().sql("""
                        select t.id, t.slug, t.name, t.tier, t.identity_realm, t.default_locale, t.time_zone,
                               t.owner_identity_id,
                               (select p.cluster_id from saas.tenant_placement p where p.tenant_id = t.id
                                 and p.state in ('PROVISIONING', 'ACTIVE', 'MOVING')
                                 order by p.placed_at desc limit 1)
                          from saas.tenant t where t.id = :t""")
                .param("t", tenantId)
                .query((rs, n) -> new Source(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                        rs.getObject(8, UUID.class), rs.getString(9)))
                .optional();
    }

    /**
     * The sandbox's tenant row: ACTIVE but never activated (activated_at stays null: not a live customer), no
     * subscription (never billed), the shared identity realm (a realm name is unique to its DEDICATED tenant).
     */
    public void insertSandboxTenant(UUID id, String slug, Source s, String clusterId) {
        platform.jdbc().sql("""
                        insert into saas.tenant (id, slug, name, state, tier, identity_realm, default_locale, time_zone,
                               is_sandbox, source_tenant_id, owner_identity_id, state_changed_at)
                        values (:id, :slug, :name, 'ACTIVE', 'SHARED', :realm, :loc, :tz, true, :src, :owner, now())""")
                .param("id", id).param("slug", slug).param("name", s.name() + " (sandbox)")
                .param("realm", (String) null).param("loc", s.locale()).param("tz", s.timeZone())
                .param("src", s.id()).param("owner", s.ownerIdentityId()).update();
        if (clusterId != null) {
            platform.jdbc().sql("""
                            insert into saas.tenant_placement (tenant_id, cluster_id, tier, state)
                            values (:t, :c, 'SHARED', 'ACTIVE')""")
                    .param("t", id).param("c", clusterId).update();
        }
    }

    public void attach(UUID tenantId, UUID id, UUID sandboxTenantId) {
        platform.jdbc().sql("""
                        update saas.tenant_sandbox set sandbox_tenant_id = :s, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", sandboxTenantId).param("t", tenantId).param("id", id).update();
    }

    public List<PlanRow> plan() {
        return platform.jdbc().sql("select table_name, copy_level, copyable, skip_reason from saas.sandbox_copy_plan()")
                .query((rs, n) -> new PlanRow(rs.getString(1), rs.getInt(2), rs.getBoolean(3), rs.getString(4)))
                .list();
    }

    public long copy(UUID source, UUID target, String table, boolean mask) {
        return platform.jdbc().sql("select saas.copy_tenant_rows(:s, :t, :tb, :m)")
                .param("s", source).param("t", target).param("tb", table).param("m", mask).query(Long.class)
                .single();
    }

    /** D-dev2-18: personal-data columns a masked copy keeps as they are ({@code table.column} -> why). */
    public List<String[]> unmaskedColumns() {
        return platform.jdbc().sql("select table_name, column_name, why from saas.sandbox_unmasked_columns()")
                .query((rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)}).list();
    }

    public void ready(UUID tenantId, UUID id, String copied, String skipped, String unmasked, Instant expiresAt) {
        platform.jdbc().sql("""
                        update saas.tenant_sandbox set status = 'READY', completed_at = now(), copied = cast(:c as jsonb),
                               skipped = cast(:s as jsonb), unmasked = cast(:u as jsonb), expires_at = :exp,
                               error = null, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("c", copied).param("s", skipped).param("u", unmasked).param("exp", Timestamp.from(expiresAt))
                .param("t", tenantId).param("id", id).update();
    }

    public void failed(UUID tenantId, UUID id, String error, boolean last) {
        platform.jdbc().sql("""
                        update saas.tenant_sandbox set status = case when :last then 'FAILED' else 'REQUESTED' end,
                               error = :e, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("last", last).param("e", error).param("t", tenantId).param("id", id).update();
    }

    /**
     * D-dev2-20: a capability of the source as an OVERRIDE entitlement of the sandbox, from {@code from} until
     * {@code to} (exclusive, the sandbox's end). Saas pool, in the SANDBOX's tenant context: the row audit of
     * {@code saas.entitlement} is written as the system in the sandbox (the platform pool may write a tenant's audit
     * trail only for an operator).
     */
    public void insertOverride(String featureKey, boolean enabled, java.math.BigDecimal limit,
            java.time.LocalDate from, java.time.LocalDate to) {
        UUID sandboxTenantId = tenant();
        saas.jdbc().sql("""
                        insert into saas.entitlement (tenant_id, feature_key, is_enabled, limit_value, source, valid_from,
                               valid_to)
                        values (:t, :k, :on, :lim, 'OVERRIDE', :from, :to)""")
                .param("t", sandboxTenantId).param("k", featureKey).param("on", enabled).param("lim", limit)
                .param("from", from).param("to", to).update();
    }

    /** True when the bound (sandbox) tenant already has OVERRIDE entitlements (a retried copy). */
    public boolean hasOverrides() {
        return Boolean.TRUE.equals(saas.jdbc().sql(
                        "select exists (select 1 from saas.entitlement where tenant_id = :t and source = 'OVERRIDE')")
                .param("t", tenant()).query(Boolean.class).single());
    }

    /**
     * Ends the bound (sandbox) tenant's OVERRIDE entitlements tomorrow at the latest (the sandbox ended early); saas
     * pool, in the sandbox's tenant context.
     */
    public int endOverrides() {
        UUID sandboxTenantId = tenant();
        return saas.jdbc().sql("""
                        update saas.entitlement set valid_to = greatest(valid_from + 1, current_date + 1)
                         where tenant_id = :t and source = 'OVERRIDE'
                           and (valid_to is null or valid_to > greatest(valid_from + 1, current_date + 1))""")
                .param("t", sandboxTenantId).update();
    }

    /** READY sandboxes ending within {@code days} days whose reminder for that step was not sent yet. */
    public List<SandboxRow> toRemind(int days) {
        String col = days <= 1 ? "reminded_1d_at" : "reminded_7d_at";
        return platform.jdbc().sql("select " + COLS + " where s.status = 'READY' and s.expires_at > now()"
                        + " and s.expires_at <= now() + make_interval(days => :d) and s." + col + " is null")
                .param("d", days).query(SandboxStore::row).list();
    }

    public void reminded(UUID tenantId, UUID id, int days) {
        String col = days <= 1 ? "reminded_1d_at" : "reminded_7d_at";
        platform.jdbc().sql("update saas.tenant_sandbox set " + col + " = now(),"
                        + (days <= 1 ? " reminded_7d_at = coalesce(reminded_7d_at, now())," : "")
                        + " version = version + 1 where tenant_id = :t and id = :id")
                .param("t", tenantId).param("id", id).update();
    }

    /** READY sandboxes past their end (or the one an operator ends now). */
    public List<SandboxRow> due() {
        return platform.jdbc().sql("select " + COLS + " where s.status = 'READY' and s.expires_at <= now()")
                .query(SandboxStore::row).list();
    }

    public void expired(UUID tenantId, UUID id) {
        platform.jdbc().sql("""
                        update saas.tenant_sandbox set status = 'EXPIRED', expires_at = least(expires_at, now()),
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenantId).param("id", id).update();
    }

    static SandboxRow row(ResultSet rs, int n) throws SQLException {
        return new SandboxRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getString(4), rs.getString(5), rs.getBoolean(6), rs.getString(7), rs.getObject(8, UUID.class),
                rs.getObject(9, UUID.class), LifecycleStore.instant(rs, 10), LifecycleStore.instant(rs, 11),
                LifecycleStore.instant(rs, 12), LifecycleStore.instant(rs, 13), rs.getInt(14), rs.getString(15),
                rs.getString(16), rs.getString(17), rs.getString(18));
    }
}
