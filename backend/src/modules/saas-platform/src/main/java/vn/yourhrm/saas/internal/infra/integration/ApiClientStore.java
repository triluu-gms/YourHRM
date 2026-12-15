package vn.yourhrm.saas.internal.infra.integration;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * API clients, their access tokens, usage counters and idempotency records ({@code saas.api_client},
 * {@code api_access_token}, {@code api_usage}, {@code api_idempotency}). Everything runs on {@link SaasDb} under RLS
 * except the two credential lookups, which go through SECURITY DEFINER functions because the tenant is not known yet.
 */
@Repository
public class ApiClientStore {

    public record Client(UUID tenantId, UUID id, String name, String description, String kind, String clientId,
            String secretLast4, List<String> scopes, List<UUID> legalEntityIds, Integer rateLimitPerMinute,
            Integer dailyQuota, String status, Instant expiresAt, Instant previousValidUntil, Instant rotatedAt,
            Instant revokedAt, String revokeReason, Instant createdAt, UUID createdBy, String credentialProvider) {
    }

    /** Where a KEYCLOAK client's secret generations live (D-dev4-01). */
    public record Idp(UUID tenantId, UUID id, String kind, String status, Instant expiresAt, String provider,
            String realm, String idpClientId, String previousIdpClientId, Instant previousValidUntil) {
    }

    /** The Keycloak client uuids of a client's current and previous generation. */
    public record IdpClients(String realm, String clientUuid, String previousClientUuid) {
    }

    /** The API client a Keycloak clientId (token {@code azp}) belongs to. */
    public record IdpOwner(UUID tenantId, UUID id, String clientId, boolean currentGeneration,
            Instant previousValidUntil) {
    }

    /** What a credential check needs. */
    public record Credential(UUID tenantId, UUID id, String kind, String secretBidx, String previousSecretBidx,
            Instant previousValidUntil, String status, Instant expiresAt) {
    }

    public record TokenOwner(UUID tenantId, UUID apiClientId, Instant expiresAt) {
    }

    public record Usage(UUID apiClientId, LocalDate date, long requests, long errors, long throttled,
            Instant lastUsedAt) {
    }

    public record Idempotent(String requestSha256, int status, String body) {
    }

    private static final String COLUMNS = """
            tenant_id, id, name, description, kind, client_id, secret_last4, scopes, legal_entity_ids,
            rate_limit_per_minute, daily_quota, status, expires_at, previous_valid_until, rotated_at, revoked_at,
            revoke_reason, created_at, created_by, credential_provider""";

    private final SaasDb saas;

    public ApiClientStore(SaasDb saas) {
        this.saas = saas;
    }

    public void insert(UUID tenantId, UUID id, String name, String description, String kind, String clientId,
            String secretBidx, String last4, List<String> scopes, List<UUID> legalEntityIds, Integer perMinute,
            Integer daily, Instant expiresAt, UUID userId) {
        saas.jdbc().sql("""
                        insert into saas.api_client (tenant_id, id, name, description, kind, client_id, secret_bidx,
                               secret_last4, scopes, legal_entity_ids, rate_limit_per_minute, daily_quota, expires_at,
                               created_by, updated_by)
                        values (:t, :id, :n, :d, :k, :c, :b, :l4, cast(:s as text[]), cast(:le as uuid[]), :pm, :dq,
                                :exp, :u, :u)""")
                .param("t", tenantId).param("id", id).param("n", name).param("d", description).param("k", kind)
                .param("c", clientId).param("b", secretBidx).param("l4", last4).param("s", textArray(scopes))
                .param("le", uuidArray(legalEntityIds)).param("pm", perMinute).param("dq", daily)
                .param("exp", ts(expiresAt)).param("u", userId).update();
    }

    public List<Client> list() {
        return saas.jdbc().sql("select " + COLUMNS + " from saas.api_client order by status, created_at desc")
                .query(ApiClientStore::client).list();
    }

