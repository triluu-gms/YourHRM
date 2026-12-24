package vn.yourhrm.recruitment.internal.pipeline;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Pipeline templates and their typed, ordered stages (BR-REC-027). One ACTIVE default template per tenant; when a
 * tenant has none, the built-in default (NEW → SCREENING → INTERVIEW → OFFER → PREBOARDING → HIRED, plus REJECTED and
 * WITHDRAWN) is created on first use. A template must keep at least one NEW, one HIRED, one REJECTED and one WITHDRAWN
 * stage. Stages are never deleted once an application used them (they are deactivated instead).
 *
 * <p>The effective pipeline of an opening is its template ({@code job_opening.pipeline_template_id}, else the default)
 * plus the stages the recruiter added to that opening only, ordered by {@code seq}.
 */
@Service
public class PipelineTemplateService {

    /** Stage types (DDL {@code pipeline_stage_type_ck}). */
    public static final Set<String> STAGE_TYPES = Set.of("NEW", "SCREENING", "ASSESSMENT", "INTERVIEW", "OFFER",
            "PREBOARDING", "HIRED", "REJECTED", "WITHDRAWN");
    static final Set<String> REQUIRED_TYPES = Set.of("NEW", "HIRED", "REJECTED", "WITHDRAWN");
    static final String DEFAULT_CODE = "DEFAULT";

    public record StageView(UUID id, UUID templateId, UUID jobOpeningId, int seq, String code, String nameVi,
            String nameEn, String stageType, boolean active, int version) {
    }

    public record TemplateView(UUID id, String code, String name, boolean isDefault, String status, int version,
            List<StageView> stages) {
    }

    public record StageInput(String code, String nameVi, String nameEn, String stageType, Integer seq) {
    }

    private final RecDb db;

    public PipelineTemplateService(RecDb db) {
        this.db = db;
    }

    // ------------------------------------------------------------------------------------------------ templates

    @RecTransactional
    public List<TemplateView> list() {
        ensureDefault();
        List<Map<String, Object>> rows = db.jdbc().sql("""
                select id, code, name, is_default, status, version from rec.pipeline_template
                 order by is_default desc, code""").query().listOfRows();
        Map<UUID, List<StageView>> stages = stagesOfTemplates(rows.stream().map(r -> (UUID) r.get("id")).toList());
        return rows.stream().map(r -> template(r, stages.getOrDefault((UUID) r.get("id"), List.of()))).toList();
    }

    @RecTransactional
    public TemplateView get(UUID id) {
        ensureDefault();
        return find(id).orElseThrow(() -> ApiException.notFound("Pipeline template", id));
    }

    @RecTransactional
    public TemplateView create(String code, String name, boolean isDefault, List<StageInput> stages) {
        requireStages(stages);
        if (exists("select 1 from rec.pipeline_template where code = :c", Map.of("c", code))) {
            throw ApiException.conflict("duplicate-code", "Pipeline template " + code + " already exists");
        }
        ensureDefault();
        UUID id = Ids.newId();
        if (isDefault) {
            clearDefault();
        }
        db.jdbc().sql("""
                insert into rec.pipeline_template (tenant_id, id, code, name, is_default, created_by, updated_by)
                values (:t, :id, :code, :name, :def, :u, :u)""")
                .param("t", tenant()).param("id", id).param("code", code).param("name", name)
                .param("def", isDefault).param("u", user()).update();
        int seq = 10;
        for (StageInput s : stages) {
            insertStage(id, null, s.seq() == null ? seq : s.seq(), s);
            seq += 10;
        }
        return get(id);
    }

