package vn.yourhrm.payroll.internal.infra.formula;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.expression.YflType;

/**
 * SQL of {@code pay.formula} and {@code pay.formula_version} (BR-PAY-005, ADR-0008), and the reads the component
 * dependency graph needs. Runs inside the caller's Payroll transaction; tenant rows only (the platform templates of
 * the sentinel tenant are BR-PAY-011, Phase 2). The database keeps {@code expression_sha256} and freezes PUBLISHED
 * versions ({@code tg_formula_version_guard}); every write is row-audited (BR-PAY-121).
 */
@Component
public class FormulaStore {

    public record FormulaRow(UUID id, String code, String name, YflType resultType, String status, int version) {
    }

    public record VersionRow(UUID id, UUID formulaId, int versionNo, String expression, String expressionSha256,
            String languageVersion, List<String> dependencies, EffectivePeriod period, String status,
            Instant publishedAt, UUID publishedBy, int version) {
    }

    /** A component that uses a formula on some day of a window: through its version or a structure line. */
    public record FormulaUse(String componentCode, UUID formulaId, String via) {
    }

    private final PayDb db;

    public FormulaStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ============================================================================================ formulas

    private static final String FORMULA_COLUMNS = "select id, code, name, result_type, status, version from pay.formula";

    public List<FormulaRow> formulas(String status) {
        return db.jdbc().sql(FORMULA_COLUMNS + " " + """
                         where tenant_id = :t and (cast(:st as text) is null or status = :st) order by code""")
                .param("t", tenant()).param("st", status).query(FormulaStore::formula).list();
    }

