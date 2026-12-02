package vn.yourhrm.payroll.internal.infra.compensation;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.compensation.CompensationRules.BandSpec;
import vn.yourhrm.payroll.internal.domain.compensation.CompensationRules.ScaleSpec;
import vn.yourhrm.payroll.internal.domain.compensation.CompensationRules.ScaleType;
import vn.yourhrm.payroll.internal.domain.compensation.CompensationRules.StepSpec;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.pay_scale}, {@code pay.pay_scale_step} and {@code pay.grade_band} (US-PAY-015). Inside the caller's
 * Payroll transaction; row-audited by the database (BR-PAY-121).
 */
@Component
public class CompensationStore {

    public record ScaleRow(UUID id, ScaleSpec spec, String status, int version) {
    }

    public record StepRow(UUID id, UUID scaleId, StepSpec spec, int version) {
    }

    public record BandRow(UUID id, BandSpec spec, int version) {
    }

    private final PayDb db;

    public CompensationStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ============================================================================================ scales

    private static final String SCALE_COLUMNS = """
            select id, code, name, legal_entity_id, scale_type, base_param_key, base_amount, registered_ref, status,
                   version
              from pay.pay_scale""";

    public List<ScaleRow> scales(String status) {
        return db.jdbc().sql(SCALE_COLUMNS + " " + """
                         where tenant_id = :t and (cast(:st as text) is null or status = :st) order by code""")
                .param("t", tenant()).param("st", status).query(CompensationStore::scale).list();
    }

