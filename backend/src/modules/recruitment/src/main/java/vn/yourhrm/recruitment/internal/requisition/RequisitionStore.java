package vn.yourhrm.recruitment.internal.requisition;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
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

/** {@code rec.requisition}. Runs inside the caller's Recruitment transaction. */
@Component
public class RequisitionStore {

    public record RequisitionRow(UUID id, String code, UUID legalEntityId, UUID orgUnitId, UUID positionId,
            UUID jobTitleId, UUID gradeId, UUID staffingPlanLineId, String classification, int vacancies,
            int filledCount, int reservedCount, String reason, UUID replacedEmploymentId, String employmentType,
            String contractTypeCode, UUID workLocationId, LocalDate targetStartDate, String salaryBasis,
            BigDecimal salaryMin, BigDecimal salaryMax, String currencyCode, boolean outOfBand,
            String outOfBandJustification, String jdText, String hiringTeamJson, UUID requestedBy,
            UUID workflowInstanceId, String status, Instant submittedAt, Instant approvedAt, Instant closedAt,
            String closeReasonCode, Instant createdAt, UUID createdBy, int version) {

        public int openVacancies() {
            return Math.max(0, vacancies - filledCount - reservedCount);
        }

        public boolean editable() {
            return "DRAFT".equals(status) || "RETURNED".equals(status);
        }
    }

    /** The values of a requisition a requester gives (classification and band are computed by the service). */
    public record Values(UUID legalEntityId, UUID orgUnitId, UUID positionId, UUID jobTitleId, UUID gradeId,
            UUID staffingPlanLineId, String classification, int vacancies, String reason, UUID replacedEmploymentId,
            String employmentType, String contractTypeCode, UUID workLocationId, LocalDate targetStartDate,
            String salaryBasis, BigDecimal salaryMin, BigDecimal salaryMax, String currencyCode, boolean outOfBand,
            String outOfBandJustification, String jdText, String hiringTeamJson) {
    }

    private static final String COLUMNS = """
            select id, code, legal_entity_id, org_unit_id, position_id, job_title_id, grade_id, staffing_plan_line_id,
                   classification, vacancies, filled_count, reserved_count, reason, replaced_employment_id,
                   employment_type, contract_type_code, work_location_id, target_start_date, salary_basis,
                   salary_min_amount, salary_max_amount, currency_code, is_out_of_band, out_of_band_justification,
                   jd_text, hiring_team::text as hiring_team, requested_by, workflow_instance_id, status, submitted_at,
                   approved_at, closed_at, close_reason_code, created_at, created_by, version
              from rec.requisition
            """;

    private final RecDb db;