    public Optional<FormulaRow> formula(UUID id) {
        return db.jdbc().sql(FORMULA_COLUMNS + " where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(FormulaStore::formula).optional();
    }

    public Optional<FormulaRow> lockFormula(UUID id) {
        return db.jdbc().sql(FORMULA_COLUMNS + " where tenant_id = :t and id = :id for update")
                .param("t", tenant()).param("id", id).query(FormulaStore::formula).optional();
    }

    public UUID insertFormula(String code, String name, YflType resultType) {
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into pay.formula (tenant_id, id, code, name, result_type, created_by, updated_by)
                            values (:t, :id, :code, :name, :rt, :by, :by)""")
                    .param("t", tenant()).param("id", id).param("code", code).param("name", name)
                    .param("rt", resultType.name()).param("by", actor()).update();
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("formula_code_uq")) {
                throw ApiException.conflict("formula-code-taken", "A formula with code " + code + " already exists");
            }
            throw e;
        }
        return id;
    }

    /** @return false when stale */
    public boolean updateFormula(UUID id, String name, YflType resultType, String status, int version) {
        return db.jdbc().sql("""
                        update pay.formula set name = :name, result_type = :rt, status = :st, updated_by = :by,
                               version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("name", name).param("rt", resultType.name()).param("st", status).param("by", actor())
                .param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    private static FormulaRow formula(ResultSet rs, int n) throws SQLException {
        return new FormulaRow(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                YflType.valueOf(rs.getString("result_type")), rs.getString("status"), rs.getInt("version"));
    }

    // ============================================================================================ versions

    private static final String VERSION_COLUMNS = """
            select id, formula_id, version_no, expression, expression_sha256, language_version, dependencies,
                   valid_from, valid_to, status, published_at, published_by, version
              from pay.formula_version""";

    public List<VersionRow> versions(UUID formulaId) {
        return db.jdbc().sql(VERSION_COLUMNS + " " + """
                         where tenant_id = :t and formula_id = :f order by valid_from, version_no""")
                .param("t", tenant()).param("f", formulaId).query(FormulaStore::version).list();
    }

    public Optional<VersionRow> version(UUID formulaId, UUID versionId) {
        return db.jdbc().sql(VERSION_COLUMNS + " where tenant_id = :t and formula_id = :f and id = :id")
                .param("t", tenant()).param("f", formulaId).param("id", versionId).query(FormulaStore::version)
                .optional();
    }

    public UUID insertVersion(UUID formulaId, String expression, String languageVersion, List<String> dependencies,
            EffectivePeriod period) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.formula_version (tenant_id, id, formula_id, version_no, expression,
                               expression_sha256, language_version, dependencies, valid_from, valid_to,
                               created_by, updated_by)
                        values (:t, :id, :f,
                                (select coalesce(max(version_no), 0) + 1 from pay.formula_version
                                  where tenant_id = :t and formula_id = :f),
                                :expr, repeat('0', 64), :lang, cast(:deps as text[]), :from, :to, :by, :by)""")
                .param("t", tenant()).param("id", id).param("f", formulaId).param("expr", expression)
                .param("lang", languageVersion).param("deps", array(dependencies)).param("from", period.validFrom())
                .param("to", period.validTo()).param("by", actor()).update();
        return id;
    }

    /** Replaces the text, dependencies and dates of a DRAFT. @return false when stale */
    public boolean updateDraft(UUID versionId, String expression, String languageVersion, List<String> dependencies,
            EffectivePeriod period, int version) {
        return db.jdbc().sql("""
                        update pay.formula_version
                           set expression = :expr, language_version = :lang, dependencies = cast(:deps as text[]),
                               valid_from = :from, valid_to = :to, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'DRAFT' and version = :v""")
                .param("expr", expression).param("lang", languageVersion).param("deps", array(dependencies))
                .param("from", period.validFrom()).param("to", period.validTo()).param("by", actor())
                .param("t", tenant()).param("id", versionId).param("v", version).update() == 1;
    }

    public boolean deleteDraft(UUID versionId, int version) {
        return db.jdbc().sql("""
                        delete from pay.formula_version
                         where tenant_id = :t and id = :id and status = 'DRAFT' and version = :v""")
                .param("t", tenant()).param("id", versionId).param("v", version).update() == 1;
    }

    /**
     * DRAFT to PUBLISHED with the dependencies the compiler found and the language version it compiled under.
     * @return false when stale
     */
    public boolean publish(UUID versionId, String languageVersion, List<String> dependencies, int version) {
        try {
            return db.jdbc().sql("""
                            update pay.formula_version
                               set status = 'PUBLISHED', language_version = :lang,
                                   dependencies = cast(:deps as text[]), published_at = now(), published_by = :by,
                                   updated_by = :by, version = version + 1
                             where tenant_id = :t and id = :id and status = 'DRAFT' and version = :v""")
                    .param("lang", languageVersion).param("deps", array(dependencies)).param("by", actor())
                    .param("t", tenant()).param("id", versionId).param("v", version).update() == 1;
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("formula_version_period_ex")) {
                throw ApiException.conflict("formula-version-overlap",
                        "The dates overlap another PUBLISHED version of this formula");
            }
            throw e;
        }
    }

    public void endVersion(UUID versionId, LocalDate validTo) {
        db.jdbc().sql("""
                        update pay.formula_version set valid_to = :to, updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'PUBLISHED'""")
                .param("to", validTo).param("by", actor()).param("t", tenant()).param("id", versionId).update();
    }

    public boolean retire(UUID versionId, int version) {
        return db.jdbc().sql("""
                        update pay.formula_version set status = 'RETIRED', updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and status = 'PUBLISHED' and version = :v""")
                .param("by", actor()).param("t", tenant()).param("id", versionId).param("v", version).update() == 1;
    }

    private static VersionRow version(ResultSet rs, int n) throws SQLException {
        Array deps = rs.getArray("dependencies");
        OffsetDateTime published = rs.getObject("published_at", OffsetDateTime.class);
        return new VersionRow(rs.getObject("id", UUID.class), rs.getObject("formula_id", UUID.class),
                rs.getInt("version_no"), rs.getString("expression"), rs.getString("expression_sha256"),
                rs.getString("language_version"),
                deps == null ? List.of() : Arrays.asList((String[]) deps.getArray()),
                new EffectivePeriod(rs.getObject("valid_from", LocalDate.class),
                        rs.getObject("valid_to", LocalDate.class)),
                rs.getString("status"), published == null ? null : published.toInstant(),
                rs.getObject("published_by", UUID.class), rs.getInt("version"));
    }

    private static String array(List<String> values) {
        StringBuilder sb = new StringBuilder("{");
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(values.get(i).replace("\\", "\\\\").replace("\"", "\\\"")).append('"');
        }
        return sb.append('}').toString();
    }

    // ============================================================================================ graph

    /**
     * The components that use a formula on some day of {@code window}: ACTIVE component versions with
     * {@code calc_method = FORMULA}, and formula overrides on lines of ACTIVE salary structures (BR-PAY-007).
     */
    public List<FormulaUse> formulaUses(EffectivePeriod window) {
        return db.jdbc().sql("""
                        select c.code as component, cv.formula_id, 'COMPONENT' as via
                          from pay.component_version cv
                          join pay.salary_component c on c.tenant_id = cv.tenant_id and c.id = cv.component_id
                         where cv.tenant_id = :t and cv.status = 'ACTIVE' and cv.formula_id is not null
                           and cv.valid_during && daterange(cast(:from as date), cast(:to as date), '[)')
                        union
                        select c.code, sl.formula_id, 'STRUCTURE_LINE'
                          from pay.structure_line sl
                          join pay.salary_structure s on s.tenant_id = sl.tenant_id and s.id = sl.structure_id
                          join pay.salary_component c on c.tenant_id = sl.tenant_id and c.id = sl.component_id
                         where sl.tenant_id = :t and sl.formula_id is not null and s.status = 'ACTIVE'
                           and s.valid_during && daterange(cast(:from as date), cast(:to as date), '[)')
                         order by 1, 2""")
                .param("t", tenant()).param("from", window.validFrom()).param("to", window.validTo())
                .query((rs, n) -> new FormulaUse(rs.getString("component"), rs.getObject("formula_id", UUID.class),
                        rs.getString("via")))
                .list();
    }

    /** The PUBLISHED versions of every formula of the tenant that overlap {@code window}. */
    public List<VersionRow> publishedOverlapping(EffectivePeriod window) {
        return db.jdbc().sql(VERSION_COLUMNS + " " + """
                         where tenant_id = :t and status = 'PUBLISHED'
                           and valid_during && daterange(cast(:from as date), cast(:to as date), '[)')
                         order by formula_id, valid_from""")
                .param("t", tenant()).param("from", window.validFrom()).param("to", window.validTo())
                .query(FormulaStore::version).list();
    }
}
