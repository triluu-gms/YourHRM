package vn.yourhrm.saas.internal.infra.masterdata;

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

/** {@code saas.master_data_release} (US-SAAS-014/015), platform pool only. */
@Repository
public class MasterDataReleaseStore {

    public record ReleaseRow(UUID id, Long releaseNo, String title, LocalDate effectiveDate, String noticeVi,
            String noticeEn, String content, String status, UUID createdBy, String createdByName, Instant createdAt,
            Instant submittedAt, UUID reviewedBy, Instant reviewedAt, String reviewNote, UUID publishedBy,
            Instant publishedAt, String contentSha256, String itemCounts, String lastError, Instant lastAttemptAt,
            int version) {
    }

    private static final String COLUMNS = """
            id, release_no, title, effective_date, notice_vi, notice_en, content::text, status, created_by,
            created_by_display, created_at, submitted_at, reviewed_by, reviewed_at, review_note, published_by,
            published_at, content_sha256, item_counts::text, last_error, last_attempt_at, version""";

    private final PlatformDb db;

    public MasterDataReleaseStore(PlatformDb db) {
        this.db = db;
    }

    public UUID insert(String title, LocalDate effectiveDate, String noticeVi, String noticeEn, String content,
            UUID by, String byName) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into saas.master_data_release (id, title, effective_date, notice_vi, notice_en, content,
                               created_by, created_by_display)
                        values (:id, :title, :eff, :vi, :en, cast(:content as jsonb), :by, :name)""")
                .param("id", id).param("title", title).param("eff", effectiveDate).param("vi", noticeVi)
                .param("en", noticeEn).param("content", content).param("by", by).param("name", byName)
                .update();
        return id;
    }

    public Optional<ReleaseRow> find(UUID id, boolean forUpdate) {
        return db.jdbc().sql("select " + COLUMNS + " from saas.master_data_release where id = :id"
                        + (forUpdate ? " for update" : ""))
                .param("id", id).query(MasterDataReleaseStore::row).optional();
    }

    public List<ReleaseRow> list(String status) {
        return db.jdbc().sql("select " + COLUMNS + """
                         from saas.master_data_release where (cast(:s as text) is null or status = :s)
                        order by coalesce(release_no, 0) desc, created_at desc""")
                .param("s", status).query(MasterDataReleaseStore::row).list();
    }

    public void updateDraft(UUID id, String title, LocalDate effectiveDate, String noticeVi, String noticeEn,
            String content) {
        db.jdbc().sql("""
                        update saas.master_data_release
                           set title = :title, effective_date = :eff, notice_vi = :vi, notice_en = :en,
                               content = cast(:content as jsonb), version = version + 1
                         where id = :id and status = 'DRAFT'""")
                .param("id", id).param("title", title).param("eff", effectiveDate).param("vi", noticeVi)
                .param("en", noticeEn).param("content", content).update();
    }

    public void submit(UUID id) {
        db.jdbc().sql("""
                        update saas.master_data_release set status = 'IN_REVIEW', submitted_at = now(),
                               reviewed_by = null, reviewed_at = null, version = version + 1
                         where id = :id and status = 'DRAFT'""").param("id", id).update();
    }

    public void review(UUID id, String status, UUID reviewer, String note) {
        db.jdbc().sql("""
                        update saas.master_data_release set status = :s, reviewed_by = :r, reviewed_at = now(),
                               review_note = :n, version = version + 1
                         where id = :id and status = 'IN_REVIEW'""")
                .param("s", status).param("r", "DRAFT".equals(status) ? null : reviewer).param("n", note)
                .param("id", id).update();
    }

    public void withdraw(UUID id) {
        db.jdbc().sql("""
                        update saas.master_data_release set status = 'WITHDRAWN', version = version + 1
                         where id = :id and status in ('DRAFT', 'IN_REVIEW', 'APPROVED')""").param("id", id).update();
    }

    public long maxReleaseNo() {
        Long n = db.jdbc().sql("select coalesce(max(release_no), 0) from saas.master_data_release").query(Long.class).single();
        return n == null ? 0 : n;
    }

    public void published(UUID id, long releaseNo, UUID by, Instant at, String sha, String counts) {
        db.jdbc().sql("""
                        update saas.master_data_release
                           set status = 'PUBLISHED', release_no = :no, published_by = :by, published_at = :at,
                               content_sha256 = :sha, item_counts = cast(:counts as jsonb), last_error = null,
                               last_attempt_at = now(), version = version + 1
                         where id = :id and status = 'APPROVED'""")
                .param("no", releaseNo).param("by", by).param("at", Timestamp.from(at)).param("sha", sha)
                .param("counts", counts).param("id", id).update();
    }

    public void loadFailed(UUID id, String error) {
        db.jdbc().sql("""
                        update saas.master_data_release set last_error = :e, last_attempt_at = now()
                         where id = :id and status = 'APPROVED'""")
                .param("e", error == null ? "unknown error" : error.length() > 2000 ? error.substring(0, 2000) : error)
                .param("id", id).update();
    }

    private static ReleaseRow row(ResultSet rs, int n) throws SQLException {
        return new ReleaseRow(rs.getObject(1, UUID.class), (Long) rs.getObject(2), rs.getString(3),
                rs.getObject(4, LocalDate.class), rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8),
                rs.getObject(9, UUID.class), rs.getString(10), instant(rs.getTimestamp(11)),
                instant(rs.getTimestamp(12)), rs.getObject(13, UUID.class), instant(rs.getTimestamp(14)),
                rs.getString(15), rs.getObject(16, UUID.class), instant(rs.getTimestamp(17)), rs.getString(18),
                rs.getString(19), rs.getString(20), instant(rs.getTimestamp(21)), rs.getInt(22));
    }

    private static Instant instant(Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }
}