    @RecTransactional
    public TemplateView update(UUID id, String name, Boolean isDefault, String status, int version) {
        TemplateView t = get(id);
        if (t.version() != version) {
            throw stale();
        }
        boolean def = isDefault == null ? t.isDefault() : isDefault;
        String st = status == null ? t.status() : status;
        if (!Set.of("ACTIVE", "INACTIVE").contains(st)) {
            throw ApiException.unprocessable("invalid-status", "Status must be ACTIVE or INACTIVE");
        }
        if (t.isDefault() && (!def || "INACTIVE".equals(st))) {
            throw ApiException.unprocessable("default-required",
                    "Make another template the default before changing this one");
        }
        if (def && !t.isDefault()) {
            clearDefault();
        }
        db.jdbc().sql("""
                update rec.pipeline_template set name = coalesce(:name, name), is_default = :def, status = :st,
                       version = version + 1, updated_by = :u
                 where id = :id and version = :v""")
                .param("name", name).param("def", def).param("st", st).param("u", user()).param("id", id)
                .param("v", version).update();
        return get(id);
    }

    /** Adds a stage to a template. */
    @RecTransactional
    public StageView addTemplateStage(UUID templateId, StageInput s) {
        get(templateId);
        return insertStage(templateId, null, s.seq() == null ? nextSeq(templateId, null) : s.seq(), s);
    }

    /** Adds a stage to one opening only (BR-REC-027: "the recruiter may add stages per opening"). */
    @RecTransactional
    public StageView addOpeningStage(UUID openingId, StageInput s) {
        if (!exists("select 1 from rec.job_opening where id = :id", Map.of("id", openingId))) {
            throw ApiException.notFound("Job opening", openingId);
        }
        if (s.stageType() != null && REQUIRED_TYPES.contains(s.stageType())) {
            throw ApiException.unprocessable("stage-type-not-addable",
                    "NEW, HIRED, REJECTED and WITHDRAWN stages come from the template");
        }
        return insertStage(null, openingId, s.seq() == null ? nextSeq(null, openingId) : s.seq(), s);
    }

    /** Renames, reorders or (de)activates a stage. A required stage type keeps at least one active stage. */
    @RecTransactional
    public StageView updateStage(UUID stageId, String nameVi, String nameEn, Integer seq, Boolean active,
            int version) {
        StageView s = stage(stageId).orElseThrow(() -> ApiException.notFound("Pipeline stage", stageId));
        if (s.version() != version) {
            throw stale();
        }
        if (Boolean.FALSE.equals(active) && s.active() && s.templateId() != null
                && REQUIRED_TYPES.contains(s.stageType())) {
            Integer others = db.jdbc().sql("""
                    select count(*) from rec.pipeline_stage where pipeline_template_id = :t and stage_type = :type
                       and is_active and id <> :id""")
                    .param("t", s.templateId()).param("type", s.stageType()).param("id", stageId)
                    .query(Integer.class).single();
            if (others == 0) {
                throw ApiException.unprocessable("required-stage",
                        "A template keeps at least one active " + s.stageType() + " stage");
            }
        }
        db.jdbc().sql("""
                update rec.pipeline_stage set name_vi = coalesce(:vi, name_vi), name_en = coalesce(:en, name_en),
                       seq = coalesce(:seq, seq), is_active = coalesce(:active, is_active), version = version + 1,
                       updated_by = :u
                 where id = :id and version = :v""")
                .param("vi", nameVi).param("en", nameEn).param("seq", seq == null ? null : seq.shortValue())
                .param("active", active).param("u", user()).param("id", stageId).param("v", version).update();
        return stage(stageId).orElseThrow();
    }

    // ------------------------------------------------------------------------------------------------ openings

    /** The active stages of the opening's effective pipeline, in order. */
    @RecTransactional
    public List<StageView> openingPipeline(UUID openingId) {
        List<Map<String, Object>> op = db.jdbc().sql("select pipeline_template_id from rec.job_opening where id = :id")
                .param("id", openingId).query().listOfRows();
        if (op.isEmpty()) {
            throw ApiException.notFound("Job opening", openingId);
        }
        UUID template = (UUID) op.getFirst().get("pipeline_template_id");
        UUID effective = template != null ? template : ensureDefault();
        return db.jdbc().sql("""
                select id, pipeline_template_id, job_opening_id, seq, code, name_vi, name_en, stage_type, is_active,
                       version
                  from rec.pipeline_stage
                 where (pipeline_template_id = :t or job_opening_id = :o) and is_active
                 order by seq, job_opening_id nulls first, code""")
                .param("t", effective).param("o", openingId).query(PipelineTemplateService::stage).list();
    }