    public Optional<Client> find(UUID id, boolean forUpdate) {
        return saas.jdbc().sql("select " + COLUMNS + " from saas.api_client where id = :id"
                        + (forUpdate ? " for update" : ""))
                .param("id", id).query(ApiClientStore::client).optional();
    }

    public void update(UUID id, String name, String description, List<String> scopes, List<UUID> legalEntityIds,
            Integer perMinute, Integer daily, Instant expiresAt, UUID userId) {
        saas.jdbc().sql("""
                        update saas.api_client set name = :n, description = :d, scopes = cast(:s as text[]),
                               legal_entity_ids = cast(:le as uuid[]), rate_limit_per_minute = :pm, daily_quota = :dq,
                               expires_at = :exp, updated_at = now(), updated_by = :u, version = version + 1
                         where id = :id""")
                .param("n", name).param("d", description).param("s", textArray(scopes))
                .param("le", uuidArray(legalEntityIds)).param("pm", perMinute).param("dq", daily)
                .param("exp", ts(expiresAt)).param("u", userId).param("id", id).update();
    }

    /** New secret; the old one stays valid until {@code graceUntil} (null = at once). */
    public void rotate(UUID id, String secretBidx, String last4, Instant graceUntil, UUID userId) {
        saas.jdbc().sql("""
                        update saas.api_client
                           set previous_secret_bidx = case when cast(:g as timestamptz) is null then null else secret_bidx end,
                               previous_valid_until = :g, secret_bidx = :b, secret_last4 = :l4, rotated_at = now(),
                               updated_at = now(), updated_by = :u, version = version + 1
                         where id = :id""")
                .param("g", ts(graceUntil)).param("b", secretBidx).param("l4", last4).param("u", userId)
                .param("id", id).update();
    }

    public void revoke(UUID id, String reason, UUID userId) {
        saas.jdbc().sql("""
                        update saas.api_client set status = 'REVOKED', revoked_at = now(), revoked_by = :u,
                               revoke_reason = :r, previous_secret_bidx = null, previous_valid_until = null,
                               updated_at = now(), updated_by = :u, version = version + 1
                         where id = :id and status = 'ACTIVE'""")
                .param("u", userId).param("r", reason).param("id", id).update();
        saas.jdbc().sql("delete from saas.api_access_token where api_client_id = :id").param("id", id).update();
    }

    // ---------------------------------------------------------------- Keycloak generations (D-dev4-01)

    public void insertKeycloak(UUID tenantId, UUID id, String name, String description, String kind,
            String clientId, String realm, String clientUuid, String idpClientId, List<String> scopes,
            List<UUID> legalEntityIds, Integer perMinute, Integer daily, Instant expiresAt, UUID userId) {
        saas.jdbc().sql("""
                        insert into saas.api_client (tenant_id, id, name, description, kind, client_id,
                               credential_provider, idp_realm, idp_client_uuid, idp_client_id, scopes,
                               legal_entity_ids, rate_limit_per_minute, daily_quota, expires_at, created_by, updated_by)
                        values (:t, :id, :n, :d, :k, :c, 'KEYCLOAK', :r, :cu, :ci, cast(:s as text[]),
                                cast(:le as uuid[]), :pm, :dq, :exp, :u, :u)""")
                .param("t", tenantId).param("id", id).param("n", name).param("d", description).param("k", kind)
                .param("c", clientId).param("r", realm).param("cu", clientUuid).param("ci", idpClientId)
                .param("s", textArray(scopes)).param("le", uuidArray(legalEntityIds)).param("pm", perMinute)
                .param("dq", daily).param("exp", ts(expiresAt)).param("u", userId).update();
    }

    public Optional<IdpClients> idpClients(UUID id) {
        return saas.jdbc().sql("select idp_realm, idp_client_uuid, previous_idp_client_uuid from saas.api_client"
                        + " where id = :id and credential_provider = 'KEYCLOAK'")
                .param("id", id).query((rs, n) -> new IdpClients(rs.getString(1), rs.getString(2), rs.getString(3)))
                .optional();
    }

