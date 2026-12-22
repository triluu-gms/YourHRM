package vn.yourhrm.recruitment.internal.pipeline;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.pipeline.ApplicationStages.Moved;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Reading and processing applications (BR-REC-026..032): lists and details limited by {@link ApplicationVisibility},
 * stage moves / reject / withdraw / hold through {@link ApplicationStages} after a data-scope check of
 * {@code rec.application.manage}, and the stage history with the time spent in each stage (BR-REC-031).
 */
@Service
public class ApplicationService {

    public record StageRef(UUID id, String code, String nameVi, String nameEn, String stageType) {
    }

    public record ApplicationView(UUID id, UUID candidateId, String candidateName, UUID openingId, String openingCode,
            String openingTitle, UUID requisitionId, String sourceChannel, String status, StageRef stage,
            boolean knockoutFlag, List<Map<String, Object>> screeningAnswers, String rejectionReasonCode,
            String withdrawalReasonCode, UUID decidedBy, boolean internal, String preboardingStatus,
            Instant appliedAt, Instant closedAt, Instant hiredAt, int version) {
    }

    public record ApplicationPage(List<ApplicationView> items, boolean hasMore) {
    }

    public record HistoryEntry(UUID id, StageRef fromStage, StageRef toStage, String fromStatus, String toStatus,
            String reasonCode, UUID changedBy, Instant changedAt, boolean bulk, Long secondsInStage) {
    }

    public record ListQuery(UUID openingId, UUID candidateId, UUID stageId, String status, Boolean knockout,
            String source, int limit, int offset) {
    }

    private final RecDb db;
    private final ApplicationVisibility visibility;
    private final ApplicationStages stages;
    private final JsonMapper json;

    public ApplicationService(RecDb db, ApplicationVisibility visibility, ApplicationStages stages, JsonMapper json) {
        this.db = db;
        this.visibility = visibility;
        this.stages = stages;
        this.json = json;
    }

    // ------------------------------------------------------------------------------------------------ read

    /** Applications in the caller's {@code rec.application.view} scope ({@code assignedOnly}: assigned openings). */
    @RecTransactional(readOnly = true)
    public ApplicationPage list(ListQuery q, boolean assignedOnly) {
        SqlFragment vis = assignedOnly ? visibility.assigned()
                : visibility.scoped(RecruitmentPermissions.APPLICATION_VIEW);
        List<String> where = new ArrayList<>(List.of(vis.sql()));
        Map<String, Object> p = new LinkedHashMap<>(vis.params());
        if (q.openingId() != null) {
            where.add("a.job_opening_id = :opening");
            p.put("opening", q.openingId());
        }
        if (q.candidateId() != null) {
            where.add("a.candidate_id = :cand");
            p.put("cand", q.candidateId());
        }
        if (q.stageId() != null) {
            where.add("a.current_stage_id = :stage");
            p.put("stage", q.stageId());
        }
        if (q.status() != null) {
            where.add("a.status = :status");
            p.put("status", q.status());
        }
        if (q.knockout() != null) {
            where.add("a.knockout_flag = :ko");
            p.put("ko", q.knockout());
        }
        if (q.source() != null) {
            where.add("a.source_channel = :src");
            p.put("src", q.source());
        }
        int limit = Math.clamp(q.limit(), 1, 500);
        p.put("lim", limit + 1);
        p.put("off", Math.max(0, q.offset()));
        List<ApplicationView> rows = db.jdbc().sql(SELECT + " where " + String.join(" and ", where)
                + " order by a.applied_at desc, a.id limit :lim offset :off").params(p).query(this::view).list();
        boolean more = rows.size() > limit;
        return new ApplicationPage(more ? rows.subList(0, limit) : rows, more);
    }

    /** One application the caller may see (scoped or assigned), else 404. */
    @RecTransactional(readOnly = true)
    public ApplicationView get(UUID id, boolean assignedOnly) {
        SqlFragment vis = assignedOnly ? visibility.assigned() : visibility.viewable();
        return db.jdbc().sql(SELECT + " where a.id = :id and " + vis.sql()).params(vis.params()).param("id", id)
                .query(this::view).optional().orElseThrow(() -> ApiException.notFound("Application", id));
    }

    /** The stage history in order, with the seconds spent in each stage until the next change (BR-REC-031). */
    @RecTransactional(readOnly = true)
    public List<HistoryEntry> history(UUID id, boolean assignedOnly) {
        get(id, assignedOnly);
        return db.jdbc().sql("""
                select h.id, h.from_status, h.to_status, h.reason_code, h.changed_by, h.changed_at, h.is_bulk,
                       fs.id fs_id, fs.code fs_code, fs.name_vi fs_vi, fs.name_en fs_en, fs.stage_type fs_type,
                       ts.id ts_id, ts.code ts_code, ts.name_vi ts_vi, ts.name_en ts_en, ts.stage_type ts_type,
                       extract(epoch from (lead(h.changed_at) over (order by h.changed_at, h.id) - h.changed_at))::bigint
                         as secs
                  from rec.stage_history h
                  left join rec.pipeline_stage fs on fs.id = h.from_stage_id
                  left join rec.pipeline_stage ts on ts.id = h.to_stage_id
                 where h.application_id = :id
                 order by h.changed_at, h.id""").param("id", id)
                .query((rs, n) -> {
                    long raw = rs.getLong("secs");
                    Long secs = rs.wasNull() ? null : raw;
                    return new HistoryEntry(rs.getObject("id", UUID.class), stage(rs, "fs_"), stage(rs, "ts_"),
                            rs.getString("from_status"), rs.getString("to_status"), rs.getString("reason_code"),
                            rs.getObject("changed_by", UUID.class), rs.getTimestamp("changed_at").toInstant(),
                            rs.getBoolean("is_bulk"), secs);
                }).list();
    }

