package vn.yourhrm.saas.internal.infra.tenant;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Tenants, their state history, placement, billing parties, provisioning runs and owner activations, written by the
 * operator back-office ({@code yhrm_platform}; platform tables and the {@code platform_all} policies).
 */
@Repository
public class TenantStore {

    public record TenantRow(UUID id, String slug, String name, String state, String suspensionMode, String tier,
            String defaultLocale, String timeZone, UUID ownerIdentityId, Instant activatedAt, Instant stateChangedAt,
            Instant createdAt, String identityRealm, Instant identityPurgedAt) {
    }

    public record Transition(UUID id, String fromState, String fromMode, String toState, String toMode, String reason,
            String actorType, UUID actorId, Instant occurredAt) {
    }

    public record BillingParty(UUID id, String buyerTaxCode, String buyerName, String buyerAddress,
            String einvoiceEmail, String einvoiceReceiver, boolean active, int version, List<UUID> legalEntityIds) {
    }

    public record Run(UUID tenantId, UUID id, String status, @JsonRawValue String request, @JsonRawValue String steps,
            String error,
            UUID startedBy, Instant startedAt, Instant finishedAt, Long durationMs) {
    }

    public record Activation(UUID tenantId, UUID id, UUID identityId, String email, String status, Instant expiresAt,
            Instant sentAt, UUID sentBy, Instant activatedAt) {
    }

    private final PlatformDb db;

    public TenantStore(PlatformDb db) {
        this.db = db;
    }

    // ------------------------------------------------------------------------------------------------ tenant

    private static final String TENANT_COLS = """
            id, slug, name, state, suspension_mode, tier, default_locale, time_zone, owner_identity_id, activated_at,
            state_changed_at, created_at, identity_realm, identity_purged_at""";

