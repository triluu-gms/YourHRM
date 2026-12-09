package vn.yourhrm.saas.internal.infra.privacy;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * Consent purposes defined by the tenant, versioned consent notices and consent records ({@code saas.consent_*}),
 * on the SaaS pool under RLS (tenant of the current transaction).
 */
@Repository
public class ConsentStore {

    public record PurposeRow(UUID id, String purposeCode, String subjectType, String nameVi, String nameEn,
            boolean active) {
    }

    public record NoticeRow(UUID id, String purposeCode, int versionNo, String titleVi, String titleEn, String bodyVi,
            String bodyEn, LocalDate validFrom, boolean requiresReconsent, String status, Instant publishedAt,
            int version) {
    }

    public record ConsentRow(UUID id, String subjectType, UUID subjectId, String purposeCode, String noticeVersion,
            String status, String channel, Instant givenAt, Instant withdrawnAt, Instant expiresAt,
            String withdrawnChannel) {
    }

    private final SaasDb db;

    public ConsentStore(SaasDb db) {
        this.db = db;
    }

    static Instant ts(ResultSet rs, String col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        return t == null ? null : t.toInstant();
    }

    // ------------------------------------------------------------------------------------------------- purposes

    public List<PurposeRow> purposes(UUID tenant) {
        return db.jdbc().sql("""
                        select id, purpose_code, subject_type, name_vi, name_en, is_active from saas.consent_purpose
                         where tenant_id = :t order by purpose_code""")
                .param("t", tenant)
                .query((rs, n) -> new PurposeRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getBoolean(6)))
                .list();
    }

    public UUID upsertPurpose(UUID tenant, String code, String subjectType, String nameVi, String nameEn,
            boolean active, UUID user) {
        return db.jdbc().sql("""
                        insert into saas.consent_purpose (tenant_id, purpose_code, subject_type, name_vi, name_en,
                               is_active, created_by)
                        values (:t, :c, :st, :vi, :en, :a, :u)
                        on conflict (tenant_id, purpose_code) do update
                           set name_vi = excluded.name_vi, name_en = excluded.name_en, is_active = excluded.is_active
                        returning id""")
                .param("t", tenant).param("c", code).param("st", subjectType).param("vi", nameVi).param("en", nameEn)
                .param("a", active).param("u", user)
                .query(UUID.class).single();
    }

    // -------------------------------------------------------------------------------------------------- notices

    private static final String NOTICE_COLS = """
            id, purpose_code, version_no, title_vi, title_en, body_vi, body_en, valid_from, requires_reconsent,
            status, published_at, version""";

    private static NoticeRow notice(ResultSet rs, int n) throws SQLException {
        return new NoticeRow(rs.getObject("id", UUID.class), rs.getString("purpose_code"), rs.getInt("version_no"),
                rs.getString("title_vi"), rs.getString("title_en"), rs.getString("body_vi"), rs.getString("body_en"),
                rs.getObject("valid_from", LocalDate.class), rs.getBoolean("requires_reconsent"),
                rs.getString("status"), ts(rs, "published_at"), rs.getInt("version"));
    }

    public List<NoticeRow> notices(UUID tenant, String purposeCode) {
        return db.jdbc().sql("select " + NOTICE_COLS + " from saas.consent_notice where tenant_id = :t"
                        + (purposeCode == null ? "" : " and purpose_code = :p") + " order by purpose_code, version_no")
                .param("t", tenant).param("p", purposeCode).query(ConsentStore::notice).list();
    }

    public Optional<NoticeRow> notice(UUID tenant, UUID id) {
        return db.jdbc().sql("select " + NOTICE_COLS + " from saas.consent_notice where tenant_id = :t and id = :id")
                .param("t", tenant).param("id", id).query(ConsentStore::notice).optional();
    }

    /** The PUBLISHED version in effect on {@code asOf}: the highest version whose {@code valid_from} has come. */
    public Optional<NoticeRow> currentNotice(UUID tenant, String purposeCode, LocalDate asOf) {
        return db.jdbc().sql("select " + NOTICE_COLS + """
                         from saas.consent_notice
                        where tenant_id = :t and purpose_code = :p and status = 'PUBLISHED' and valid_from <= :d
                        order by version_no desc limit 1""")
                .param("t", tenant).param("p", purposeCode).param("d", asOf).query(ConsentStore::notice).optional();
    }

    /** Highest PUBLISHED version requiring a new consent, in effect on {@code asOf}; 0 when none. */
    public int reconsentVersion(UUID tenant, String purposeCode, LocalDate asOf) {
        return db.jdbc().sql("""
                        select coalesce(max(version_no), 0) from saas.consent_notice
                         where tenant_id = :t and purpose_code = :p and status = 'PUBLISHED' and requires_reconsent
                           and valid_from <= :d""")
                .param("t", tenant).param("p", purposeCode).param("d", asOf).query(Integer.class).single();
    }

    public int nextNoticeVersion(UUID tenant, String purposeCode) {
        return db.jdbc().sql("select coalesce(max(version_no), 0) + 1 from saas.consent_notice where tenant_id = :t "
                        + "and purpose_code = :p")
                .param("t", tenant).param("p", purposeCode).query(Integer.class).single();
    }

    public UUID insertNotice(UUID tenant, String purposeCode, int versionNo, String titleVi, String titleEn,
            String bodyVi, String bodyEn, LocalDate validFrom, boolean reconsent, UUID user) {
        return db.jdbc().sql("""
                        insert into saas.consent_notice (tenant_id, purpose_code, version_no, title_vi, title_en,
                               body_vi, body_en, valid_from, requires_reconsent, created_by)
                        values (:t, :p, :v, :tvi, :ten, :bvi, :ben, :from, :rc, :u) returning id""")
                .param("t", tenant).param("p", purposeCode).param("v", versionNo).param("tvi", titleVi)
                .param("ten", titleEn).param("bvi", bodyVi).param("ben", bodyEn).param("from", validFrom)
                .param("rc", reconsent).param("u", user)
                .query(UUID.class).single();
    }

    public int updateDraft(UUID tenant, UUID id, int version, String titleVi, String titleEn, String bodyVi,
            String bodyEn, LocalDate validFrom, boolean reconsent) {
        return db.jdbc().sql("""
                        update saas.consent_notice set title_vi = :tvi, title_en = :ten, body_vi = :bvi, body_en = :ben,
                               valid_from = :from, requires_reconsent = :rc, version = version + 1
                         where tenant_id = :t and id = :id and version = :ver and status = 'DRAFT'""")
                .param("t", tenant).param("id", id).param("ver", version).param("tvi", titleVi).param("ten", titleEn)
                .param("bvi", bodyVi).param("ben", bodyEn).param("from", validFrom).param("rc", reconsent)
                .update();
    }

    public int publish(UUID tenant, UUID id, int version, UUID user) {
        return db.jdbc().sql("""
                        update saas.consent_notice set status = 'PUBLISHED', published_at = now(), published_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id and version = :ver and status = 'DRAFT'""")
                .param("t", tenant).param("id", id).param("ver", version).param("u", user).update();
    }

    // ------------------------------------------------------------------------------------------------- consents

    private static final String CONSENT_COLS = """
            id, subject_type, subject_id, purpose_code, notice_version, status, channel, given_at, withdrawn_at,
            expires_at, withdrawn_channel""";

    private static ConsentRow consent(ResultSet rs, int n) throws SQLException {
        return new ConsentRow(rs.getObject("id", UUID.class), rs.getString("subject_type"),
                rs.getObject("subject_id", UUID.class), rs.getString("purpose_code"), rs.getString("notice_version"),
                rs.getString("status"), rs.getString("channel"), ts(rs, "given_at"), ts(rs, "withdrawn_at"),
                ts(rs, "expires_at"), rs.getString("withdrawn_channel"));
    }

    /** The current GIVEN consent of the subject for the purpose, locked. */
    public Optional<ConsentRow> givenForUpdate(UUID tenant, String subjectType, UUID subjectId, String purpose) {
        return db.jdbc().sql("select " + CONSENT_COLS + """
                         from saas.consent_record
                        where tenant_id = :t and subject_type = :st and subject_id = :s and purpose_code = :p
                          and status = 'GIVEN' for update""")
                .param("t", tenant).param("st", subjectType).param("s", subjectId).param("p", purpose)
                .query(ConsentStore::consent).optional();
    }

    /** The consent that was valid at {@code asOf} (given before it, not withdrawn / expired by then). */
    public Optional<ConsentRow> validAt(UUID tenant, String subjectType, UUID subjectId, String purpose, Instant asOf) {
        return db.jdbc().sql("select " + CONSENT_COLS + """
                         from saas.consent_record
                        where tenant_id = :t and subject_type = :st and subject_id = :s and purpose_code = :p
                          and given_at <= :at
                          and (withdrawn_at is null or withdrawn_at > :at)
                          and (expires_at is null or expires_at > :at)
                        order by given_at desc limit 1""")
                .param("t", tenant).param("st", subjectType).param("s", subjectId).param("p", purpose)
                .param("at", Timestamp.from(asOf))
                .query(ConsentStore::consent).optional();
    }

    public List<ConsentRow> ofSubject(UUID tenant, String subjectType, UUID subjectId) {
        return db.jdbc().sql("select " + CONSENT_COLS + """
                         from saas.consent_record where tenant_id = :t and subject_type = :st and subject_id = :s
                        order by purpose_code, given_at desc""")
                .param("t", tenant).param("st", subjectType).param("s", subjectId).query(ConsentStore::consent).list();
    }

    /** The register for the DPO: filtered by purpose and / or status, newest first. */
    public List<ConsentRow> register(UUID tenant, String purpose, String status, int limit) {
        return db.jdbc().sql("select " + CONSENT_COLS + " from saas.consent_record where tenant_id = :t"
                        + (purpose == null ? "" : " and purpose_code = :p")
                        + (status == null ? "" : " and status = :s")
                        + " order by coalesce(withdrawn_at, given_at) desc limit :n")
                .param("t", tenant).param("p", purpose).param("s", status).param("n", limit)
                .query(ConsentStore::consent).list();
    }

    public UUID insertGiven(UUID tenant, String subjectType, UUID subjectId, String purpose, String noticeVersion,
            String channel, Instant at, Instant expiresAt, UUID user) {
        return db.jdbc().sql("""
                        insert into saas.consent_record (tenant_id, subject_type, subject_id, purpose_code,
                               notice_version, status, channel, given_at, expires_at, recorded_by)
                        values (:t, :st, :s, :p, :v, 'GIVEN', :ch, :at, :exp, :u) returning id""")
                .param("t", tenant).param("st", subjectType).param("s", subjectId).param("p", purpose)
                .param("v", noticeVersion).param("ch", channel).param("at", Timestamp.from(at))
                .param("exp", expiresAt == null ? null : Timestamp.from(expiresAt)).param("u", user)
                .query(UUID.class).single();
    }

    public void withdraw(UUID tenant, UUID id, String channel, Instant at) {
        db.jdbc().sql("""
                        update saas.consent_record set status = 'WITHDRAWN', withdrawn_at = :at, withdrawn_channel = :ch
                         where tenant_id = :t and id = :id and status = 'GIVEN'""")
                .param("t", tenant).param("id", id).param("ch", channel).param("at", Timestamp.from(at)).update();
    }

    /** A newer consent (new notice version) replaces the current one: the old row ends at {@code at}. */
    public void supersede(UUID tenant, UUID id, Instant at) {
        db.jdbc().sql("""
                        update saas.consent_record set status = 'EXPIRED', expires_at = :at
                         where tenant_id = :t and id = :id and status = 'GIVEN'""")
                .param("t", tenant).param("id", id).param("at", Timestamp.from(at)).update();
    }
}
