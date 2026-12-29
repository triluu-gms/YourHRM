package vn.yourhrm.people.internal.application.appraisal;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.internal.domain.appraisal.AppraisalForm;
import vn.yourhrm.people.internal.domain.appraisal.AppraisalForm.Competency;
import vn.yourhrm.people.internal.domain.appraisal.AppraisalForm.RatingBand;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrJson;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Appraisal templates (form, weights, competencies, rating scale with calibration guide; BR-PPL-090/094) and the KPI
 * library (BR-PPL-091). Tenant configuration: the controller requires {@code hr.appraisal.update}.
 */
@Service
public class AppraisalConfigService {

    static final Set<String> TEMPLATE_TYPES = Set.of("KPI", "OKR", "COMPETENCY", "MIXED", "PROBATION");
    static final Set<String> DIRECTIONS = Set.of("HIGHER_BETTER", "LOWER_BETTER", "TARGET");

    public record TemplateInput(String code, String name, String templateType, BigDecimal goalWeight,
            BigDecimal competencyWeight, BigDecimal scoreMax, List<Competency> competencies,
            List<RatingBand> ratingScale, Boolean active, Integer version) {
    }

    public record TemplateView(UUID id, String code, String name, String templateType, BigDecimal goalWeight,
            BigDecimal competencyWeight, BigDecimal scoreMax, List<Competency> competencies,
            List<RatingBand> ratingScale, boolean active, int version) {

        public AppraisalForm form() {
            return new AppraisalForm(goalWeight, competencyWeight, scoreMax, competencies, ratingScale);
        }
    }

    public record KpiInput(String code, String name, String description, String category, String unit,
            String direction, BigDecimal defaultWeight, Boolean active, Integer version) {
    }

    public record KpiView(UUID id, String code, String name, String description, String category, String unit,
            String direction, BigDecimal defaultWeight, boolean active, int version) {
    }

    private final HrDb db;
    private final HrJson json;

    public AppraisalConfigService(HrDb db, HrJson json) {
        this.db = db;
        this.json = json;
    }

    // ------------------------------------------------------------------------------------------------ templates

    @HrTransactional(readOnly = true)
    public List<TemplateView> templates() {
        return db.jdbc().sql("select * from hr.appraisal_template where tenant_id = :t order by code")
                .param("t", tenant()).query((rs, n) -> template(rs)).list();
    }