    /** The first active stage of {@code type} in the opening's pipeline. */
    public StageView stageOfType(UUID openingId, String type) {
        return openingPipeline(openingId).stream().filter(s -> s.stageType().equals(type)).findFirst()
                .orElseThrow(() -> ApiException.unprocessable("no-stage-of-type",
                        "The opening's pipeline has no active " + type + " stage"));
    }

    /** The id of the default template, created from the built-in stages when the tenant has none. */
    @RecTransactional
    public UUID ensureDefault() {
        Optional<UUID> existing = db.jdbc().sql("""
                select id from rec.pipeline_template where is_default and status = 'ACTIVE'""")
                .query(UUID.class).optional();
        if (existing.isPresent()) {
            return existing.get();
        }
        Optional<UUID> byCode = db.jdbc().sql("select id from rec.pipeline_template where code = :c")
                .param("c", DEFAULT_CODE).query(UUID.class).optional();
        if (byCode.isPresent()) {
            db.jdbc().sql("""
                    update rec.pipeline_template set is_default = true, status = 'ACTIVE', version = version + 1
                     where id = :id""").param("id", byCode.get()).update();
            return byCode.get();
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                insert into rec.pipeline_template (tenant_id, id, code, name, is_default, created_by, updated_by)
                values (:t, :id, :code, 'Quy trình mặc định', true, :u, :u)""")
                .param("t", tenant()).param("id", id).param("code", DEFAULT_CODE).param("u", user()).update();
        int seq = 10;
        for (StageInput s : builtInStages()) {
            insertStage(id, null, seq, s);
            seq += 10;
        }
        return id;
    }

    static List<StageInput> builtInStages() {
        return List.of(
                new StageInput("NEW", "Mới ứng tuyển", "New", "NEW", null),
                new StageInput("SCREENING", "Sàng lọc hồ sơ", "Screening", "SCREENING", null),
                new StageInput("INTERVIEW", "Phỏng vấn", "Interview", "INTERVIEW", null),
                new StageInput("OFFER", "Đề nghị tuyển dụng", "Offer", "OFFER", null),
                new StageInput("PREBOARDING", "Chuẩn bị nhận việc", "Pre-boarding", "PREBOARDING", null),
                new StageInput("HIRED", "Đã tuyển", "Hired", "HIRED", null),
                new StageInput("REJECTED", "Không đạt", "Rejected", "REJECTED", null),
                new StageInput("WITHDRAWN", "Ứng viên rút hồ sơ", "Withdrawn", "WITHDRAWN", null));
    }

    // ------------------------------------------------------------------------------------------------ helpers

    Optional<StageView> stage(UUID id) {
        return db.jdbc().sql("""
                select id, pipeline_template_id, job_opening_id, seq, code, name_vi, name_en, stage_type, is_active,
                       version
                  from rec.pipeline_stage where id = :id""").param("id", id)
                .query(PipelineTemplateService::stage).optional();
    }

    private Optional<TemplateView> find(UUID id) {
        return db.jdbc().sql("select id, code, name, is_default, status, version from rec.pipeline_template where id = :id")
                .param("id", id).query().listOfRows().stream().findFirst()
                .map(r -> template(r, stagesOfTemplates(List.of(id)).getOrDefault(id, List.of())));
    }

    private Map<UUID, List<StageView>> stagesOfTemplates(Collection<UUID> ids) {
        Map<UUID, List<StageView>> out = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        db.jdbc().sql("""
                select id, pipeline_template_id, job_opening_id, seq, code, name_vi, name_en, stage_type, is_active,
                       version
                  from rec.pipeline_stage where pipeline_template_id in (:ids) order by seq, code""")
                .param("ids", List.copyOf(ids)).query(PipelineTemplateService::stage).list()
                .forEach(s -> out.computeIfAbsent(s.templateId(), k -> new ArrayList<>()).add(s));
        return out;
    }

    private StageView insertStage(UUID templateId, UUID openingId, int seq, StageInput s) {
        if (s.code() == null || !s.code().matches("^[A-Z0-9_]{1,40}$")) {
            throw ApiException.unprocessable("invalid-stage-code", "Stage code must be 1-40 of A-Z, 0-9, _");
        }
        if (s.stageType() == null || !STAGE_TYPES.contains(s.stageType())) {
            throw ApiException.unprocessable("invalid-stage-type", "Unknown stage type " + s.stageType());
        }
        if (s.nameVi() == null || s.nameVi().isBlank()) {
            throw ApiException.unprocessable("stage-name-required", "The Vietnamese stage name is required");
        }
        boolean dup = templateId != null
                ? exists("select 1 from rec.pipeline_stage where pipeline_template_id = :o and code = :c",
                        Map.of("o", templateId, "c", s.code()))
                : exists("select 1 from rec.pipeline_stage where job_opening_id = :o and code = :c",
                        Map.of("o", openingId, "c", s.code()));
        if (dup) {
            throw ApiException.conflict("duplicate-stage-code", "Stage " + s.code() + " already exists");
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                insert into rec.pipeline_stage (tenant_id, id, pipeline_template_id, job_opening_id, seq, code, name_vi,
                       name_en, stage_type, created_by, updated_by)
                values (:t, :id, :tpl, :op, :seq, :code, :vi, :en, :type, :u, :u)""")
                .param("t", tenant()).param("id", id).param("tpl", templateId).param("op", openingId)
                .param("seq", (short) seq).param("code", s.code()).param("vi", s.nameVi()).param("en", s.nameEn())
                .param("type", s.stageType()).param("u", user()).update();
        return stage(id).orElseThrow();
    }

