package vn.yourhrm.saas.internal.infra.identity;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection.MatchClaim;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection.Preset;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.id.Ids;

/**
 * {@code saas.identity_provider_config} and {@code saas.sso_policy} (BR-SAAS-040/041) on the SaaS pool, inside the
 * caller's SaaS transaction (tenant context, RLS).
 */
@Component
public class SsoStore {

    /** One stored connection. */
    public record StoredConnection(UUID id, String brokerAlias, SsoConnection connection, boolean clientSecretSet,
            String syncStatus, String syncError, Instant syncedAt, int version, Instant updatedAt,
            Instant testLoginAt) {
    }

    /** The tenant's "SSO only" groups. */
    public record StoredPolicy(List<String> ssoOnlyRoleCodes, boolean ownerPasswordKept, int version) {

        public static final StoredPolicy NONE = new StoredPolicy(List.of(), true, 0);
    }

    private static final String COLUMNS = """
            id, broker_alias, alias, preset, display_name, issuer, client_id, entra_tenant, authorization_url,
            token_url, jwks_url, saml_entity_id, saml_sso_url, saml_signing_cert, match_claim, claim_name,
            email_domains, jit_link, enabled, client_secret_set, sync_status, sync_error, synced_at, version,
            updated_at, test_login_at""";

    private final SaasDb db;

    public SsoStore(SaasDb db) {
        this.db = db;
    }

    public List<StoredConnection> list(UUID tenant) {
        return db.jdbc().sql("select " + COLUMNS + " from saas.identity_provider_config where tenant_id = :t order by alias")
                .param("t", tenant).query(SsoStore::row).list();
    }

    public Optional<StoredConnection> find(UUID tenant, UUID id, boolean lock) {
        return db.jdbc().sql("select " + COLUMNS + " from saas.identity_provider_config where tenant_id = :t and id = :id"
                        + (lock ? " for update" : ""))
                .param("t", tenant).param("id", id).query(SsoStore::row).optional();
    }

    public boolean aliasTaken(UUID tenant, String alias) {
        return db.jdbc().sql("select count(*) from saas.identity_provider_config where tenant_id = :t and alias = :a")
                .param("t", tenant).param("a", alias).query(Integer.class).single() > 0;
    }