    /** The new generation becomes current; the old one stays valid until {@code graceUntil} (null = dropped). */
    public void rotateKeycloak(UUID id, String clientUuid, String idpClientId, Instant graceUntil, UUID userId) {
        saas.jdbc().sql("""
                        update saas.api_client
                           set previous_idp_client_uuid = case when cast(:g as timestamptz) is null then null
                                                               else idp_client_uuid end,
                               previous_idp_client_id = case when cast(:g as timestamptz) is null then null
                                                             else idp_client_id end,
                               previous_valid_until = :g, idp_client_uuid = :cu, idp_client_id = :ci,
                               rotated_at = now(), updated_at = now(), updated_by = :u, version = version + 1
                         where id = :id and credential_provider = 'KEYCLOAK'""")
                .param("g", ts(graceUntil)).param("cu", clientUuid).param("ci", idpClientId).param("u", userId)
                .param("id", id).update();
    }

    public void revokeKeycloak(UUID id, String reason, UUID userId) {
        saas.jdbc().sql("""
                        update saas.api_client set status = 'REVOKED', revoked_at = now(), revoked_by = :u,
                               revoke_reason = :r, previous_idp_client_uuid = null, previous_idp_client_id = null,
                               previous_valid_until = null, updated_at = now(), updated_by = :u, version = version + 1
                         where id = :id and status = 'ACTIVE'""")
                .param("u", userId).param("r", reason).param("id", id).update();
    }

