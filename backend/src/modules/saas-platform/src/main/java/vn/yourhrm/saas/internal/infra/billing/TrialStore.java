package vn.yourhrm.saas.internal.infra.billing;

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
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.shared.common.id.Ids;

/** Trial campaigns, sign-up requests and trial tenants (BR-SAAS-004/005), back-office pool. */
@Repository
public class TrialStore {

    public record Campaign(UUID id, String code, String name, UUID planVersionId, int trialDays, Integer employeeLimit,
            int purgeAfterDays, boolean isDefault, boolean active, LocalDate validFrom, LocalDate validTo) {
    }

    public record Signup(UUID id, String email, String emailDomain, String phone, String fullName, String companyName,
            String taxCode, String campaignCode, boolean sampleData, String otpHash, Instant otpExpiresAt,
            int otpAttempts, String status, String duplicateReason, UUID duplicateTenantId, UUID tenantId,
            String error, Instant createdAt, Instant verifiedAt, boolean phoneVerified) {

        /** A marker carrying only a status (and an expiry), for the service's own flow control. */
        public static Signup marker(String status, Instant otpExpiresAt) {
            return new Signup(null, null, null, null, null, null, null, null, false, null, otpExpiresAt, 0, status,
                    null, null, null, null, null, null, false);
        }
    }

    public record TrialTenant(UUID tenantId, String campaignCode, UUID signupRequestId, LocalDate trialEndsOn,
            LocalDate expiredOn, LocalDate purgeOn, Instant convertedAt, UUID sampleBatchId, String sampleStatus) {
    }

    private static final String C_COLS = """
            id, code, name, plan_version_id, trial_days, employee_limit, purge_after_days, is_default, is_active,
            valid_from, valid_to from saas.trial_campaign""";

    private static final String S_COLS = """
            id, email, email_domain, phone, full_name, company_name, tax_code, campaign_code, sample_data, otp_hash,
            otp_expires_at, otp_attempts, status, duplicate_reason, duplicate_tenant_id, tenant_id, error, created_at,
            verified_at, phone_verified from saas.signup_request""";

    private static final String T_COLS = """
            tenant_id, campaign_code, signup_request_id, trial_ends_on, expired_on, purge_on, converted_at,
            sample_batch_id, sample_status
              from saas.trial_tenant""";

    private final PlatformDb db;
    private final SaasDb saas;