    public UUID insert(UUID tenant, String brokerAlias, SsoConnection c, boolean secretSet, UUID actor) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.identity_provider_config (tenant_id, id, alias, broker_alias, preset, protocol,
                               display_name, client_id, client_secret_set, entra_tenant, issuer, authorization_url,
                               token_url, jwks_url, saml_entity_id, saml_sso_url, saml_signing_cert, match_claim,
                               claim_name, email_domains, jit_link, enabled, created_by, updated_by)
                        values (:t, :id, :alias, :broker, :preset, :protocol, :name, :client, :secret, :entra, :issuer,
                                :auth, :token, :jwks, :entity, :sso, :cert, :match, :claim, cast(:domains as text[]),
                                :jit, :enabled, :actor, :actor)""")
                .paramSource(params(c).addValue("t", tenant).addValue("id", id).addValue("broker", brokerAlias)
                        .addValue("secret", secretSet).addValue("actor", actor)).update();
        return id;
    }

    /**
     * Updates the connection; {@code retest}: the IdP or the claim mapping changed, so the test sign-in must be
     * repeated before "SSO only" is switched on again (D-dev3-09).
     */
    public void update(UUID tenant, UUID id, SsoConnection c, boolean secretSet, UUID actor, boolean retest) {
        db.jdbc().sql("""
                        update saas.identity_provider_config
                           set preset = :preset, protocol = :protocol, display_name = :name, client_id = :client,
                               client_secret_set = :secret, entra_tenant = :entra, issuer = :issuer,
                               authorization_url = :auth, token_url = :token, jwks_url = :jwks, saml_entity_id = :entity,
                               saml_sso_url = :sso, saml_signing_cert = :cert, match_claim = :match, claim_name = :claim,
                               email_domains = cast(:domains as text[]), jit_link = :jit, enabled = :enabled,
                               version = version + 1, sync_status = 'PENDING', updated_by = :actor, updated_at = now(),
                               test_login_at = case when :retest then null else test_login_at end,
                               test_login_by = case when :retest then null else test_login_by end
                         where tenant_id = :t and id = :id""")
                .paramSource(params(c).addValue("t", tenant).addValue("id", id).addValue("secret", secretSet)
                        .addValue("actor", actor).addValue("retest", retest)).update();
    }

    /** A successful test sign-in through the connection by {@code actor}. */
    public void markTestLogin(UUID tenant, UUID id, UUID actor) {
        db.jdbc().sql("""
                        update saas.identity_provider_config set test_login_at = now(), test_login_by = :a
                         where tenant_id = :t and id = :id""")
                .param("t", tenant).param("id", id).param("a", actor).update();
    }

    public void markSync(UUID tenant, UUID id, String status, String error) {
        db.jdbc().sql("""
                        update saas.identity_provider_config set sync_status = :s, sync_error = :e,
                               synced_at = case when :s = 'SYNCED' then now() else synced_at end
                         where tenant_id = :t and id = :id""")
                .param("t", tenant).param("id", id).param("s", status).param("e", error).update();
    }

    public void delete(UUID tenant, UUID id) {
        db.jdbc().sql("delete from saas.identity_provider_config where tenant_id = :t and id = :id")
                .param("t", tenant).param("id", id).update();
    }

    public StoredPolicy policy(UUID tenant) {
        return db.jdbc().sql("""
                        select sso_only_role_codes, owner_password_kept, version from saas.sso_policy
                         where tenant_id = :t""")
                .param("t", tenant).query((rs, n) -> new StoredPolicy(strings(rs.getArray(1)), rs.getBoolean(2),
                        rs.getInt(3))).optional().orElse(StoredPolicy.NONE);
    }

    public void savePolicy(UUID tenant, List<String> roles, boolean ownerPasswordKept, UUID actor) {
        db.jdbc().sql("""
                        insert into saas.sso_policy (tenant_id, sso_only_role_codes, owner_password_kept, updated_by)
                        values (:t, cast(:r as text[]), :o, :a)
                        on conflict (tenant_id) do update set sso_only_role_codes = excluded.sso_only_role_codes,
                               owner_password_kept = excluded.owner_password_kept, updated_by = excluded.updated_by,
                               updated_at = now(), version = saas.sso_policy.version + 1""")
                .param("t", tenant).param("r", roles.toArray(String[]::new)).param("o", ownerPasswordKept)
                .param("a", actor).update();
    }

    private static org.springframework.jdbc.core.namedparam.MapSqlParameterSource params(SsoConnection c) {
        return new org.springframework.jdbc.core.namedparam.MapSqlParameterSource()
                .addValue("alias", c.alias()).addValue("preset", c.preset().name())
                .addValue("protocol", c.preset().saml() ? "SAML" : "OIDC").addValue("name", c.displayName())
                .addValue("client", c.clientId()).addValue("entra", c.entraTenant()).addValue("issuer", c.issuer())
                .addValue("auth", c.authorizationUrl()).addValue("token", c.tokenUrl()).addValue("jwks", c.jwksUrl())
                .addValue("entity", c.samlEntityId()).addValue("sso", c.samlSsoUrl())
                .addValue("cert", c.samlSigningCert()).addValue("match", c.matchClaim().name())
                .addValue("claim", c.claimName()).addValue("domains", c.emailDomains().toArray(String[]::new))
                .addValue("jit", c.jitLink()).addValue("enabled", c.enabled());
    }

    private static StoredConnection row(ResultSet rs, int n) throws SQLException {
        SsoConnection c = new SsoConnection(rs.getString(3), Preset.valueOf(rs.getString(4)), rs.getString(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getString(10),
                rs.getString(11), rs.getString(12), rs.getString(13), rs.getString(14),
                MatchClaim.valueOf(rs.getString(15)), rs.getString(16), strings(rs.getArray(17)), rs.getBoolean(18),
                rs.getBoolean(19));
        return new StoredConnection(rs.getObject(1, UUID.class), rs.getString(2), c, rs.getBoolean(20),
                rs.getString(21), rs.getString(22), instant(rs.getTimestamp(23)), rs.getInt(24),
                instant(rs.getTimestamp(25)), instant(rs.getTimestamp(26)));
    }

    private static List<String> strings(Array a) throws SQLException {
        return a == null ? List.of() : Arrays.stream((Object[]) a.getArray()).map(String::valueOf).toList();
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