    public Optional<ScaleRow> scale(UUID id) {
        return db.jdbc().sql(SCALE_COLUMNS + " where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(CompensationStore::scale).optional();
    }

    public Optional<ScaleRow> scaleByCode(String code) {
        return db.jdbc().sql(SCALE_COLUMNS + " where tenant_id = :t and code = :c")
                .param("t", tenant()).param("c", code).query(CompensationStore::scale).optional();
    }

    public Optional<ScaleRow> lockScale(UUID id) {
        return db.jdbc().sql(SCALE_COLUMNS + " where tenant_id = :t and id = :id for update")
                .param("t", tenant()).param("id", id).query(CompensationStore::scale).optional();
    }

    /** Pay scale codes share one namespace with the lookup tables (P6-03: TABLE("code") reads both). */
    public boolean lookupCodeTaken(String code) {
        return db.jdbc().sql("select exists (select 1 from pay.lookup_table where tenant_id = :t and code = :c)")
                .param("t", tenant()).param("c", code).query(Boolean.class).single();
    }

    public UUID insertScale(ScaleSpec s) {
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into pay.pay_scale (tenant_id, id, code, name, legal_entity_id, scale_type,
                                   base_param_key, base_amount, registered_ref, created_by, updated_by)
                            values (:t, :id, :code, :name, :le, :type, :key, :base, :ref, :by, :by)""")
                    .param("t", tenant()).param("id", id).param("code", s.code()).param("name", s.name())
                    .param("le", s.legalEntityId()).param("type", s.type().name()).param("key", s.baseParamKey())
                    .param("base", s.baseAmount()).param("ref", s.registeredRef()).param("by", actor()).update();
        } catch (DataIntegrityViolationException e) {
            throw translate(e, "pay_scale_code_uq", "pay-scale-code-taken",
                    "A pay scale with code " + s.code() + " already exists");
        }
        return id;
    }

    /** Name, legal entity, base, registration and status; the code and type never change. @return false when stale */
    public boolean updateScale(UUID id, ScaleSpec s, String status, int version) {
        return db.jdbc().sql("""
                        update pay.pay_scale
                           set name = :name, legal_entity_id = :le, base_param_key = :key, base_amount = :base,
                               registered_ref = :ref, status = :st, updated_at = now(), updated_by = :by,
                               version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("name", s.name()).param("le", s.legalEntityId()).param("key", s.baseParamKey())
                .param("base", s.baseAmount()).param("ref", s.registeredRef()).param("st", status)
                .param("by", actor()).param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    private static ScaleRow scale(ResultSet rs, int n) throws SQLException {
        return new ScaleRow(rs.getObject("id", UUID.class), new ScaleSpec(rs.getString("code"), rs.getString("name"),
                rs.getObject("legal_entity_id", UUID.class), ScaleType.valueOf(rs.getString("scale_type")),
                rs.getString("base_param_key"), rs.getBigDecimal("base_amount"), rs.getString("registered_ref")),
                rs.getString("status"), rs.getInt("version"));
    }

    // ============================================================================================ steps

    private static final String STEP_COLUMNS = """
            select id, pay_scale_id, grade_id, step_code, step_no, amount, coefficient, months_to_next_step,
                   valid_from, valid_to, version
              from pay.pay_scale_step""";

    public List<StepRow> steps(UUID scaleId) {
        return db.jdbc().sql(STEP_COLUMNS + " " + """
                         where tenant_id = :t and pay_scale_id = :s order by grade_id nulls first, step_no, valid_from""")
                .param("t", tenant()).param("s", scaleId).query(CompensationStore::step).list();
    }

    /** The steps of the scale valid on {@code asOf}, optionally one step code. */
    public List<StepRow> stepsOn(UUID scaleId, String stepCode, LocalDate asOf) {
        return db.jdbc().sql(STEP_COLUMNS + " " + """
                         where tenant_id = :t and pay_scale_id = :s and valid_during @> cast(:d as date)
                           and (cast(:code as text) is null or step_code = :code)
                         order by grade_id nulls first, step_no""")
                .param("t", tenant()).param("s", scaleId).param("d", asOf).param("code", stepCode)
                .query(CompensationStore::step).list();
    }

    public Optional<StepRow> step(UUID scaleId, UUID stepId) {
        return db.jdbc().sql(STEP_COLUMNS + " where tenant_id = :t and pay_scale_id = :s and id = :id")
                .param("t", tenant()).param("s", scaleId).param("id", stepId).query(CompensationStore::step)
                .optional();
    }

    public UUID insertStep(UUID scaleId, StepSpec s) {
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into pay.pay_scale_step (tenant_id, id, pay_scale_id, grade_id, step_code, step_no,
                                   amount, coefficient, months_to_next_step, valid_from, valid_to, created_by,
                                   updated_by)
                            values (:t, :id, :s, :g, :code, :no, :amt, :coef, :months, :from, :to, :by, :by)""")
                    .param("t", tenant()).param("id", id).param("s", scaleId).param("g", s.gradeId())
                    .param("code", s.stepCode()).param("no", s.stepNo()).param("amt", s.amount())
                    .param("coef", s.coefficient()).param("months", s.monthsToNextStep())
                    .param("from", s.validFrom()).param("to", s.validTo()).param("by", actor()).update();
        } catch (DataIntegrityViolationException e) {
            throw translate(e, "pay_scale_step_period_ex", "pay-scale-step-overlap", "Step " + s.stepCode()
                    + " already has a value in force in part of " + s.validFrom() + " - " + s.validTo());
        }
        return id;
    }

    /** Ends a step on {@code validTo} (exclusive), e.g. before its successor starts. */
    public void endStep(UUID stepId, LocalDate validTo) {
        db.jdbc().sql("""
                        update pay.pay_scale_step set valid_to = :to, updated_at = now(), updated_by = :by,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("to", validTo).param("by", actor()).param("t", tenant()).param("id", stepId).update();
    }

    private static StepRow step(ResultSet rs, int n) throws SQLException {
        return new StepRow(rs.getObject("id", UUID.class), rs.getObject("pay_scale_id", UUID.class),
                new StepSpec(rs.getObject("grade_id", UUID.class), rs.getString("step_code"), rs.getInt("step_no"),
                        rs.getBigDecimal("amount"), rs.getBigDecimal("coefficient"),
                        rs.getObject("months_to_next_step", Integer.class),
                        rs.getObject("valid_from", LocalDate.class), rs.getObject("valid_to", LocalDate.class)),
                rs.getInt("version"));
    }

    // ============================================================================================ bands

    private static final String BAND_COLUMNS = """
            select id, grade_id, legal_entity_id, min_amount, mid_amount, max_amount, valid_from, valid_to, version
              from pay.grade_band""";

    public List<BandRow> bands(UUID gradeId) {
        return db.jdbc().sql(BAND_COLUMNS + " " + """
                         where tenant_id = :t and (cast(:g as uuid) is null or grade_id = :g)
                         order by grade_id, legal_entity_id nulls first, valid_from""")
                .param("t", tenant()).param("g", gradeId).query(CompensationStore::band).list();
    }

    public Optional<BandRow> band(UUID id) {
        return db.jdbc().sql(BAND_COLUMNS + " where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(CompensationStore::band).optional();
    }

    /** The band of the grade on {@code asOf}: the legal entity's own band wins over the tenant-wide one. */
    public Optional<BandRow> bandOn(UUID gradeId, UUID legalEntityId, LocalDate asOf) {
        return db.jdbc().sql(BAND_COLUMNS + " " + """
                         where tenant_id = :t and grade_id = :g and valid_during @> cast(:d as date)
                           and currency_code = 'VND'
                           and (legal_entity_id is null or legal_entity_id = cast(:le as uuid))
                         order by legal_entity_id nulls last limit 1""")
                .param("t", tenant()).param("g", gradeId).param("d", asOf).param("le", legalEntityId)
                .query(CompensationStore::band).optional();
    }

    public UUID insertBand(BandSpec b) {
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into pay.grade_band (tenant_id, id, grade_id, legal_entity_id, min_amount,
                                   mid_amount, max_amount, valid_from, valid_to, created_by, updated_by)
                            values (:t, :id, :g, :le, :min, :mid, :max, :from, :to, :by, :by)""")
                    .param("t", tenant()).param("id", id).param("g", b.gradeId()).param("le", b.legalEntityId())
                    .param("min", b.min()).param("mid", b.mid()).param("max", b.max()).param("from", b.validFrom())
                    .param("to", b.validTo()).param("by", actor()).update();
        } catch (DataIntegrityViolationException e) {
            throw translate(e, "grade_band_period_ex", "grade-band-overlap", "The grade already has a band in"
                    + " force in part of " + b.validFrom() + " - " + b.validTo());
        }
        return id;
    }

    public void endBand(UUID id, LocalDate validTo) {
        db.jdbc().sql("""
                        update pay.grade_band set valid_to = :to, updated_at = now(), updated_by = :by,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("to", validTo).param("by", actor()).param("t", tenant()).param("id", id).update();
    }

    private static BandRow band(ResultSet rs, int n) throws SQLException {
        BigDecimal mid = rs.getBigDecimal("mid_amount");
        return new BandRow(rs.getObject("id", UUID.class), new BandSpec(rs.getObject("grade_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getBigDecimal("min_amount"), mid,
                rs.getBigDecimal("max_amount"), rs.getObject("valid_from", LocalDate.class),
                rs.getObject("valid_to", LocalDate.class)), rs.getInt("version"));
    }

    private static ApiException translate(DataIntegrityViolationException e, String constraint, String code,
            String message) {
        if (String.valueOf(e.getMostSpecificCause().getMessage()).contains(constraint)) {
            return ApiException.conflict(code, message);
        }
        throw e;
    }
}
