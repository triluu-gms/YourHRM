package vn.yourhrm.saas.internal.infra.whitelabel;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * {@code saas.tenant_branding}, {@code saas.mail_sender_domain}, {@code saas.tenant_domain} of the bound tenant
 * (BR-SAAS-029/030), inside the caller's SaaS transaction (tenant context, RLS).
 */
@Component
public class WhiteLabelStore {

    public record Branding(String productName, String primaryColor, boolean hasLogo, String logoSha256, int version,
            Instant updatedAt, UUID updatedBy) {
    }

    public record Logo(byte[] content, String mediaType, String sha256) {
    }

    public record SenderDomain(UUID id, String domain, String localPart, String token, String selector, String status,
            boolean ownershipOk, boolean spfOk, boolean dkimOk, Instant lastCheckedAt, String lastError,
            Instant verifiedAt) {
    }

    public record CustomDomain(UUID id, String hostname, String token, String status, String certStatus,
            Instant certExpiresAt, Instant lastCheckedAt, String lastError, Instant verifiedAt, Instant activatedAt) {
    }

    private final SaasDb db;

    public WhiteLabelStore(SaasDb db) {
        this.db = db;
    }

    /** The tenant's own slug (self-read policy of {@code saas.tenant}). */
    public Optional<String> slug(UUID tenant) {
        return db.jdbc().sql("select slug from saas.tenant where id = :t").param("t", tenant).query(String.class)
                .optional();
    }

    // ---------------------------------------------------------------------------------------------- branding

    public Optional<Branding> branding(UUID tenant) {
        return db.jdbc().sql("""
                        select product_name, primary_color, logo is not null, logo_sha256, version, updated_at,
                               updated_by
                          from saas.tenant_branding where tenant_id = :t""")
                .param("t", tenant)
                .query((rs, n) -> new Branding(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getString(4),
                        rs.getInt(5), rs.getTimestamp(6).toInstant(), rs.getObject(7, UUID.class)))
                .optional();
    }

    public void saveBranding(UUID tenant, String productName, String primaryColor, UUID actor) {
        db.jdbc().sql("""
                        insert into saas.tenant_branding (tenant_id, product_name, primary_color, updated_by)
                        values (:t, :n, :c, :a)
                        on conflict (tenant_id) do update set product_name = excluded.product_name,
                               primary_color = excluded.primary_color, version = saas.tenant_branding.version + 1,
                               updated_at = now(), updated_by = excluded.updated_by""")
                .param("t", tenant).param("n", productName).param("c", primaryColor).param("a", actor).update();
    }

    public void saveLogo(UUID tenant, byte[] logo, String mediaType, String sha256, UUID actor) {
        db.jdbc().sql("""
                        insert into saas.tenant_branding (tenant_id, logo, logo_media_type, logo_sha256, updated_by)
                        values (:t, :l, :m, :s, :a)
                        on conflict (tenant_id) do update set logo = excluded.logo,
                               logo_media_type = excluded.logo_media_type, logo_sha256 = excluded.logo_sha256,
                               version = saas.tenant_branding.version + 1, updated_at = now(),
                               updated_by = excluded.updated_by""")
                .param("t", tenant).param("l", logo).param("m", mediaType).param("s", sha256).param("a", actor)
                .update();
    }

    public boolean removeLogo(UUID tenant, UUID actor) {
        return db.jdbc().sql("""
                        update saas.tenant_branding set logo = null, logo_media_type = null, logo_sha256 = null,
                               version = version + 1, updated_at = now(), updated_by = :a
                         where tenant_id = :t and logo is not null""")
                .param("t", tenant).param("a", actor).update() > 0;
    }

    public boolean deleteBranding(UUID tenant) {
        return db.jdbc().sql("delete from saas.tenant_branding where tenant_id = :t").param("t", tenant).update() > 0;
    }

    public Optional<Logo> logo(UUID tenant) {
        return db.jdbc().sql("""
                        select logo, logo_media_type, logo_sha256 from saas.tenant_branding
                         where tenant_id = :t and logo is not null""")
                .param("t", tenant)
                .query((rs, n) -> new Logo(rs.getBytes(1), rs.getString(2), rs.getString(3)))
                .optional();
    }

    // ---------------------------------------------------------------------------------------------- sender domain

    public Optional<SenderDomain> senderDomain(UUID tenant) {
        return db.jdbc().sql("""
                        select id, domain, local_part, verification_token, dkim_selector, status, ownership_ok, spf_ok,
                               dkim_ok, last_checked_at, last_error, verified_at
                          from saas.mail_sender_domain where tenant_id = :t""")
                .param("t", tenant).query(WhiteLabelStore::sender).optional();
    }