    public Optional<Idp> idp(String clientId) {
        return saas.jdbc().sql("select * from saas.api_client_idp(:c)").param("c", clientId)
                .query((rs, n) -> new Idp(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), instant(rs.getTimestamp(5)), rs.getString(6), rs.getString(7),
                        rs.getString(8), rs.getString(9), instant(rs.getTimestamp(10))))
                .optional();
    }

    public Optional<IdpOwner> byIdpClient(String idpClientId) {
        return saas.jdbc().sql("select * from saas.api_client_by_idp_client(:c)").param("c", idpClientId)
                .query((rs, n) -> new IdpOwner(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getBoolean(4), instant(rs.getTimestamp(5))))
                .optional();
    }

    // ---------------------------------------------------------------- credentials (no tenant bound yet)

    public Optional<Credential> credential(String clientId) {
        return saas.jdbc().sql("select * from saas.api_client_credential(:c)").param("c", clientId)
                .query((rs, n) -> new Credential(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getString(5), instant(rs.getTimestamp(6)),
                        rs.getString(7), instant(rs.getTimestamp(8))))
                .optional();
    }

    public Optional<TokenOwner> tokenOwner(String tokenBidx) {
        return saas.jdbc().sql("select * from saas.api_token_owner(:b)").param("b", tokenBidx)
                .query((rs, n) -> new TokenOwner(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        instant(rs.getTimestamp(3))))
                .optional();
    }

    public void insertToken(UUID tenantId, UUID clientId, String tokenBidx, Instant expiresAt) {
        saas.jdbc().sql("delete from saas.api_access_token where api_client_id = :c and expires_at < now()")
                .param("c", clientId).update();
        saas.jdbc().sql("""
                        insert into saas.api_access_token (tenant_id, api_client_id, token_bidx, expires_at)
                        values (:t, :c, :b, :exp)""")
                .param("t", tenantId).param("c", clientId).param("b", tokenBidx).param("exp", ts(expiresAt))
                .update();
    }

    // ---------------------------------------------------------------- usage

    /** Counts one request of {@code clientId} on {@code day}; returns the day's request count so far. */
    public long count(UUID tenantId, UUID clientId, LocalDate day, boolean error, boolean throttled) {
        return saas.jdbc().sql("""
                        insert into saas.api_usage (tenant_id, api_client_id, usage_date, requests, errors, throttled,
                               last_used_at)
                        values (:t, :c, :d, 1, :e, :th, now())
                        on conflict (tenant_id, api_client_id, usage_date) do update
                           set requests = saas.api_usage.requests + 1, errors = saas.api_usage.errors + excluded.errors,
                               throttled = saas.api_usage.throttled + excluded.throttled, last_used_at = now()
                        returning requests""")
                .param("t", tenantId).param("c", clientId).param("d", day).param("e", error ? 1 : 0)
                .param("th", throttled ? 1 : 0).query(Long.class).single();
    }

    /** Requests counted today so far (0 when none). */
    public long requestsOn(UUID clientId, LocalDate day) {
        return saas.jdbc().sql("select requests from saas.api_usage where api_client_id = :c and usage_date = :d")
                .param("c", clientId).param("d", day).query(Long.class).optional().orElse(0L);
    }

    /** Moves an already counted request into the error / throttled columns. */
    public void markOutcome(UUID clientId, LocalDate day, boolean error, boolean throttled) {
        if (!error && !throttled) {
            return;
        }
        saas.jdbc().sql("""
                        update saas.api_usage set errors = errors + :e, throttled = throttled + :th
                         where api_client_id = :c and usage_date = :d""")
                .param("e", error ? 1 : 0).param("th", throttled ? 1 : 0).param("c", clientId).param("d", day)
                .update();
    }

    public List<Usage> usage(UUID clientId, LocalDate from) {
        return saas.jdbc().sql("""
                        select api_client_id, usage_date, requests, errors, throttled, last_used_at from saas.api_usage
                         where (cast(:c as uuid) is null or api_client_id = :c) and usage_date >= :f
                         order by usage_date desc, api_client_id""")
                .param("c", clientId).param("f", from)
                .query((rs, n) -> new Usage(rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class),
                        rs.getLong(3), rs.getLong(4), rs.getLong(5), instant(rs.getTimestamp(6))))
                .list();
    }

    // ---------------------------------------------------------------- idempotency

    public Optional<Idempotent> idempotent(UUID clientId, String key) {
        return saas.jdbc().sql("""
                        select request_sha256, response_status, response_body from saas.api_idempotency
                         where api_client_id = :c and idem_key = :k and expires_at > now()""")
                .param("c", clientId).param("k", key)
                .query((rs, n) -> new Idempotent(rs.getString(1), rs.getInt(2), rs.getString(3))).optional();
    }

    public void saveIdempotent(UUID tenantId, UUID clientId, String key, String requestSha, int status, String body,
            Instant expiresAt) {
        saas.jdbc().sql("delete from saas.api_idempotency where api_client_id = :c and idem_key = :k")
                .param("c", clientId).param("k", key).update();
        saas.jdbc().sql("""
                        insert into saas.api_idempotency (tenant_id, api_client_id, idem_key, request_sha256,
                               response_status, response_body, expires_at)
                        values (:t, :c, :k, :h, :s, :b, :exp)""")
                .param("t", tenantId).param("c", clientId).param("k", key).param("h", requestSha).param("s", status)
                .param("b", body).param("exp", ts(expiresAt)).update();
    }

    // ---------------------------------------------------------------- mapping

    static Client client(ResultSet rs, int n) throws SQLException {
        return new Client(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), strings(rs.getArray(8)), uuids(rs.getArray(9)),
                (Integer) rs.getObject(10), (Integer) rs.getObject(11), rs.getString(12), instant(rs.getTimestamp(13)),
                instant(rs.getTimestamp(14)), instant(rs.getTimestamp(15)), instant(rs.getTimestamp(16)),
                rs.getString(17), instant(rs.getTimestamp(18)), rs.getObject(19, UUID.class), rs.getString(20));
    }

    public static List<String> strings(Array a) throws SQLException {
        return a == null ? List.of() : Arrays.stream((Object[]) a.getArray()).map(String::valueOf).toList();
    }

    public static List<UUID> uuids(Array a) throws SQLException {
        return a == null ? List.of() : Arrays.stream((Object[]) a.getArray()).map(o -> (UUID) o).toList();
    }

    public static String textArray(List<String> values) {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(values.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return sb.append('}').toString();
    }

    public static String uuidArray(List<UUID> values) {
        return "{" + String.join(",", values.stream().map(UUID::toString).toList()) + "}";
    }

    public static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    public static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