    private int nextSeq(UUID templateId, UUID openingId) {
        Integer max = db.jdbc().sql("""
                select coalesce(max(seq), 0) from rec.pipeline_stage
                 where pipeline_template_id = :t or job_opening_id = :o""")
                .param("t", templateId).param("o", openingId).query(Integer.class).single();
        return max + 10;
    }

    private void clearDefault() {
        db.jdbc().sql("update rec.pipeline_template set is_default = false, version = version + 1 where is_default")
                .update();
    }

    private static void requireStages(List<StageInput> stages) {
        Set<String> types = new HashSet<>();
        if (stages != null) {
            stages.forEach(s -> types.add(s.stageType()));
        }
        if (!types.containsAll(REQUIRED_TYPES)) {
            throw ApiException.unprocessable("required-stages",
                    "A pipeline needs at least one NEW, HIRED, REJECTED and WITHDRAWN stage");
        }
    }

    private boolean exists(String sql, Map<String, ?> params) {
        return !db.jdbc().sql(sql).params(params).query().listOfRows().isEmpty();
    }

    private static TemplateView template(Map<String, Object> r, List<StageView> stages) {
        return new TemplateView((UUID) r.get("id"), (String) r.get("code"), (String) r.get("name"),
                (Boolean) r.get("is_default"), (String) r.get("status"), ((Number) r.get("version")).intValue(),
                stages);
    }

    private static StageView stage(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new StageView(rs.getObject("id", UUID.class), rs.getObject("pipeline_template_id", UUID.class),
                rs.getObject("job_opening_id", UUID.class), rs.getInt("seq"), rs.getString("code"),
                rs.getString("name_vi"), rs.getString("name_en"), rs.getString("stage_type"),
                rs.getBoolean("is_active"), rs.getInt("version"));
    }

    static ApiException stale() {
        return ApiException.conflict("stale-version", "The record was changed by someone else; reload and retry");
    }

    static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    static UUID user() {
        return TenantContext.current().userAccountId();
    }
}