    public RequisitionStore(RecDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    public UUID insert(String code, Values v) {
        Map<String, Object> p = params(v);
        p.put("t", tenant());
        p.put("code", code);
        p.put("u", user());
        return db.jdbc().sql("""
                        insert into rec.requisition (tenant_id, code, legal_entity_id, org_unit_id, position_id,
                               job_title_id, grade_id, staffing_plan_line_id, classification, vacancies, reason,
                               replaced_employment_id, employment_type, contract_type_code, work_location_id,
                               target_start_date, salary_basis, salary_min_amount, salary_max_amount, currency_code,
                               is_out_of_band, out_of_band_justification, jd_text, hiring_team, requested_by,
                               created_by, updated_by)
                        values (:t, :code, :le, :ou, :pos, :jt, :g, :line, :cls, :vac, :reason, :repl, :et, :ct,
                                :loc, :start, :basis, :smin, :smax, :cur, :oob, :oobj, :jd, cast(:team as jsonb), :u,
                                :u, :u)
                        returning id""")
                .params(p).query(UUID.class).single();
    }

    public void update(UUID id, Values v) {
        Map<String, Object> p = params(v);
        p.put("t", tenant());
        p.put("id", id);
        p.put("u", user());
        db.jdbc().sql("""
                        update rec.requisition set legal_entity_id = :le, org_unit_id = :ou, position_id = :pos,
                               job_title_id = :jt, grade_id = :g, staffing_plan_line_id = :line,
                               classification = :cls, vacancies = :vac, reason = :reason,
                               replaced_employment_id = :repl, employment_type = :et, contract_type_code = :ct,
                               work_location_id = :loc, target_start_date = :start, salary_basis = :basis,
                               salary_min_amount = :smin, salary_max_amount = :smax, currency_code = :cur,
                               is_out_of_band = :oob, out_of_band_justification = :oobj, jd_text = :jd,
                               hiring_team = cast(:team as jsonb), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .params(p).update();
    }

    private static Map<String, Object> params(Values v) {
        Map<String, Object> m = new HashMap<>();
        m.put("le", v.legalEntityId());
        m.put("ou", v.orgUnitId());
        m.put("pos", v.positionId());
        m.put("jt", v.jobTitleId());
        m.put("g", v.gradeId());
        m.put("line", v.staffingPlanLineId());
        m.put("cls", v.classification());
        m.put("vac", v.vacancies());
        m.put("reason", v.reason());
        m.put("repl", v.replacedEmploymentId());
        m.put("et", v.employmentType());
        m.put("ct", v.contractTypeCode());
        m.put("loc", v.workLocationId());
        m.put("start", v.targetStartDate());
        m.put("basis", v.salaryBasis());
        m.put("smin", v.salaryMin());
        m.put("smax", v.salaryMax());
        m.put("cur", v.currencyCode());
        m.put("oob", v.outOfBand());
        m.put("oobj", v.outOfBandJustification());
        m.put("jd", v.jdText());
        m.put("team", v.hiringTeamJson());
        return m;
    }

    public Optional<RequisitionRow> find(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query(RequisitionStore::row).optional();
    }

    public Optional<RequisitionRow> findForUpdate(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id for update").param("t", tenant())
                .param("id", id).query(RequisitionStore::row).optional();
    }

    public Optional<RequisitionRow> byWorkflowInstance(UUID instanceId) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and workflow_instance_id = :w").param("t", tenant())
                .param("w", instanceId).query(RequisitionStore::row).optional();
    }

    /** Requisitions in scope, newest first. */
    public List<RequisitionRow> list(ScopePredicate scope, String status, UUID orgUnitId, UUID legalEntityId,
            int limit, int offset) {
        SqlFragment f = scope.toSql(new ScopePredicate.Columns("legal_entity_id", "org_unit_id", "work_location_id",
                null), "sc");
        var spec = db.jdbc().sql(COLUMNS + " where tenant_id = :t and " + f.sql()
                        + " and (cast(:st as text) is null or status = :st)"
                        + " and (cast(:ou as uuid) is null or org_unit_id = :ou)"
                        + " and (cast(:le as uuid) is null or legal_entity_id = :le)"
                        + " order by created_at desc limit :lim offset :off")
                .param("t", tenant()).param("st", status).param("ou", orgUnitId).param("le", legalEntityId)
                .param("lim", limit).param("off", offset);
        for (var e : f.params().entrySet()) {
            spec = spec.param(e.getKey(), e.getValue());
        }
        return spec.query(RequisitionStore::row).list();
    }

    /** Live requisitions of a plan line (for the availability check), excluding {@code except}. */
    public List<RequisitionRow> liveOfLine(UUID lineId, UUID except) {
        return db.jdbc().sql(COLUMNS + """
                         where tenant_id = :t and staffing_plan_line_id = :l
                           and status in ('PENDING_APPROVAL','RETURNED','APPROVED','ON_HOLD')
                           and (cast(:x as uuid) is null or id <> :x)""")
                .param("t", tenant()).param("l", lineId).param("x", except).query(RequisitionStore::row).list();
    }

    public void submitted(UUID id, UUID instanceId) {
        db.jdbc().sql("""
                        update rec.requisition set status = 'PENDING_APPROVAL', workflow_instance_id = :w,
                               submitted_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("w", instanceId).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void setStatus(UUID id, String status) {
        db.jdbc().sql("""
                        update rec.requisition set status = :s,
                               approved_at = case when :s = 'APPROVED' and approved_at is null then now()
                                                  else approved_at end,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void close(UUID id, String status, String reasonCode) {
        db.jdbc().sql("""
                        update rec.requisition set status = :s, closed_at = now(), close_reason_code = :r,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("r", reasonCode).param("u", user()).param("t", tenant()).param("id", id)
                .update();
    }

    public void counters(UUID id, int filled, int reserved, String status) {
        db.jdbc().sql("""
                        update rec.requisition set filled_count = :f, reserved_count = :r, status = :s,
                               closed_at = case when :s = 'FILLED' then now() when :s = 'APPROVED' then null
                                                else closed_at end,
                               close_reason_code = case when :s = 'FILLED' then 'FILLED' when :s = 'APPROVED' then null
                                                        else close_reason_code end,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("f", filled).param("r", reserved).param("s", status).param("u", user()).param("t", tenant())
                .param("id", id).update();
    }

    /** P6: open and accepted-not-started vacancies per org unit × position of approved / on-hold requisitions. */
    public record VacancyRow(UUID orgUnitId, UUID positionId, int open, int acceptedNotStarted, int requisitions) {
    }

    public List<VacancyRow> vacancies(UUID legalEntityId) {
        return db.jdbc().sql("""
                        select org_unit_id, position_id,
                               sum(greatest(vacancies - filled_count - reserved_count, 0))::int as open,
                               sum(reserved_count)::int as accepted, count(*)::int as n
                          from rec.requisition
                         where tenant_id = :t and status in ('APPROVED','ON_HOLD')
                           and (cast(:le as uuid) is null or legal_entity_id = :le)
                         group by org_unit_id, position_id order by org_unit_id, position_id""")
                .param("t", tenant()).param("le", legalEntityId)
                .query((rs, n) -> new VacancyRow(rs.getObject("org_unit_id", UUID.class),
                        rs.getObject("position_id", UUID.class), rs.getInt("open"), rs.getInt("accepted"),
                        rs.getInt("n")))
                .list();
    }

    private static RequisitionRow row(ResultSet rs, int n) throws SQLException {
        return new RequisitionRow(rs.getObject("id", UUID.class), rs.getString("code"),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("org_unit_id", UUID.class),
                rs.getObject("position_id", UUID.class), rs.getObject("job_title_id", UUID.class),
                rs.getObject("grade_id", UUID.class), rs.getObject("staffing_plan_line_id", UUID.class),
                rs.getString("classification"), rs.getInt("vacancies"), rs.getInt("filled_count"),
                rs.getInt("reserved_count"), rs.getString("reason"), rs.getObject("replaced_employment_id", UUID.class),
                rs.getString("employment_type"), rs.getString("contract_type_code"),
                rs.getObject("work_location_id", UUID.class), rs.getObject("target_start_date", LocalDate.class),
                rs.getString("salary_basis"), rs.getBigDecimal("salary_min_amount"),
                rs.getBigDecimal("salary_max_amount"), rs.getString("currency_code"), rs.getBoolean("is_out_of_band"),
                rs.getString("out_of_band_justification"), rs.getString("jd_text"), rs.getString("hiring_team"),
                rs.getObject("requested_by", UUID.class), rs.getObject("workflow_instance_id", UUID.class),
                rs.getString("status"), instant(rs, "submitted_at"), instant(rs, "approved_at"),
                instant(rs, "closed_at"), rs.getString("close_reason_code"), instant(rs, "created_at"),
                rs.getObject("created_by", UUID.class), rs.getInt("version"));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
