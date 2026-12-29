package vn.yourhrm.recruitment.internal.opening;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * {@code rec.job_opening} and {@code rec.job_posting}. An opening's data scope is its requisition's (legal entity, org
 * unit, work location), so every opening read carries them. Runs inside the caller's Recruitment transaction.
 */
@Component("recOpeningStore")
public class OpeningStore {

    public record OpeningRow(UUID id, UUID requisitionId, String code, String titleVi, String titleEn, String jdVi,
            String jdEn, String requirements, int vacancies, UUID pipelineTemplateId, String salaryDisplay,
            String visibility, UUID workLocationId, String jobLevelCode, String screeningQuestionsJson,
            String hiringTeamJson, String status, Instant openedAt, Instant closedAt, Instant createdAt,
            Instant updatedAt, int version, UUID legalEntityId, UUID orgUnitId, UUID requisitionLocationId,
            String requisitionStatus, String requisitionCode, String employmentType, BigDecimal salaryMin,
            BigDecimal salaryMax, String currencyCode) {

        /** The location the opening is advertised at: its own, else the requisition's. */
        public UUID location() {
            return workLocationId != null ? workLocationId : requisitionLocationId;
        }
    }

    public record OpeningValues(String titleVi, String titleEn, String jdVi, String jdEn, String requirements,
            int vacancies, UUID pipelineTemplateId, String salaryDisplay, String visibility, UUID workLocationId,
            String jobLevelCode, String screeningQuestionsJson, String hiringTeamJson) {
    }

    public record PostingRow(UUID id, UUID openingId, String channel, String channelDetail, String externalId,
            String url, String status, Instant publishAt, Instant expireAt, BigDecimal costAmount,
            String currencyCode, int attempts, String lastError, Instant createdAt, Instant updatedAt, int version,
            Instant nextRetryAt, int autoRetries, UUID createdBy) {

        public boolean live() {
            return List.of("DRAFT", "PUBLISHING", "PUBLISHED", "FAILED").contains(status);
        }
    }

    static final String OPENING_COLUMNS = """
            select o.id, o.requisition_id, o.code, o.title_vi, o.title_en, o.jd_vi, o.jd_en, o.requirements,
                   o.vacancies, o.pipeline_template_id, o.salary_display, o.visibility, o.work_location_id,
                   o.job_level_code, o.screening_questions::text as screening_questions,
                   o.hiring_team::text as hiring_team, o.status, o.opened_at, o.closed_at, o.created_at,
                   o.updated_at, o.version, r.legal_entity_id, r.org_unit_id, r.work_location_id as req_location_id,
                   r.status as req_status, r.code as req_code, r.employment_type, r.salary_min_amount,
                   r.salary_max_amount, r.currency_code
              from rec.job_opening o
              join rec.requisition r on r.tenant_id = o.tenant_id and r.id = o.requisition_id
            """;

    private static final String POSTING_COLUMNS = """
            select id, job_opening_id, channel, channel_detail, external_id, url, status, publish_at, expire_at,
                   cost_amount, currency_code, attempts, last_error, created_at, updated_at, version,
                   next_retry_at, auto_retries, created_by
              from rec.job_posting
            """;

    private final RecDb db;