    @HrTransactional(readOnly = true)
    public TemplateView template(UUID id) {
        return db.jdbc().sql("select * from hr.appraisal_template where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> template(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Appraisal template", id));
    }

    @HrTransactional
    public TemplateView createTemplate(TemplateInput in) {
        TemplateInput v = validated(in);
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into hr.appraisal_template (tenant_id, id, code, name, template_type, goal_weight,
                                   competency_weight, score_max, competencies, rating_scale, is_active, created_by)
                            values (:t, :id, :code, :name, :type, :gw, :cw, :max, cast(:comp as jsonb),
                                    cast(:scale as jsonb), :active, :actor)""")
                    .param("t", tenant()).param("id", id).param("code", v.code()).param("name", v.name())
                    .param("type", v.templateType()).param("gw", v.goalWeight()).param("cw", v.competencyWeight())
                    .param("max", v.scoreMax()).param("comp", json.write(v.competencies()))
                    .param("scale", json.write(v.ratingScale())).param("active", v.active() == null || v.active())
                    .param("actor", actor()).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("duplicate-code", "Template code " + v.code() + " already exists");
        }
        return template(id);
    }

    /** A template in use by a launched cycle keeps its scoring rules: only the name and the active flag change. */
    @HrTransactional
    public TemplateView updateTemplate(UUID id, TemplateInput in) {
        TemplateView current = template(id);
        if (in.version() == null || in.version() != current.version()) {
            throw ApiException.conflict("stale-version", "The template was changed by someone else; reload it");
        }
        boolean used = db.jdbc().sql("""
                        select exists (select 1 from hr.appraisal where tenant_id = :t and template_id = :id)""")
                .param("t", tenant()).param("id", id).query(Boolean.class).single();
        TemplateInput v = validated(new TemplateInput(current.code(), in.name(), in.templateType(), in.goalWeight(),
                in.competencyWeight(), in.scoreMax(), in.competencies(), in.ratingScale(), in.active(), in.version()));
        if (used && (!v.templateType().equals(current.templateType())
                || v.goalWeight().compareTo(current.goalWeight()) != 0
                || v.competencyWeight().compareTo(current.competencyWeight()) != 0
                || v.scoreMax().compareTo(current.scoreMax()) != 0
                || !canon(v.competencies(), v.ratingScale()).equals(canon(current.competencies(),
                        current.ratingScale())))) {
            throw ApiException.conflict("template-in-use",
                    "Appraisals use this template: only its name and active flag can change; copy it instead");
        }
        db.jdbc().sql("""
                        update hr.appraisal_template set name = :name, template_type = :type, goal_weight = :gw,
                               competency_weight = :cw, score_max = :max, competencies = cast(:comp as jsonb),
                               rating_scale = cast(:scale as jsonb), is_active = :active, updated_by = :actor,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("name", v.name()).param("type", v.templateType()).param("gw", v.goalWeight())
                .param("cw", v.competencyWeight()).param("max", v.scoreMax())
                .param("comp", json.write(v.competencies())).param("scale", json.write(v.ratingScale()))
                .param("active", v.active() == null || v.active()).param("actor", actor()).param("t", tenant())
                .param("id", id).update();
        return template(id);
    }

    private TemplateInput validated(TemplateInput in) {
        String code = trim(in.code());
        String name = trim(in.name());
        String type = in.templateType() == null ? null : in.templateType().toUpperCase(Locale.ROOT);
        if (code == null || name == null) {
            throw ApiException.unprocessable("required", "Code and name are required");
        }
        if (type == null || !TEMPLATE_TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-template-type", "The template type is one of " + TEMPLATE_TYPES);
        }
        BigDecimal gw = in.goalWeight() == null ? ("COMPETENCY".equals(type) || "PROBATION".equals(type)
                ? BigDecimal.ZERO : AppraisalForm.HUNDRED) : in.goalWeight();
        BigDecimal cw = in.competencyWeight() == null ? AppraisalForm.HUNDRED.subtract(gw) : in.competencyWeight();
        BigDecimal max = in.scoreMax() == null ? BigDecimal.valueOf(5) : in.scoreMax();
        AppraisalForm form = new AppraisalForm(gw, cw, max, in.competencies(), in.ratingScale());
        List<String> errors = form.validate();
        if (!errors.isEmpty()) {
            throw ApiException.unprocessable(errors.getFirst(), "The appraisal form is invalid: " + errors,
                    Map.of("errors", errors));
        }
        return new TemplateInput(code, name, type, gw, cw, max, form.competencies(), form.ratingScale(), in.active(),
                in.version());
    }

    private TemplateView template(ResultSet rs) throws SQLException {
        List<Competency> comps = json.listOfMaps(rs.getString("competencies")).stream()
                .map(m -> new Competency((String) m.get("code"), (String) m.get("name"), dec(m.get("weight"))))
                .toList();
        List<RatingBand> scale = json.listOfMaps(rs.getString("rating_scale")).stream()
                .map(m -> new RatingBand((String) m.get("code"), (String) m.get("name"), dec(m.get("minScore")),
                        dec(m.get("guidePct"))))
                .toList();
        return new TemplateView(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                rs.getString("template_type"), rs.getBigDecimal("goal_weight"), rs.getBigDecimal("competency_weight"),
                rs.getBigDecimal("score_max"), comps, scale, rs.getBoolean("is_active"), rs.getInt("version"));
    }

    // ------------------------------------------------------------------------------------------------ KPI library

    @HrTransactional(readOnly = true)
    public List<KpiView> kpis(Boolean activeOnly) {
        return db.jdbc().sql("""
                        select * from hr.kpi_library where tenant_id = :t
                           and (cast(:a as boolean) is null or not cast(:a as boolean) or is_active)
                         order by category nulls last, code""")
                .param("t", tenant()).param("a", activeOnly).query((rs, n) -> kpi(rs)).list();
    }

    @HrTransactional(readOnly = true)
    public KpiView kpi(UUID id) {
        return db.jdbc().sql("select * from hr.kpi_library where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> kpi(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("KPI", id));
    }

    @HrTransactional
    public KpiView createKpi(KpiInput in) {
        KpiInput v = validated(in);
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into hr.kpi_library (tenant_id, id, code, name, description, category, unit,
                                   direction, default_weight, is_active, created_by)
                            values (:t, :id, :code, :name, :d, :c, :u, :dir, :w, :a, :actor)""")
                    .param("t", tenant()).param("id", id).param("code", v.code()).param("name", v.name())
                    .param("d", v.description()).param("c", v.category()).param("u", v.unit())
                    .param("dir", v.direction()).param("w", v.defaultWeight())
                    .param("a", v.active() == null || v.active()).param("actor", actor()).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("duplicate-code", "KPI code " + v.code() + " already exists");
        }
        return kpi(id);
    }

    @HrTransactional
    public KpiView updateKpi(UUID id, KpiInput in) {
        KpiView current = kpi(id);
        KpiInput v = validated(new KpiInput(current.code(), in.name(), in.description(), in.category(), in.unit(),
                in.direction(), in.defaultWeight(), in.active(), in.version()));
        int n = db.jdbc().sql("""
                        update hr.kpi_library set name = :name, description = :d, category = :c, unit = :u,
                               direction = :dir, default_weight = :w, is_active = :a, updated_by = :actor,
                               version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("name", v.name()).param("d", v.description()).param("c", v.category()).param("u", v.unit())
                .param("dir", v.direction()).param("w", v.defaultWeight()).param("a", v.active() == null || v.active())
                .param("actor", actor()).param("t", tenant()).param("id", id)
                .param("v", in.version() == null ? -1 : in.version()).update();
        if (n == 0) {
            throw ApiException.conflict("stale-version", "The KPI was changed by someone else; reload it");
        }
        return kpi(id);
    }

    private KpiInput validated(KpiInput in) {
        String code = trim(in.code());
        String name = trim(in.name());
        if (code == null || name == null) {
            throw ApiException.unprocessable("required", "Code and name are required");
        }
        String dir = in.direction() == null ? "HIGHER_BETTER" : in.direction().toUpperCase(Locale.ROOT);
        if (!DIRECTIONS.contains(dir)) {
            throw ApiException.unprocessable("invalid-direction", "The direction is one of " + DIRECTIONS);
        }
        if (in.defaultWeight() != null && (in.defaultWeight().signum() <= 0
                || in.defaultWeight().compareTo(AppraisalForm.HUNDRED) > 0)) {
            throw ApiException.unprocessable("invalid-weight", "A weight lies in (0, 100]");
        }
        return new KpiInput(code, name, trim(in.description()), trim(in.category()), trim(in.unit()), dir,
                in.defaultWeight(), in.active(), in.version());
    }

    private static KpiView kpi(ResultSet rs) throws SQLException {
        return new KpiView(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                rs.getString("description"), rs.getString("category"), rs.getString("unit"),
                rs.getString("direction"), rs.getBigDecimal("default_weight"), rs.getBoolean("is_active"),
                rs.getInt("version"));
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** A comparable text of the scoring rules (numbers without trailing zeros). */
    static String canon(List<Competency> comps, List<RatingBand> scale) {
        StringBuilder b = new StringBuilder();
        comps.forEach(c -> b.append(c.code()).append('|').append(c.name()).append('|').append(num(c.weight())).append(';'));
        b.append('#');
        scale.forEach(r -> b.append(r.code()).append('|').append(r.name()).append('|').append(num(r.minScore()))
                .append('|').append(num(r.guidePct())).append(';'));
        return b.toString();
    }

    private static String num(BigDecimal d) {
        return d == null ? "" : d.stripTrailingZeros().toPlainString();
    }

    static BigDecimal dec(Object o) {
        if (o == null) {
            return null;
        }
        return o instanceof BigDecimal b ? b : new BigDecimal(o.toString());
    }

    static String trim(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    static UUID actor() {
        return TenantContext.current().userAccountId();
    }
}