    public TrialStore(PlatformDb db, SaasDb saas) {
        this.db = db;
        this.saas = saas;
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    private static Campaign campaign(ResultSet rs, int n) throws SQLException {
        return new Campaign(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getObject(4, UUID.class),
                rs.getInt(5), (Integer) rs.getObject(6), rs.getInt(7), rs.getBoolean(8), rs.getBoolean(9),
                rs.getObject(10, LocalDate.class), rs.getObject(11, LocalDate.class));
    }

    private static Signup signup(ResultSet rs, int n) throws SQLException {
        return new Signup(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getBoolean(9), rs.getString(10),
                instant(rs.getTimestamp(11)), rs.getInt(12), rs.getString(13), rs.getString(14),
                rs.getObject(15, UUID.class), rs.getObject(16, UUID.class), rs.getString(17),
                instant(rs.getTimestamp(18)), instant(rs.getTimestamp(19)), rs.getBoolean(20));
    }

    private static TrialTenant trial(ResultSet rs, int n) throws SQLException {
        return new TrialTenant(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                rs.getObject(4, LocalDate.class), rs.getObject(5, LocalDate.class), rs.getObject(6, LocalDate.class),
                instant(rs.getTimestamp(7)), rs.getObject(8, UUID.class), rs.getString(9));
    }

    // ------------------------------------------------------------------------------------------------ campaigns

    public List<Campaign> campaigns() {
        return db.jdbc().sql("select " + C_COLS + " order by is_default desc, code").query(TrialStore::campaign).list();
    }

    public Optional<Campaign> campaign(String code) {
        return db.jdbc().sql("select " + C_COLS + " where code = :c").param("c", code).query(TrialStore::campaign)
                .optional();
    }

    public Optional<Campaign> defaultCampaign() {
        return db.jdbc().sql("select " + C_COLS + " where is_default and is_active").query(TrialStore::campaign)
                .optional();
    }

    public void upsertCampaign(Campaign c, UUID by) {
        if (c.isDefault()) {
            db.jdbc().sql("update saas.trial_campaign set is_default = false where is_default and code <> :c")
                    .param("c", c.code()).update();
        }
        db.jdbc().sql("""
                        insert into saas.trial_campaign (code, name, plan_version_id, trial_days, employee_limit,
                               purge_after_days, is_default, is_active, valid_from, valid_to, created_by)
                        values (:code, :name, :pv, :days, :lim, :purge, :def, :active, :from, :to, :by)
                        on conflict (code) do update
                           set name = excluded.name, plan_version_id = excluded.plan_version_id,
                               trial_days = excluded.trial_days, employee_limit = excluded.employee_limit,
                               purge_after_days = excluded.purge_after_days, is_default = excluded.is_default,
                               is_active = excluded.is_active, valid_from = excluded.valid_from,
                               valid_to = excluded.valid_to""")
                .param("code", c.code()).param("name", c.name()).param("pv", c.planVersionId())
                .param("days", c.trialDays()).param("lim", c.employeeLimit()).param("purge", c.purgeAfterDays())
                .param("def", c.isDefault()).param("active", c.active()).param("from", c.validFrom())
                .param("to", c.validTo()).param("by", by).update();
    }

    // ------------------------------------------------------------------------------------------------ sign-ups

    public UUID insertSignup(String email, String phone, String fullName, String companyName, String taxCode,
            String campaign, boolean sampleData, String duplicateReason, UUID duplicateTenant, String clientIp) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.signup_request (id, email, email_domain, phone, full_name, company_name,
                               tax_code, campaign_code, sample_data, duplicate_reason, duplicate_tenant_id, client_ip)
                        values (:id, :email, :domain, :phone, :name, :company, :tax, :camp, :sample, :dup, :dupt,
                                cast(:ip as inet))""")
                .param("id", id).param("email", email).param("domain", email.substring(email.indexOf('@') + 1).toLowerCase())
                .param("phone", phone).param("name", fullName).param("company", companyName).param("tax", taxCode)
                .param("camp", campaign).param("sample", sampleData).param("dup", duplicateReason)
                .param("dupt", duplicateTenant).param("ip", clientIp).update();
        return id;
    }

    public void setOtp(UUID id, String hash, Instant expiresAt) {
        db.jdbc().sql("update saas.signup_request set otp_hash = :h, otp_expires_at = :e, otp_attempts = 0 where id = :id")
                .param("h", hash).param("e", Timestamp.from(expiresAt)).param("id", id).update();
    }

    public Optional<Signup> lockSignup(UUID id) {
        return db.jdbc().sql("select " + S_COLS + " where id = :id for update").param("id", id)
                .query(TrialStore::signup).optional();
    }

    public Optional<Signup> signup(UUID id) {
        return db.jdbc().sql("select " + S_COLS + " where id = :id").param("id", id).query(TrialStore::signup)
                .optional();
    }

    public void failedAttempt(UUID id) {
        db.jdbc().sql("update saas.signup_request set otp_attempts = otp_attempts + 1 where id = :id")
                .param("id", id).update();
    }

    public void setStatus(UUID id, String status, String error, UUID tenantId, UUID decidedBy) {
        db.jdbc().sql("""
                        update saas.signup_request
                           set status = :s, error = :e, tenant_id = coalesce(:t, tenant_id),
                               phone = case when :s in ('REJECTED', 'EXPIRED') then null else phone end,
                               decided_by = coalesce(:by, decided_by)
                         where id = :id""")
                .param("s", status).param("e", error).param("t", tenantId).param("by", decidedBy).param("id", id)
                .update();
    }

    /** The e-mail code was right: the phone code step starts (D-dev1-15). */
    public void phoneStep(UUID id, String otpHash, Instant expires) {
        db.jdbc().sql("""
                        update saas.signup_request
                           set status = 'PENDING_PHONE_OTP', otp_hash = :h, otp_expires_at = :x, otp_attempts = 0
                         where id = :id""")
                .param("h", otpHash).param("x", java.sql.Timestamp.from(expires)).param("id", id).update();
    }

    public void phoneVerified(UUID id) {
        db.jdbc().sql("update saas.signup_request set phone_verified = true, otp_hash = null where id = :id")
                .param("id", id).update();
    }

    public void setSample(UUID tenantId, UUID batchId, String status) {
        db.jdbc().sql("""
                        update saas.trial_tenant set sample_batch_id = coalesce(:b, sample_batch_id), sample_status = :s
                         where tenant_id = :t""")
                .param("b", batchId).param("s", status).param("t", tenantId).update();
    }

    public void verified(UUID id) {
        db.jdbc().sql("update saas.signup_request set verified_at = now(), otp_hash = null where id = :id")
                .param("id", id).update();
    }

    public List<Signup> signups(String status, int limit) {
        return db.jdbc().sql("select " + S_COLS + " where cast(:s as text) is null or status = :s "
                        + "order by created_at desc limit :lim")
                .param("s", status).param("lim", limit).query(TrialStore::signup).list();
    }

    /** Sign-ups of the same e-mail or client address in the last day (abuse limit). */
    public long recentSignups(String email, String clientIp) {
        return db.jdbc().sql("""
                        select count(*) from saas.signup_request
                         where created_at > now() - interval '1 day'
                           and (lower(email) = lower(:e) or (cast(:ip as inet) is not null and client_ip = cast(:ip as inet)))""")
                .param("e", email).param("ip", clientIp).query(Long.class).single();
    }

    /** A tenant whose active billing party has this MST head. */
    public Optional<UUID> tenantWithTaxCode(String head) {
        return db.jdbc().sql("""
                        select bp.tenant_id from saas.billing_party bp join saas.tenant t on t.id = bp.tenant_id
                         where bp.is_active and left(bp.buyer_tax_code, 10) = :h and t.state <> 'PURGED' limit 1""")
                .param("h", head).query(UUID.class).optional();
    }

    public Optional<UUID> trialUsedBy(String head) {
        return db.jdbc().sql("""
                        select tenant_id from saas.signup_request
                         where status = 'PROVISIONED' and left(tax_code, 10) = :h limit 1""")
                .param("h", head).query(UUID.class).optional();
    }

    /** A tenant whose owner activation was sent to this e-mail. */
    public Optional<UUID> tenantWithOwnerEmail(String email) {
        return db.jdbc().sql("""
                        select a.tenant_id from saas.owner_activation a join saas.tenant t on t.id = a.tenant_id
                         where lower(a.email) = lower(:e) and t.state <> 'PURGED' limit 1""")
                .param("e", email).query(UUID.class).optional();
    }

    public Optional<UUID> tenantWithDomain(String domain) {
        return db.jdbc().sql("""
                        select tenant_id from saas.signup_request
                         where status = 'PROVISIONED' and email_domain = :d limit 1""")
                .param("d", domain).query(UUID.class).optional();
    }

    // ------------------------------------------------------------------------------------------------ trial tenants

    public void insertTrialTenant(UUID tenantId, String campaign, UUID signupId, LocalDate endsOn) {
        db.jdbc().sql("""
                        insert into saas.trial_tenant (tenant_id, campaign_code, signup_request_id, trial_ends_on)
                        values (:t, :c, :s, :e)""")
                .param("t", tenantId).param("c", campaign).param("s", signupId).param("e", endsOn).update();
    }

    public List<TrialTenant> openTrials() {
        return db.jdbc().sql("select " + T_COLS + " where converted_at is null order by trial_ends_on")
                .query(TrialStore::trial).list();
    }

    public Optional<TrialTenant> trial(UUID tenantId) {
        return db.jdbc().sql("select " + T_COLS + " where tenant_id = :t").param("t", tenantId)
                .query(TrialStore::trial).optional();
    }

    public void expired(UUID tenantId, LocalDate on, LocalDate purgeOn) {
        db.jdbc().sql("update saas.trial_tenant set expired_on = :on, purge_on = :p where tenant_id = :t")
                .param("on", on).param("p", purgeOn).param("t", tenantId).update();
    }

    public void converted(UUID tenantId) {
        db.jdbc().sql("update saas.trial_tenant set converted_at = now() where tenant_id = :t and converted_at is null")
                .param("t", tenantId).update();
    }

    public boolean noticeSent(UUID tenantId, String kind) {
        return db.jdbc().sql("select exists (select 1 from saas.billing_notice where tenant_id = :t and kind = :k)")
                .param("t", tenantId).param("k", kind).query(Boolean.class).single();
    }

    /** The bound tenant's trial (Tenant Owner banner). */
    public Optional<TrialTenant> ownTrial() {
        return saas.jdbc().sql("select " + T_COLS).query(TrialStore::trial).optional();
    }
}