    public OpeningStore(RecDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    // ------------------------------------------------------------------------------------------------ openings

    public UUID insertOpening(UUID requisitionId, String code, OpeningValues v) {
        Map<String, Object> p = params(v);
        p.put("t", tenant());
        p.put("req", requisitionId);
        p.put("code", code);
        p.put("u", user());
        return db.jdbc().sql("""
                        insert into rec.job_opening (tenant_id, requisition_id, code, title_vi, title_en, jd_vi, jd_en,
                               requirements, vacancies, pipeline_template_id, salary_display, visibility,
                               work_location_id, job_level_code, screening_questions, hiring_team, created_by,
                               updated_by)
                        values (:t, :req, :code, :tvi, :ten, :jvi, :jen, :reqs, :vac, :tpl, :sd, :vis, :loc, :lvl,
                                cast(:sq as jsonb), cast(:team as jsonb), :u, :u)
                        returning id""")
                .params(p).query(UUID.class).single();
    }

    public void updateOpening(UUID id, OpeningValues v) {
        Map<String, Object> p = params(v);
        p.put("t", tenant());
        p.put("id", id);
        p.put("u", user());
        db.jdbc().sql("""
                        update rec.job_opening set title_vi = :tvi, title_en = :ten, jd_vi = :jvi, jd_en = :jen,
                               requirements = :reqs, vacancies = :vac, pipeline_template_id = :tpl,
                               salary_display = :sd, visibility = :vis, work_location_id = :loc,
                               job_level_code = :lvl, screening_questions = cast(:sq as jsonb),
                               hiring_team = cast(:team as jsonb), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .params(p).update();
    }

    private static Map<String, Object> params(OpeningValues v) {
        Map<String, Object> m = new HashMap<>();
        m.put("tvi", v.titleVi());
        m.put("ten", v.titleEn());
        m.put("jvi", v.jdVi());
        m.put("jen", v.jdEn());
        m.put("reqs", v.requirements());
        m.put("vac", v.vacancies());
        m.put("tpl", v.pipelineTemplateId());
        m.put("sd", v.salaryDisplay());
        m.put("vis", v.visibility());
        m.put("loc", v.workLocationId());
        m.put("lvl", v.jobLevelCode());
        m.put("sq", v.screeningQuestionsJson());
        m.put("team", v.hiringTeamJson());
        return m;
    }

    public void setOpeningStatus(UUID id, String status) {
        db.jdbc().sql("""
                        update rec.job_opening set status = :s,
                               opened_at = case when :s = 'OPEN' then coalesce(opened_at, now()) else opened_at end,
                               closed_at = case when :s in ('FILLED','CLOSED','CANCELLED') then now()
                                                when :s = 'OPEN' then null else closed_at end,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public Optional<OpeningRow> opening(UUID id) {
        return db.jdbc().sql(OPENING_COLUMNS + " where o.tenant_id = :t and o.id = :id").param("t", tenant())
                .param("id", id).query(OpeningStore::opening).optional();
    }

    public Optional<OpeningRow> openingForUpdate(UUID id) {
        return db.jdbc().sql(OPENING_COLUMNS + " where o.tenant_id = :t and o.id = :id for update of o")
                .param("t", tenant()).param("id", id).query(OpeningStore::opening).optional();
    }

    public List<OpeningRow> openingsOf(UUID requisitionId) {
        return db.jdbc().sql(OPENING_COLUMNS + " where o.tenant_id = :t and o.requisition_id = :r order by o.created_at")
                .param("t", tenant()).param("r", requisitionId).query(OpeningStore::opening).list();
    }

    public List<OpeningRow> list(ScopePredicate scope, String status, UUID requisitionId, int limit, int offset) {
        SqlFragment f = scope.toSql(new ScopePredicate.Columns("r.legal_entity_id", "r.org_unit_id",
                "coalesce(o.work_location_id, r.work_location_id)", null), "sc");
        var spec = db.jdbc().sql(OPENING_COLUMNS + " where o.tenant_id = :t and " + f.sql()
                        + " and (cast(:st as text) is null or o.status = :st)"
                        + " and (cast(:r as uuid) is null or o.requisition_id = :r)"
                        + " order by o.created_at desc limit :lim offset :off")
                .param("t", tenant()).param("st", status).param("r", requisitionId).param("lim", limit)
                .param("off", offset);
        for (var e : f.params().entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query(OpeningStore::opening).list();
    }

    /**
     * OPEN openings with a PUBLISHED posting on {@code channel} (career site, internal board), filtered for the
     * site's search (BR-REC-014): free text on title / JD, location, org unit, job level. The free text matches
     * without diacritics or case (NFR-REC-010, {@code sys.search_key}): "ky su" finds "Kỹ sư".
     */
    public List<OpeningRow> published(String channel, List<String> visibilities, String q, UUID locationId,
            UUID orgUnitId, String jobLevel, int limit, int offset) {
        return db.jdbc().sql(OPENING_COLUMNS + """
                         where o.tenant_id = :t and o.status = 'OPEN' and o.visibility in (:vis)
                           and exists (select 1 from rec.job_posting p
                                        where p.tenant_id = o.tenant_id and p.job_opening_id = o.id
                                          and p.channel = :ch and p.status = 'PUBLISHED'
                                          and (p.expire_at is null or p.expire_at > now()))
                           and (cast(:q as text) is null
                                or sys.search_key(concat_ws(' ', o.title_vi, o.title_en, o.jd_vi, o.jd_en))
                                   like sys.search_key(:like))
                           and (cast(:loc as uuid) is null or coalesce(o.work_location_id, r.work_location_id) = :loc)
                           and (cast(:ou as uuid) is null or r.org_unit_id = :ou)
                           and (cast(:lvl as text) is null or o.job_level_code = :lvl)
                         order by o.opened_at desc nulls last, o.id limit :lim offset :off""")
                .param("t", tenant()).param("vis", visibilities).param("ch", channel).param("q", q)
                .param("like", q == null ? null : "%" + q.replace("%", "\\%").replace("_", "\\_") + "%")
                .param("loc", locationId).param("ou", orgUnitId).param("lvl", jobLevel).param("lim", limit)
                .param("off", offset)
                .query(OpeningStore::opening).list();
    }

    /** Vacancies already given to live openings of the requisition (all but CANCELLED), excluding {@code except}. */
    public int vacanciesUsed(UUID requisitionId, UUID except) {
        return db.jdbc().sql("""
                        select coalesce(sum(vacancies), 0)::int from rec.job_opening
                         where tenant_id = :t and requisition_id = :r and status <> 'CANCELLED'
                           and (cast(:x as uuid) is null or id <> :x)""")
                .param("t", tenant()).param("r", requisitionId).param("x", except).query(Integer.class).single();
    }

    // ------------------------------------------------------------------------------------------------ postings

    public UUID insertPosting(UUID openingId, String channel, String channelDetail, String externalId, String url,
            Instant publishAt, Instant expireAt, BigDecimal cost, String currency) {
        return db.jdbc().sql("""
                        insert into rec.job_posting (tenant_id, job_opening_id, channel, channel_detail, external_id,
                               url, publish_at, expire_at, cost_amount, currency_code, created_by, updated_by)
                        values (:t, :o, :ch, :det, :ext, :url, :pa, :ea, :cost, :cur, :u, :u)
                        returning id""")
                .param("t", tenant()).param("o", openingId).param("ch", channel).param("det", channelDetail)
                .param("ext", externalId).param("url", url).param("pa", ts(publishAt)).param("ea", ts(expireAt))
                .param("cost", cost).param("cur", currency).param("u", user())
                .query(UUID.class).single();
    }

    public Optional<PostingRow> posting(UUID id) {
        return db.jdbc().sql(POSTING_COLUMNS + " where tenant_id = :t and id = :id").param("t", tenant())
                .param("id", id).query(OpeningStore::posting).optional();
    }

    public Optional<PostingRow> postingForUpdate(UUID id) {
        return db.jdbc().sql(POSTING_COLUMNS + " where tenant_id = :t and id = :id for update").param("t", tenant())
                .param("id", id).query(OpeningStore::posting).optional();
    }

    public List<PostingRow> postingsOf(UUID openingId) {
        return db.jdbc().sql(POSTING_COLUMNS + " where tenant_id = :t and job_opening_id = :o order by created_at")
                .param("t", tenant()).param("o", openingId).query(OpeningStore::posting).list();
    }

    public void published(UUID id, String externalId, String url, Instant publishAt) {
        db.jdbc().sql("""
                        update rec.job_posting set status = 'PUBLISHED', external_id = coalesce(:ext, external_id),
                               url = coalesce(:url, url), publish_at = coalesce(publish_at, :pa),
                               attempts = attempts + 1, last_error = null, next_retry_at = null,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("ext", externalId).param("url", url).param("pa", ts(publishAt)).param("u", user())
                .param("t", tenant()).param("id", id).update();
    }

    /**
     * The board refused the posting. {@code nextRetryAt} schedules the automatic retry (null: none);
     * {@code autoRetries} is the count of automatic retries so far (0 after a manual publish, NFR-REC-007).
     */
    public void failed(UUID id, String error, Instant nextRetryAt, int autoRetries) {
        db.jdbc().sql("""
                        update rec.job_posting set status = 'FAILED', attempts = attempts + 1, last_error = :e,
                               next_retry_at = :nr, auto_retries = :ar, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("e", error).param("nr", ts(nextRetryAt)).param("ar", autoRetries).param("u", user())
                .param("t", tenant()).param("id", id).update();
    }

    /** No automatic retry pending any more (the opening closed, or the posting may no longer go to the board). */
    public void stopRetry(UUID id) {
        db.jdbc().sql("""
                        update rec.job_posting set next_retry_at = null, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("u", user()).param("t", tenant()).param("id", id).update();
    }

    /** FAILED board postings whose automatic retry is due (NFR-REC-007). */
    public List<PostingRow> dueForRetry(Instant now) {
        return db.jdbc().sql(POSTING_COLUMNS + """
                         where tenant_id = :t and status = 'FAILED' and next_retry_at is not null
                           and next_retry_at <= :now order by next_retry_at limit 200""")
                .param("t", tenant()).param("now", ts(now)).query(OpeningStore::posting).list();
    }

    public void setPostingStatus(UUID id, String status) {
        db.jdbc().sql("""
                        update rec.job_posting set status = :s, next_retry_at = null, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    /** PUBLISHED postings whose expiry has passed. */
    public List<PostingRow> dueToExpire() {
        return db.jdbc().sql(POSTING_COLUMNS + """
                         where tenant_id = :t and status = 'PUBLISHED' and expire_at is not null and expire_at <= now()""")
                .param("t", tenant()).query(OpeningStore::posting).list();
    }

    private static java.sql.Timestamp ts(Instant i) {
        return i == null ? null : java.sql.Timestamp.from(i);
    }

    private static OpeningRow opening(ResultSet rs, int n) throws SQLException {
        return new OpeningRow(rs.getObject("id", UUID.class), rs.getObject("requisition_id", UUID.class),
                rs.getString("code"), rs.getString("title_vi"), rs.getString("title_en"), rs.getString("jd_vi"),
                rs.getString("jd_en"), rs.getString("requirements"), rs.getInt("vacancies"),
                rs.getObject("pipeline_template_id", UUID.class), rs.getString("salary_display"),
                rs.getString("visibility"), rs.getObject("work_location_id", UUID.class),
                rs.getString("job_level_code"), rs.getString("screening_questions"), rs.getString("hiring_team"),
                rs.getString("status"), instant(rs, "opened_at"), instant(rs, "closed_at"), instant(rs, "created_at"),
                instant(rs, "updated_at"), rs.getInt("version"), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("org_unit_id", UUID.class), rs.getObject("req_location_id", UUID.class),
                rs.getString("req_status"), rs.getString("req_code"), rs.getString("employment_type"),
                rs.getBigDecimal("salary_min_amount"), rs.getBigDecimal("salary_max_amount"),
                rs.getString("currency_code"));
    }

    private static PostingRow posting(ResultSet rs, int n) throws SQLException {
        return new PostingRow(rs.getObject("id", UUID.class), rs.getObject("job_opening_id", UUID.class),
                rs.getString("channel"), rs.getString("channel_detail"), rs.getString("external_id"),
                rs.getString("url"), rs.getString("status"), instant(rs, "publish_at"), instant(rs, "expire_at"),
                rs.getBigDecimal("cost_amount"), rs.getString("currency_code"), rs.getInt("attempts"),
                rs.getString("last_error"), instant(rs, "created_at"), instant(rs, "updated_at"),
                rs.getInt("version"), instant(rs, "next_retry_at"), rs.getInt("auto_retries"),
                rs.getObject("created_by", UUID.class));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