    // ------------------------------------------------------------------------------------------------ actions

    @RecTransactional
    public ApplicationView move(UUID id, UUID stageId, String reasonCode, Integer version, boolean bulk) {
        requireManageable(id, version);
        stages.moveTo(id, stageId, reasonCode, PipelineTemplateService.user(), bulk);
        return get(id, false);
    }

    @RecTransactional
    public ApplicationView reject(UUID id, String reasonCode, Integer version, boolean bulk) {
        requireManageable(id, version);
        stages.reject(id, reasonCode, PipelineTemplateService.user(), bulk);
        return get(id, false);
    }

    @RecTransactional
    public ApplicationView withdraw(UUID id, String reasonCode, Integer version, boolean bulk) {
        requireManageable(id, version);
        stages.withdraw(id, reasonCode, PipelineTemplateService.user(), bulk);
        return get(id, false);
    }

    @RecTransactional
    public ApplicationView hold(UUID id, boolean onHold, String reasonCode, Integer version) {
        requireManageable(id, version);
        stages.hold(id, onHold, reasonCode, PipelineTemplateService.user());
        return get(id, false);
    }

    @RecTransactional
    public ApplicationView reopen(UUID id, String stageType, String reasonCode, Integer version) {
        requireManageable(id, version);
        String type = stageType == null ? "SCREENING" : stageType;
        Moved m = stages.reopen(id, type, reasonCode, PipelineTemplateService.user());
        return get(m.applicationId(), false);
    }

    /** Throws 404 unless the application is in the caller's {@code rec.application.manage} scope; 409 on a stale version. */
    void requireManageable(UUID id, Integer version) {
        SqlFragment vis = visibility.scoped(RecruitmentPermissions.APPLICATION_MANAGE);
        Integer current = db.jdbc().sql("select a.version from rec.application a" + ApplicationVisibility.JOINS
                + " where a.id = :id and " + vis.sql()).params(vis.params()).param("id", id)
                .query(Integer.class).optional().orElseThrow(() -> ApiException.notFound("Application", id));
        if (version != null && version.intValue() != current) {
            throw PipelineTemplateService.stale();
        }
    }

    /** Throws 404 unless the opening's requisition is in the caller's {@code rec.application.manage} scope. */
    @RecTransactional(readOnly = true)
    public void requireOpeningManageable(UUID openingId) {
        SqlFragment vis = visibility.scoped(RecruitmentPermissions.APPLICATION_MANAGE);
        boolean ok = !db.jdbc().sql("""
                select 1 from rec.job_opening o join rec.requisition r on r.id = o.requisition_id
                 where o.id = :id and\s""" + vis.sql()).params(vis.params()).param("id", openingId)
                .query().listOfRows().isEmpty();
        if (!ok) {
            throw ApiException.notFound("Job opening", openingId);
        }
    }

    // ------------------------------------------------------------------------------------------------ mapping

    static final String SELECT = """
            select a.id, a.candidate_id, c.full_name, a.job_opening_id, o.code o_code, o.title_vi, o.requisition_id,
                   a.source_channel, a.status, a.knockout_flag, a.screening_answers::text answers,
                   a.rejection_reason_code, a.withdrawal_reason_code, a.decided_by, a.is_internal,
                   a.preboarding_status, a.applied_at, a.closed_at, a.hired_at, a.version,
                   s.id s_id, s.code s_code, s.name_vi s_vi, s.name_en s_en, s.stage_type s_type
              from rec.application a
              join rec.candidate c on c.id = a.candidate_id
            """ + ApplicationVisibility.JOINS + """

              left join rec.pipeline_stage s on s.id = a.current_stage_id""";

    private ApplicationView view(ResultSet rs, int n) throws SQLException {
        List<Map<String, Object>> answers = json.readValue(rs.getString("answers"),
                new TypeReference<List<Map<String, Object>>>() { });
        return new ApplicationView(rs.getObject("id", UUID.class), rs.getObject("candidate_id", UUID.class),
                rs.getString("full_name"), rs.getObject("job_opening_id", UUID.class), rs.getString("o_code"),
                rs.getString("title_vi"), rs.getObject("requisition_id", UUID.class), rs.getString("source_channel"),
                rs.getString("status"), stage(rs, "s_"), rs.getBoolean("knockout_flag"), answers,
                rs.getString("rejection_reason_code"), rs.getString("withdrawal_reason_code"),
                rs.getObject("decided_by", UUID.class), rs.getBoolean("is_internal"),
                rs.getString("preboarding_status"), instant(rs, "applied_at"), instant(rs, "closed_at"),
                instant(rs, "hired_at"), rs.getInt("version"));
    }

    static StageRef stage(ResultSet rs, String prefix) throws SQLException {
        UUID id = rs.getObject(prefix + "id", UUID.class);
        return id == null ? null : new StageRef(id, rs.getString(prefix + "code"), rs.getString(prefix + "vi"),
                rs.getString(prefix + "en"), rs.getString(prefix + "type"));
    }

    static Instant instant(ResultSet rs, String col) throws SQLException {
        var ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }

    static Duration between(Instant a, Instant b) {
        return a == null || b == null ? null : Duration.between(a, b);
    }
}