    private static TenantRow tenant(ResultSet rs, int n) throws SQLException {
        return new TenantRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getObject(9, UUID.class),
                instant(rs, 10), instant(rs, 11), instant(rs, 12), rs.getString(13), instant(rs, 14));
    }

    public Optional<TenantRow> tenant(UUID id) {
        return db.jdbc().sql("select " + TENANT_COLS + " from saas.tenant where id = :id").param("id", id)
                .query(TenantStore::tenant).optional();
    }

    public Optional<TenantRow> lockTenant(UUID id) {
        return db.jdbc().sql("select " + TENANT_COLS + " from saas.tenant where id = :id for update").param("id", id)
                .query(TenantStore::tenant).optional();
    }

    public List<TenantRow> tenants(String state, int limit) {
        return db.jdbc().sql("select " + TENANT_COLS + """
                         from saas.tenant where cast(:s as text) is null or state = :s
                        order by created_at desc limit :n""")
                .param("s", state).param("n", limit).query(TenantStore::tenant).list();
    }

    public boolean slugTaken(String slug) {
        return db.jdbc().sql("select exists (select 1 from saas.tenant where slug = :s)").param("s", slug)
                .query(Boolean.class).single();
    }

    /** {@code identityRealm}: the DEDICATED tenant's own Keycloak realm, null = the shared realm (SP-8 c). */
    public void insertTenant(UUID id, String slug, String name, String tier, String identityRealm, String locale,
            String timeZone, UUID by) {
        db.jdbc().sql("""
                        insert into saas.tenant (id, slug, name, state, tier, identity_realm, default_locale, time_zone,
                               created_by, updated_by, state_changed_at)
                        values (:id, :slug, :name, 'PROVISIONING', :tier, :realm, :loc, :tz, :by, :by, now())""")
                .param("id", id).param("slug", slug).param("name", name).param("tier", tier)
                .param("realm", identityRealm).param("loc", locale).param("tz", timeZone).param("by", by).update();
    }

    /** A DEDICATED tenant's own identity realm (SP-8 decision c). */
    public record DedicatedRealm(UUID tenantId, String slug, String state, String realm) {
    }

    /** The own realms of every tenant that may still sign in (not TERMINATED / PURGED), by slug. */
    public List<DedicatedRealm> dedicatedRealms() {
        return db.jdbc().sql("""
                        select id, slug, state, identity_realm from saas.tenant
                         where identity_realm is not null and state not in ('TERMINATED', 'PURGED')
                         order by slug""")
                .query((rs, n) -> new DedicatedRealm(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4)))
                .list();
    }

    /** Transaction-scoped advisory lock on {@code key}; false when another session holds it. */
    public boolean tryLock(String key) {
        return Boolean.TRUE.equals(db.jdbc().sql("select pg_try_advisory_xact_lock(hashtextextended(:k, 0))")
                .param("k", key).query(Boolean.class).single());
    }

    /** True when a tenant already holds the realm name (live or rolled back but not yet cleared). */
    public boolean identityRealmTaken(String realm) {
        return db.jdbc().sql("select exists (select 1 from saas.tenant where identity_realm = :r)").param("r", realm)
                .query(Boolean.class).single();
    }

    /** The purge deleted the tenant's own realm (the name stays in {@code identity_realm} for the certificate). */
    public void markIdentityPurged(UUID id) {
        db.jdbc().sql("update saas.tenant set identity_purged_at = now() where id = :id and identity_purged_at is null")
                .param("id", id).update();
    }

    /** Frees the realm name of a tenant whose provisioning was rolled back (its realm was deleted). */
    public void clearIdentityRealm(UUID id) {
        db.jdbc().sql("update saas.tenant set identity_realm = null where id = :id").param("id", id).update();
    }

    public void setState(UUID id, String state, String mode, UUID by) {
        db.jdbc().sql("""
                        update saas.tenant
                           set state = :s, suspension_mode = :m, state_changed_at = now(), updated_by = :by,
                               version = version + 1,
                               activated_at = case when :s in ('TRIAL', 'ACTIVE') then coalesce(activated_at, now())
                                                   else activated_at end,
                               terminated_at = case when :s = 'TERMINATED' then now() else terminated_at end
                         where id = :id""")
                .param("s", state).param("m", mode).param("by", by).param("id", id).update();
    }

    /** Frees the slug of a tenant whose provisioning was rolled back (the row stays, TERMINATED). */
    public void retireSlug(UUID id, String slug) {
        String base = slug.length() > 30 ? slug.substring(0, 30) : slug;
        db.jdbc().sql("update saas.tenant set slug = :s where id = :id")
                .param("s", base.replaceAll("-+$", "") + "-rb" + id.toString().substring(30)).param("id", id).update();
    }

    public void setOwner(UUID id, UUID ownerIdentityId) {
        db.jdbc().sql("update saas.tenant set owner_identity_id = :o where id = :id")
                .param("o", ownerIdentityId).param("id", id).update();
    }

    public UUID insertTransition(UUID tenantId, String fromState, String fromMode, String toState, String toMode,
            String reason, UUID operatorId) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.tenant_state_transition (tenant_id, id, from_state, from_mode, to_state,
                               to_mode, reason, actor_type, actor_id)
                        values (:t, :id, :fs, :fm, :ts, :tm, :r, :at, :a)""")
                .param("t", tenantId).param("id", id).param("fs", fromState).param("fm", fromMode)
                .param("ts", toState).param("tm", toMode).param("r", reason)
                .param("at", operatorId == null ? "SYSTEM" : "OPERATOR").param("a", operatorId).update();
        return id;
    }

    public List<Transition> transitions(UUID tenantId) {
        return db.jdbc().sql("""
                        select id, from_state, from_mode, to_state, to_mode, reason, actor_type, actor_id, occurred_at
                          from saas.tenant_state_transition where tenant_id = :t order by occurred_at, id""")
                .param("t", tenantId)
                .query((rs, n) -> new Transition(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7),
                        rs.getObject(8, UUID.class), instant(rs, 9)))
                .list();
    }

    public void insertPlacement(UUID tenantId, String clusterId, String tier) {
        db.jdbc().sql("""
                        insert into saas.tenant_placement (tenant_id, cluster_id, tier, state)
                        values (:t, :c, :tier, 'PROVISIONING')""")
                .param("t", tenantId).param("c", clusterId).param("tier", tier).update();
    }

    public void setPlacementState(UUID tenantId, String state) {
        db.jdbc().sql("""
                        update saas.tenant_placement
                           set state = :s, retired_at = case when :s = 'RETIRED' then now() end
                         where tenant_id = :t and state in ('PROVISIONING', 'ACTIVE', 'MOVING')""")
                .param("s", state).param("t", tenantId).update();
    }

    public void insertSettings(UUID tenantId, String locale, String timeZone, UUID by) {
        db.jdbc().sql("""
                        insert into saas.tenant_settings (tenant_id, default_locale, time_zone, created_by, updated_by)
                        values (:t, :l, :tz, :by, :by) on conflict (tenant_id) do nothing""")
                .param("t", tenantId).param("l", locale).param("tz", timeZone).param("by", by).update();
    }

    public void platformAudit(UUID operatorId, UUID tenantId, String action, String detailJson) {
        db.jdbc().sql("""
                        insert into saas.platform_audit_event (actor_type, actor_id, tenant_id, action, detail)
                        values (:at, :a, :t, :act, cast(:d as jsonb))""")
                .param("at", operatorId == null ? "SYSTEM" : "OPERATOR").param("a", operatorId).param("t", tenantId)
                .param("act", action).param("d", detailJson).update();
    }

    // ------------------------------------------------------------------------------------------------ billing party

    public List<BillingParty> billingParties(UUID tenantId) {
        List<BillingParty> parties = db.jdbc().sql("""
                        select id, buyer_tax_code, buyer_name, buyer_address, einvoice_email, einvoice_receiver,
                               is_active, version
                          from saas.billing_party where tenant_id = :t order by created_at""")
                .param("t", tenantId)
                .query((rs, n) -> new BillingParty(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getBoolean(7), rs.getInt(8), List.of()))
                .list();
        return parties.stream().map(p -> new BillingParty(p.id(), p.buyerTaxCode(), p.buyerName(), p.buyerAddress(),
                p.einvoiceEmail(), p.einvoiceReceiver(), p.active(), p.version(), db.jdbc().sql("""
                        select legal_entity_id from saas.billing_party_legal_entity
                         where tenant_id = :t and billing_party_id = :p order by legal_entity_id""")
                        .param("t", tenantId).param("p", p.id()).query(UUID.class).list())).toList();
    }

    public UUID insertBillingParty(UUID tenantId, BillingParty p, UUID by) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.billing_party (tenant_id, id, buyer_tax_code, buyer_name, buyer_address,
                               einvoice_email, einvoice_receiver, created_by, updated_by)
                        values (:t, :id, :tax, :name, :addr, :mail, :recv, :by, :by)""")
                .param("t", tenantId).param("id", id).param("tax", p.buyerTaxCode()).param("name", p.buyerName())
                .param("addr", p.buyerAddress()).param("mail", p.einvoiceEmail()).param("recv", p.einvoiceReceiver())
                .param("by", by).update();
        return id;
    }

    /** Optimistic update; returns false when the version moved on. */
    public boolean updateBillingParty(UUID tenantId, UUID id, BillingParty p, int expectedVersion, UUID by) {
        return db.jdbc().sql("""
                        update saas.billing_party
                           set buyer_tax_code = :tax, buyer_name = :name, buyer_address = :addr, einvoice_email = :mail,
                               einvoice_receiver = :recv, is_active = :act, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("tax", p.buyerTaxCode()).param("name", p.buyerName()).param("addr", p.buyerAddress())
                .param("mail", p.einvoiceEmail()).param("recv", p.einvoiceReceiver()).param("act", p.active())
                .param("by", by).param("t", tenantId).param("id", id).param("v", expectedVersion).update() == 1;
    }

    /** Re-points the legal entities of a party: they are billed to it from now on (moved from any other party). */
    public void linkLegalEntities(UUID tenantId, UUID partyId, List<UUID> legalEntityIds, UUID by) {
        db.jdbc().sql("delete from saas.billing_party_legal_entity where tenant_id = :t and billing_party_id = :p")
                .param("t", tenantId).param("p", partyId).update();
        for (UUID le : legalEntityIds) {
            db.jdbc().sql("delete from saas.billing_party_legal_entity where tenant_id = :t and legal_entity_id = :le")
                    .param("t", tenantId).param("le", le).update();
            db.jdbc().sql("""
                            insert into saas.billing_party_legal_entity (tenant_id, billing_party_id, legal_entity_id,
                                   created_by) values (:t, :p, :le, :by)""")
                    .param("t", tenantId).param("p", partyId).param("le", le).param("by", by).update();
        }
    }

    // ------------------------------------------------------------------------------------------------ runs

    private static Run run(ResultSet rs, int n) throws SQLException {
        return new Run(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getObject(7, UUID.class), instant(rs, 8), instant(rs, 9),
                (Long) rs.getObject(10));
    }

    private static final String RUN_COLS = """
            tenant_id, id, status, request::text, steps::text, error, started_by, started_at, finished_at,
            duration_ms""";

    public void insertRun(UUID tenantId, UUID id, String requestJson, UUID by) {
        db.jdbc().sql("""
                        insert into saas.provisioning_run (tenant_id, id, request, started_by)
                        values (:t, :id, cast(:r as jsonb), :by)""")
                .param("t", tenantId).param("id", id).param("r", requestJson).param("by", by).update();
    }

    public void updateRun(UUID tenantId, UUID id, String status, String stepsJson, String error, boolean finished) {
        db.jdbc().sql("""
                        update saas.provisioning_run
                           set status = :s, steps = cast(:steps as jsonb), error = :e,
                               finished_at = case when :f then now() end,
                               duration_ms = case when :f then
                                   (extract(epoch from (now() - started_at)) * 1000)::bigint end
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("steps", stepsJson).param("e", error).param("f", finished)
                .param("t", tenantId).param("id", id).update();
    }

    public Optional<Run> run(UUID id) {
        return db.jdbc().sql("select " + RUN_COLS + " from saas.provisioning_run where id = :id").param("id", id)
                .query(TenantStore::run).optional();
    }

    public List<Run> runs(UUID tenantId) {
        return db.jdbc().sql("select " + RUN_COLS + " from saas.provisioning_run where tenant_id = :t order by id")
                .param("t", tenantId).query(TenantStore::run).list();
    }

    // ------------------------------------------------------------------------------------------------ activation

    private static Activation activation(ResultSet rs, int n) throws SQLException {
        return new Activation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getString(4), rs.getString(5), instant(rs, 6), instant(rs, 7), rs.getObject(8, UUID.class),
                instant(rs, 9));
    }

    private static final String ACT_COLS =
            "tenant_id, id, identity_id, email, status, expires_at, sent_at, sent_by, activated_at";

    public List<Activation> activations(UUID tenantId) {
        return db.jdbc().sql("select " + ACT_COLS + " from saas.owner_activation where tenant_id = :t order by id")
                .param("t", tenantId).query(TenantStore::activation).list();
    }

    public Optional<Activation> pendingActivation(UUID tenantId, boolean forUpdate) {
        return db.jdbc().sql("select " + ACT_COLS
                        + " from saas.owner_activation where tenant_id = :t and status = 'PENDING'"
                        + (forUpdate ? " for update" : ""))
                .param("t", tenantId).query(TenantStore::activation).optional();
    }

    public UUID insertActivation(UUID tenantId, UUID identityId, String email, Instant expiresAt, UUID by) {
        db.jdbc().sql("update saas.owner_activation set status = 'SUPERSEDED' where tenant_id = :t and status = 'PENDING'")
                .param("t", tenantId).update();
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.owner_activation (tenant_id, id, identity_id, email, expires_at, sent_by)
                        values (:t, :id, :i, :e, :x, :by)""")
                .param("t", tenantId).param("id", id).param("i", identityId).param("e", email)
                .param("x", Timestamp.from(expiresAt)).param("by", by).update();
        return id;
    }

    public void markActivated(UUID tenantId, UUID id) {
        db.jdbc().sql("""
                        update saas.owner_activation set status = 'ACTIVATED', activated_at = now()
                         where tenant_id = :t and id = :id""")
                .param("t", tenantId).param("id", id).update();
    }

    // ------------------------------------------------------------------------------------------------ provisioning

    /** The latest PUBLISHED legal pack (packs are cumulative: it is the current one for every date). */
    public Optional<String> currentPack() {
        return db.jdbc().sql("""
                        select pack_code || ' v' || pack_version from saas.legal_param_pack
                         where status = 'PUBLISHED' order by published_at desc, pack_version desc limit 1""")
                .query(String.class).optional();
    }

    /** One BASELINE entitlement per baseline capability valid on or after {@code from}; existing rows are kept. */
    public int insertBaselineEntitlements(UUID tenantId, LocalDate from, UUID by) {
        return db.jdbc().sql("""
                        insert into saas.entitlement (tenant_id, feature_key, is_enabled, source, valid_from, valid_to,
                               created_by)
                        select :t, b.feature_key, true, 'BASELINE', greatest(b.valid_from, cast(:d as date)),
                               b.valid_to, :by
                          from saas.baseline_capability b
                         where (b.valid_to is null or b.valid_to > :d)
                           and not exists (select 1 from saas.entitlement e
                                            where e.tenant_id = :t and e.feature_key = b.feature_key
                                              and e.source = 'BASELINE')""")
                .param("t", tenantId).param("d", from).param("by", by).update();
    }

    private static Instant instant(ResultSet rs, int col) throws SQLException {
        Timestamp ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }
}
