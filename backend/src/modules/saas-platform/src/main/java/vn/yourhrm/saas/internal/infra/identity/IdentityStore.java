package vn.yourhrm.saas.internal.infra.identity;

import java.sql.Array;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.domain.identity.IdentityPolicy;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.id.Ids;

/**
 * {@code saas.identity_policy}, {@code saas.identity_action} and {@code saas.ess_activation} on the SaaS pool. Every
 * method runs inside the caller's SaaS transaction (tenant context set, RLS applies).
 */
@Component
public class IdentityStore {

    /** The stored policy with its version and push status. */
    public record StoredPolicy(IdentityPolicy policy, int version, String syncStatus, Instant syncedAt,
            String syncError, Instant updatedAt, UUID updatedBy) {
    }

    /** One row of {@code saas.ess_activation}. */
    public record Activation(UUID id, UUID userAccountId, UUID identityId, UUID batchId, String status, int sentCount,
            Instant lastSentAt, Instant expiresAt, String skipReason) {
    }

    /** One row of {@code saas.identity_action}. */
    public record Action(UUID id, String action, UUID targetUserAccountId, UUID actorUserAccountId, String outcome,
            String detail, Instant occurredAt) {
    }

    private final SaasDb db;
    private final JsonMapper json;

    public IdentityStore(SaasDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    // ------------------------------------------------------------------ tenant

    public Optional<String> tenantSlug(UUID tenant) {
        return db.jdbc().sql("select slug from saas.tenant where id = :t").param("t", tenant)
                .query(String.class).optional();
    }

    // ------------------------------------------------------------------ policy

    public Optional<StoredPolicy> policy(UUID tenant) {
        return db.jdbc().sql("""
                        select * from saas.identity_policy where tenant_id = :t""")
                .param("t", tenant)
                .query((rs, n) -> {
                    Array roles = rs.getArray("mfa_extra_role_codes");
                    IdentityPolicy p = new IdentityPolicy(rs.getInt("password_min_length"),
                            rs.getInt("password_min_upper"), rs.getInt("password_min_lower"),
                            rs.getInt("password_min_digits"), rs.getInt("password_min_special"),
                            rs.getInt("password_history"), (Integer) rs.getObject("password_max_age_days"),
                            rs.getBoolean("password_breached_check"), rs.getInt("lockout_max_failures"),
                            rs.getInt("lockout_minutes"),
                            roles == null ? null : new LinkedHashSet<>(Arrays.asList((String[]) roles.getArray())),
                            rs.getBoolean("mfa_ess_required"), rs.getBoolean("mfa_email_otp_allowed"),
                            rs.getInt("session_idle_minutes"), rs.getInt("session_max_hours"),
                            (Integer) rs.getObject("session_max_concurrent"), rs.getInt("activation_link_hours"),
                            rs.getInt("activation_max_resends"));
                    Timestamp synced = rs.getTimestamp("synced_at");
                    return new StoredPolicy(p, rs.getInt("version"), rs.getString("sync_status"),
                            synced == null ? null : synced.toInstant(), rs.getString("sync_error"),
                            rs.getTimestamp("updated_at").toInstant(), rs.getObject("updated_by", UUID.class));
                }).optional();
    }

    /** Inserts or updates the tenant's policy; status PENDING until pushed. @return the new version */
    public int savePolicy(UUID tenant, IdentityPolicy p, UUID actor) {
        String[] roles = p.mfaExtraRoleCodes().stream().sorted().toArray(String[]::new);
        return db.jdbc().sql("""
                        insert into saas.identity_policy (tenant_id, id, password_min_length, password_min_upper,
                               password_min_lower, password_min_digits, password_min_special, password_history,
                               password_max_age_days, password_breached_check, lockout_max_failures, lockout_minutes,
                               mfa_extra_role_codes, mfa_ess_required, mfa_email_otp_allowed, session_idle_minutes,
                               session_max_hours, session_max_concurrent, activation_link_hours,
                               activation_max_resends, sync_status, created_by, updated_by)
                        values (:t, :id, :len, :up, :lo, :dig, :sp, :hist, :age, :breached, :fail, :lockmin,
                                :roles, :ess, :emailotp, :idle, :maxh, :conc, :act, :resend, 'PENDING', :a, :a)
                        on conflict (tenant_id) do update set
                               password_min_length = excluded.password_min_length,
                               password_min_upper = excluded.password_min_upper,
                               password_min_lower = excluded.password_min_lower,
                               password_min_digits = excluded.password_min_digits,
                               password_min_special = excluded.password_min_special,
                               password_history = excluded.password_history,
                               password_max_age_days = excluded.password_max_age_days,
                               password_breached_check = excluded.password_breached_check,
                               lockout_max_failures = excluded.lockout_max_failures,
                               lockout_minutes = excluded.lockout_minutes,
                               mfa_extra_role_codes = excluded.mfa_extra_role_codes,
                               mfa_ess_required = excluded.mfa_ess_required,
                               mfa_email_otp_allowed = excluded.mfa_email_otp_allowed,
                               session_idle_minutes = excluded.session_idle_minutes,
                               session_max_hours = excluded.session_max_hours,
                               session_max_concurrent = excluded.session_max_concurrent,
                               activation_link_hours = excluded.activation_link_hours,
                               activation_max_resends = excluded.activation_max_resends,
                               sync_status = 'PENDING', sync_error = null,
                               updated_by = excluded.updated_by,
                               version = saas.identity_policy.version + 1
                        returning version""")
                .param("t", tenant).param("id", Ids.newId()).param("len", p.passwordMinLength())
                .param("up", p.passwordMinUpper()).param("lo", p.passwordMinLower())
                .param("dig", p.passwordMinDigits()).param("sp", p.passwordMinSpecial())
                .param("hist", p.passwordHistory()).param("age", p.passwordMaxAgeDays())
                .param("breached", p.passwordBreachedCheck()).param("fail", p.lockoutMaxFailures())
                .param("lockmin", p.lockoutMinutes()).param("roles", roles).param("ess", p.mfaEssRequired())
                .param("emailotp", p.mfaEmailOtpAllowed()).param("idle", p.sessionIdleMinutes())
                .param("maxh", p.sessionMaxHours()).param("conc", p.sessionMaxConcurrent())
                .param("act", p.activationLinkHours()).param("resend", p.activationMaxResends()).param("a", actor)
                .query(Integer.class).single();
    }

    public void markSync(UUID tenant, boolean ok, String error) {
        db.jdbc().sql("""
                        update saas.identity_policy set sync_status = :s, sync_error = :e,
                               synced_at = case when :s = 'SYNCED' then now() else synced_at end
                         where tenant_id = :t""")
                .param("s", ok ? "SYNCED" : "FAILED").param("e", error).param("t", tenant).update();
    }

    // ------------------------------------------------------------------ actions

    public void action(UUID tenant, String action, UUID target, UUID actor, String outcome, Map<String, ?> detail) {
        db.jdbc().sql("""
                        insert into saas.identity_action (tenant_id, id, action, target_user_account_id,
                               actor_user_account_id, outcome, detail)
                        values (:t, :id, :a, :target, :actor, :o, cast(:d as jsonb))""")
                .param("t", tenant).param("id", Ids.newId()).param("a", action).param("target", target)
                .param("actor", actor).param("o", outcome).param("d", json.writeValueAsString(detail))
                .update();
    }

    public List<Action> actions(UUID tenant, Instant from, Instant to, int max) {
        return db.jdbc().sql("""
                        select id, action, target_user_account_id, actor_user_account_id, outcome, detail::text,
                               occurred_at from saas.identity_action
                         where tenant_id = :t and occurred_at >= :f and occurred_at < :to
                         order by occurred_at desc, id desc limit :max""")
                .param("t", tenant).param("f", Timestamp.from(from)).param("to", Timestamp.from(to)).param("max", max)
                .query((rs, n) -> new Action(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                        rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6),
                        rs.getTimestamp(7).toInstant()))
                .list();
    }