    public void replaceSenderDomain(UUID tenant, String domain, String localPart, String token, String selector,
            UUID actor) {
        db.jdbc().sql("delete from saas.mail_sender_domain where tenant_id = :t").param("t", tenant).update();
        db.jdbc().sql("""
                        insert into saas.mail_sender_domain (tenant_id, domain, local_part, verification_token,
                               dkim_selector, created_by)
                        values (:t, :d, :l, :tok, :s, :a)""")
                .param("t", tenant).param("d", domain).param("l", localPart).param("tok", token).param("s", selector)
                .param("a", actor).update();
    }

    public void senderChecked(UUID tenant, UUID id, String status, boolean own, boolean spf, boolean dkim,
            String error) {
        db.jdbc().sql(SENDER_CHECKED).param("t", tenant).param("id", id).param("st", status).param("o", own)
                .param("spf", spf).param("dkim", dkim).param("e", error).update();
    }

    public boolean deleteSenderDomain(UUID tenant) {
        return db.jdbc().sql("delete from saas.mail_sender_domain where tenant_id = :t").param("t", tenant)
                .update() > 0;
    }

    // ---------------------------------------------------------------------------------------------- custom domain

    public Optional<CustomDomain> customDomain(UUID tenant) {
        return db.jdbc().sql("""
                        select id, hostname, verification_token, status, cert_status, cert_expires_at, last_checked_at,
                               last_error, verified_at, activated_at
                          from saas.tenant_domain where tenant_id = :t""")
                .param("t", tenant).query(WhiteLabelStore::custom).optional();
    }

    public void replaceCustomDomain(UUID tenant, String hostname, String token, UUID actor) {
        db.jdbc().sql("delete from saas.tenant_domain where tenant_id = :t").param("t", tenant).update();
        db.jdbc().sql("""
                        insert into saas.tenant_domain (tenant_id, hostname, verification_token, created_by)
                        values (:t, :h, :tok, :a)""")
                .param("t", tenant).param("h", hostname).param("tok", token).param("a", actor).update();
    }

    public void hostChecked(UUID tenant, UUID id, String status, String certStatus, Instant certExpiresAt,
            String error) {
        db.jdbc().sql(HOST_CHECKED).param("t", tenant).param("id", id).param("st", status).param("cs", certStatus)
                .param("exp", ts(certExpiresAt)).param("e", error).update();
    }

    public boolean deleteCustomDomain(UUID tenant) {
        return db.jdbc().sql("delete from saas.tenant_domain where tenant_id = :t").param("t", tenant).update() > 0;
    }

    // ---------------------------------------------------------------------------------------------- shared SQL

    /** Same statement for both pools (the platform role may update exactly these columns). */
    static final String SENDER_CHECKED = """
            update saas.mail_sender_domain set status = :st, ownership_ok = :o, spf_ok = :spf, dkim_ok = :dkim,
                   last_checked_at = now(), last_error = :e,
                   verified_at = case when :st = 'VERIFIED' then coalesce(verified_at, now()) else verified_at end
             where tenant_id = :t and id = :id""";

    static final String HOST_CHECKED = """
            update saas.tenant_domain set status = :st, cert_status = :cs, cert_expires_at = :exp,
                   last_checked_at = now(), last_error = :e,
                   verified_at = case when :st in ('VERIFIED','ACTIVE') then coalesce(verified_at, now())
                                      else verified_at end,
                   activated_at = case when :st = 'ACTIVE' then coalesce(activated_at, now()) else activated_at end
             where tenant_id = :t and id = :id""";

    static SenderDomain sender(ResultSet rs, int n) throws SQLException {
        return new SenderDomain(rs.getObject("id", UUID.class), rs.getString("domain"), rs.getString("local_part"),
                rs.getString("verification_token"), rs.getString("dkim_selector"), rs.getString("status"),
                rs.getBoolean("ownership_ok"), rs.getBoolean("spf_ok"), rs.getBoolean("dkim_ok"),
                instant(rs.getTimestamp("last_checked_at")), rs.getString("last_error"),
                instant(rs.getTimestamp("verified_at")));
    }

    static CustomDomain custom(ResultSet rs, int n) throws SQLException {
        return new CustomDomain(rs.getObject("id", UUID.class), rs.getString("hostname"),
                rs.getString("verification_token"), rs.getString("status"), rs.getString("cert_status"),
                instant(rs.getTimestamp("cert_expires_at")), instant(rs.getTimestamp("last_checked_at")),
                rs.getString("last_error"), instant(rs.getTimestamp("verified_at")),
                instant(rs.getTimestamp("activated_at")));
    }

    static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }

    static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
