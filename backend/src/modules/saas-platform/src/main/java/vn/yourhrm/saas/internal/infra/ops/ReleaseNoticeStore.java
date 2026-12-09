package vn.yourhrm.saas.internal.infra.ops;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.SaasDb;

/** Release notes and maintenance notices ({@code saas.release_notice}, global): operators write, tenants read. */
@Repository
public class ReleaseNoticeStore {

    public record Notice(UUID id, String kind, String versionLabel, String titleVi, String titleEn, String bodyVi,
            String bodyEn, Instant startsAt, Instant endsAt, String status, @JsonRawValue String warnings,
            String shortNoticeReason, Instant publishedAt, UUID publishedBy, Instant createdAt, UUID createdBy) {
    }

    private static final String COLUMNS = """
            id, kind, version_label, title_vi, title_en, body_vi, body_en, starts_at, ends_at, status, warnings::text,
            short_notice_reason, published_at, published_by, created_at, created_by""";

    private final PlatformDb platform;
    private final SaasDb saas;

    public ReleaseNoticeStore(PlatformDb platform, SaasDb saas) {
        this.platform = platform;
        this.saas = saas;
    }

    public UUID insert(String kind, String versionLabel, String titleVi, String titleEn, String bodyVi, String bodyEn,
            Instant startsAt, Instant endsAt, String warningsJson, UUID operator) {
        return platform.jdbc().sql("""
                        insert into saas.release_notice (kind, version_label, title_vi, title_en, body_vi, body_en,
                               starts_at, ends_at, warnings, created_by)
                        values (:k, :v, :tv, :te, :bv, :be, :s, :e, cast(:w as jsonb), :op) returning id""")
                .param("k", kind).param("v", versionLabel).param("tv", titleVi).param("te", titleEn)
                .param("bv", bodyVi).param("be", bodyEn).param("s", Timestamp.from(startsAt))
                .param("e", endsAt == null ? null : Timestamp.from(endsAt)).param("w", warningsJson)
                .param("op", operator).query(UUID.class).single();
    }

    public Optional<Notice> find(UUID id, boolean forUpdate) {
        return platform.jdbc().sql("select " + COLUMNS + " from saas.release_notice where id = :id"
                        + (forUpdate ? " for update" : ""))
                .param("id", id).query(ReleaseNoticeStore::row).optional();
    }

    public List<Notice> all(int limit) {
        return platform.jdbc().sql("select " + COLUMNS + " from saas.release_notice order by starts_at desc limit :n")
                .param("n", limit).query(ReleaseNoticeStore::row).list();
    }

    public void publish(UUID id, String warningsJson, String shortNoticeReason, UUID operator) {
        platform.jdbc().sql("""
                        update saas.release_notice set status = 'PUBLISHED', published_at = now(), published_by = :op,
                               warnings = cast(:w as jsonb), short_notice_reason = :r
                         where id = :id""")
                .param("op", operator).param("w", warningsJson).param("r", shortNoticeReason).param("id", id).update();
    }

    public void cancel(UUID id) {
        platform.jdbc().sql("update saas.release_notice set status = 'CANCELLED', cancelled_at = now() where id = :id")
                .param("id", id).update();
    }

    /** True when the notice exists and is published (only those can be acknowledged). */
    public boolean isPublished(UUID id) {
        return saas.jdbc().sql("select count(*) from saas.release_notice where id = :id and status = 'PUBLISHED'")
                .param("id", id).query(Integer.class).single() > 0;
    }

    /** Tenant side: the notices this user acknowledged (US-SAAS-073). */
    public List<UUID> acknowledged(UUID tenant, UUID user) {
        return saas.jdbc().sql("""
                        select notice_id from saas.release_notice_ack
                         where tenant_id = :t and user_account_id = :u order by acknowledged_at""")
                .param("t", tenant).param("u", user).query(UUID.class).list();
    }

    /** Idempotent: acknowledging twice keeps the first time. */
    public void acknowledge(UUID tenant, UUID notice, UUID user) {
        saas.jdbc().sql("""
                        insert into saas.release_notice_ack (tenant_id, notice_id, user_account_id)
                        values (:t, :n, :u) on conflict (tenant_id, user_account_id, notice_id) do nothing""")
                .param("t", tenant).param("n", notice).param("u", user).update();
    }

    /** Tenant side: published notices still relevant (maintenance not over; release notes of the last 90 days). */
    public List<Notice> current() {
        return saas.jdbc().sql("select " + COLUMNS + """
                         from saas.release_notice
                        where status = 'PUBLISHED'
                          and ((kind = 'MAINTENANCE' and ends_at > now())
                            or (kind = 'RELEASE_NOTE' and starts_at > now() - interval '90 days'))
                        order by starts_at""")
                .query(ReleaseNoticeStore::row).list();
    }

    private static Notice row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        Timestamp ends = rs.getTimestamp(9);
        Timestamp pub = rs.getTimestamp(13);
        return new Notice(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getTimestamp(8).toInstant(),
                ends == null ? null : ends.toInstant(), rs.getString(10), rs.getString(11), rs.getString(12),
                pub == null ? null : pub.toInstant(), rs.getObject(14, UUID.class), rs.getTimestamp(15).toInstant(),
                rs.getObject(16, UUID.class));
    }
}