    // ------------------------------------------------------------------ activations

    public Optional<Activation> activation(UUID tenant, UUID userAccountId) {
        return db.jdbc().sql("select " + ACT_COLS + " from saas.ess_activation where tenant_id = :t and user_account_id = :u")
                .param("t", tenant).param("u", userAccountId).query(this::activationRow).optional();
    }

    public List<Activation> activations(UUID tenant, UUID batchId, String status) {
        return db.jdbc().sql("select " + ACT_COLS + """
                         from saas.ess_activation where tenant_id = :t
                           and (cast(:b as uuid) is null or batch_id = :b)
                           and (cast(:s as text) is null or status = :s)
                         order by updated_at desc, id""")
                .param("t", tenant).param("b", batchId).param("s", status).query(this::activationRow).list();
    }

    /** Inserts or replaces the user's activation row. */
    public void upsertActivation(UUID tenant, UUID userAccountId, UUID identityId, UUID batchId, String status,
            Instant sentAt, Instant expiresAt, String skipReason, UUID actor) {
        db.jdbc().sql("""
                        insert into saas.ess_activation (tenant_id, id, user_account_id, identity_id, batch_id, status,
                               sent_count, last_sent_at, expires_at, skip_reason, requested_by)
                        values (:t, :id, :u, :i, :b, :s, :n, :sent, :exp, :why, :a)
                        on conflict (tenant_id, user_account_id) do update set
                               identity_id = excluded.identity_id, batch_id = excluded.batch_id,
                               status = excluded.status,
                               sent_count = case when excluded.status = 'SENT'
                                                 then saas.ess_activation.sent_count + 1 else 0 end,
                               last_sent_at = excluded.last_sent_at, expires_at = excluded.expires_at,
                               skip_reason = excluded.skip_reason, requested_by = excluded.requested_by,
                               version = saas.ess_activation.version + 1""")
                .param("t", tenant).param("id", Ids.newId()).param("u", userAccountId).param("i", identityId)
                .param("b", batchId).param("s", status).param("n", "SENT".equals(status) ? 1 : 0)
                .param("sent", sentAt == null ? null : Timestamp.from(sentAt))
                .param("exp", expiresAt == null ? null : Timestamp.from(expiresAt))
                .param("why", skipReason).param("a", actor)
                .update();
    }

    public void markActivated(UUID tenant, UUID userAccountId) {
        db.jdbc().sql("""
                        update saas.ess_activation set status = 'ACTIVATED', version = version + 1
                         where tenant_id = :t and user_account_id = :u and status = 'SENT'""")
                .param("t", tenant).param("u", userAccountId).update();
    }

    private static final String ACT_COLS =
            "id, user_account_id, identity_id, batch_id, status, sent_count, last_sent_at, expires_at, skip_reason ";

    private Activation activationRow(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        Timestamp sent = rs.getTimestamp(7);
        Timestamp exp = rs.getTimestamp(8);
        return new Activation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class), rs.getString(5), rs.getInt(6), sent == null ? null : sent.toInstant(),
                exp == null ? null : exp.toInstant(), rs.getString(9));
    }
}
