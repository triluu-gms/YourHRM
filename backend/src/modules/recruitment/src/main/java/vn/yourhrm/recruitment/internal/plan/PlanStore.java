package vn.yourhrm.recruitment.internal.plan;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Collection;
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

/** {@code rec.staffing_plan} and {@code rec.staffing_plan_line}. Runs inside the caller's Recruitment transaction. */
@Component
public class PlanStore {

    public record PlanRow(UUID id, UUID legalEntityId, String planCode, String name, LocalDate periodStart,
            LocalDate periodEnd, int planVersion, UUID previousVersionId, String changeReason, String currencyCode,
            String status, UUID workflowInstanceId, Instant submittedAt, UUID approvedBy, Instant approvedAt,
            Instant supersededAt, Instant createdAt, int version) {

        public boolean editable() {
            return "DRAFT".equals(status) || "RETURNED".equals(status);
        }
    }

    public record LineRow(UUID id, UUID planId, UUID orgUnitId, UUID positionId, String proposedPositionRef,
            UUID jobTitleId, UUID gradeId, Integer actualHcAtStart, BigDecimal actualFteAtStart, int plannedHc,
            BigDecimal plannedFte, int plannedHires, int plannedExits, BigDecimal budgetCostMonth,
            BigDecimal budgetCostPeriod, BigDecimal onCostRate, String costBasis, String coreSyncStatus,
            String remapStatus, int version) {
    }

    public record LineValues(UUID orgUnitId, UUID positionId, String proposedPositionRef, UUID jobTitleId,
            UUID gradeId, Integer actualHcAtStart, BigDecimal actualFteAtStart, int plannedHc, BigDecimal plannedFte,
            int plannedHires, int plannedExits, BigDecimal budgetCostMonth, BigDecimal budgetCostPeriod,
            BigDecimal onCostRate, String costBasis) {
    }

    private static final String PLAN_COLUMNS = """
            select id, legal_entity_id, plan_code, name, period_start, period_end, plan_version, previous_version_id,
                   change_reason, currency_code, status, workflow_instance_id, submitted_at, approved_by, approved_at,
                   superseded_at, created_at, version
              from rec.staffing_plan
            """;

    private static final String LINE_COLUMNS = """
            select id, staffing_plan_id, org_unit_id, position_id, proposed_position_ref, job_title_id, grade_id,
                   actual_hc_at_start, actual_fte_at_start, planned_hc, planned_fte, planned_hires, planned_exits,
                   budget_cost_month_amount, budget_cost_period_amount, on_cost_rate, cost_basis, core_sync_status,
                   remap_status, version
              from rec.staffing_plan_line
            """;

    private final RecDb db;

    public PlanStore(RecDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    public UUID insertPlan(UUID legalEntityId, String planCode, String name, LocalDate start, LocalDate end,
            int planVersion, UUID previousVersionId, String changeReason, String currency) {
        return db.jdbc().sql("""
                        insert into rec.staffing_plan (tenant_id, legal_entity_id, plan_code, name, period_start,
                               period_end, plan_version, previous_version_id, change_reason, currency_code,
                               created_by, updated_by)
                        values (:t, :le, :code, :name, :s, :e, :v, :prev, :reason, :cur, :u, :u)
                        returning id""")
                .param("t", tenant()).param("le", legalEntityId).param("code", planCode).param("name", name)
                .param("s", start).param("e", end).param("v", planVersion).param("prev", previousVersionId)
                .param("reason", changeReason).param("cur", currency).param("u", user())
                .query(UUID.class).single();
    }

    public Optional<PlanRow> plan(UUID id) {
        return db.jdbc().sql(PLAN_COLUMNS + " where tenant_id = :t and id = :id").param("t", tenant())
                .param("id", id).query(PlanStore::plan).optional();
    }

    public Optional<PlanRow> planForUpdate(UUID id) {
        return db.jdbc().sql(PLAN_COLUMNS + " where tenant_id = :t and id = :id for update").param("t", tenant())
                .param("id", id).query(PlanStore::plan).optional();
    }

    public List<PlanRow> versions(UUID legalEntityId, String planCode) {
        return db.jdbc().sql(PLAN_COLUMNS + """
                         where tenant_id = :t and legal_entity_id = :le and plan_code = :code order by plan_version""")
                .param("t", tenant()).param("le", legalEntityId).param("code", planCode)
                .query(PlanStore::plan).list();
    }

    /** Plans of the legal entities in scope, newest period first; {@code legalEntityId} narrows to one. */
    public List<PlanRow> list(ScopePredicate scope, UUID legalEntityId, String status) {
        SqlFragment f = scope.toSql(new ScopePredicate.Columns("legal_entity_id", null, null, null), "sc");
        var spec = db.jdbc().sql(PLAN_COLUMNS + " where tenant_id = :t and " + f.sql()
                        + " and (cast(:le as uuid) is null or legal_entity_id = :le)"
                        + " and (cast(:st as text) is null or status = :st)"
                        + " order by period_start desc, plan_code, plan_version desc")
                .param("t", tenant()).param("le", legalEntityId).param("st", status);
        for (var p : f.params().entrySet()) {
            spec = spec.param(p.getKey(), p.getValue());
        }
        return spec.query(PlanStore::plan).list();
    }

    /** The APPROVED plan version of the legal entity whose period covers {@code date}. */
    public List<PlanRow> approvedCovering(UUID legalEntityId, LocalDate date) {
        return db.jdbc().sql(PLAN_COLUMNS + """
                         where tenant_id = :t and legal_entity_id = :le and status = 'APPROVED'
                           and period_start <= :d and period_end >= :d order by period_start desc""")
                .param("t", tenant()).param("le", legalEntityId).param("d", date).query(PlanStore::plan).list();
    }

    public void setStatus(UUID id, String status) {
        db.jdbc().sql("""
                        update rec.staffing_plan set status = :s, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void submitted(UUID id, UUID workflowInstanceId) {
        db.jdbc().sql("""
                        update rec.staffing_plan set status = 'PENDING_APPROVAL', workflow_instance_id = :w,
                               submitted_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("w", workflowInstanceId).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void approved(UUID id, UUID approvedBy) {
        db.jdbc().sql("""
                        update rec.staffing_plan set status = 'APPROVED', approved_by = :by, approved_at = now(),
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("by", approvedBy).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void superseded(UUID id) {
        db.jdbc().sql("""
                        update rec.staffing_plan set status = 'SUPERSEDED', superseded_at = now(), updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id and status = 'APPROVED'""")
                .param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void updateHeader(UUID id, String name, LocalDate start, LocalDate end) {
        db.jdbc().sql("""
                        update rec.staffing_plan set name = :n, period_start = :s, period_end = :e, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("n", name).param("s", start).param("e", end).param("u", user()).param("t", tenant())
                .param("id", id).update();
    }

    public void deletePlan(UUID id) {
        db.jdbc().sql("delete from rec.staffing_plan_line where tenant_id = :t and staffing_plan_id = :id")
                .param("t", tenant()).param("id", id).update();
        db.jdbc().sql("delete from rec.staffing_plan where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).update();
    }

    // ------------------------------------------------------------------------------------------------ lines

    public List<LineRow> lines(UUID planId) {
        return db.jdbc().sql(LINE_COLUMNS + " where tenant_id = :t and staffing_plan_id = :p order by org_unit_id, "
                        + "position_id nulls last, proposed_position_ref")
                .param("t", tenant()).param("p", planId).query(PlanStore::line).list();
    }

    public Optional<LineRow> line(UUID lineId) {
        return db.jdbc().sql(LINE_COLUMNS + " where tenant_id = :t and id = :id").param("t", tenant())
                .param("id", lineId).query(PlanStore::line).optional();
    }

    /** Lines of every non-final plan version (and approved ones) that point at one of the org units. */
    public List<LineRow> linesOfOrgUnits(Collection<UUID> orgUnitIds) {
        if (orgUnitIds.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql(LINE_COLUMNS + """
                         where tenant_id = :t and org_unit_id in (:ou)
                           and staffing_plan_id in (select id from rec.staffing_plan where tenant_id = :t
                                                    and status in ('DRAFT','RETURNED','PENDING_APPROVAL','APPROVED'))""")
                .param("t", tenant()).param("ou", List.copyOf(orgUnitIds)).query(PlanStore::line).list();
    }

    public UUID insertLine(UUID planId, LineValues v) {
        return db.jdbc().sql("""
                        insert into rec.staffing_plan_line (tenant_id, staffing_plan_id, org_unit_id, position_id,
                               proposed_position_ref, job_title_id, grade_id, actual_hc_at_start, actual_fte_at_start,
                               planned_hc, planned_fte, planned_hires, planned_exits, budget_cost_month_amount,
                               budget_cost_period_amount, on_cost_rate, cost_basis, created_by, updated_by)
                        values (:t, :p, :ou, :pos, :ref, :jt, :g, :ahc, :afte, :hc, :fte, :hires, :exits, :cm, :cp,
                                :oc, :basis, :u, :u)
                        returning id""")
                .param("t", tenant()).param("p", planId).params(lineParams(v)).param("u", user())
                .query(UUID.class).single();
    }

    public void updateLine(UUID lineId, LineValues v) {
        db.jdbc().sql("""
                        update rec.staffing_plan_line set org_unit_id = :ou, position_id = :pos,
                               proposed_position_ref = :ref, job_title_id = :jt, grade_id = :g,
                               actual_hc_at_start = :ahc, actual_fte_at_start = :afte, planned_hc = :hc,
                               planned_fte = :fte, planned_hires = :hires, planned_exits = :exits,
                               budget_cost_month_amount = :cm, budget_cost_period_amount = :cp, on_cost_rate = :oc,
                               cost_basis = :basis, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .params(lineParams(v)).param("u", user()).param("t", tenant()).param("id", lineId).update();
    }

    private static java.util.Map<String, Object> lineParams(LineValues v) {
        java.util.Map<String, Object> m = new java.util.HashMap<>();
        m.put("ou", v.orgUnitId());
        m.put("pos", v.positionId());
        m.put("ref", v.proposedPositionRef());
        m.put("jt", v.jobTitleId());
        m.put("g", v.gradeId());
        m.put("ahc", v.actualHcAtStart());
        m.put("afte", v.actualFteAtStart());
        m.put("hc", v.plannedHc());
        m.put("fte", v.plannedFte());
        m.put("hires", v.plannedHires());
        m.put("exits", v.plannedExits());
        m.put("cm", v.budgetCostMonth());
        m.put("cp", v.budgetCostPeriod());
        m.put("oc", v.onCostRate());
        m.put("basis", v.costBasis());
        return m;
    }

    public void deleteLine(UUID lineId) {
        db.jdbc().sql("delete from rec.staffing_plan_line where tenant_id = :t and id = :id").param("t", tenant())
                .param("id", lineId).update();
    }

    public void setRemapStatus(UUID lineId, String remapStatus) {
        db.jdbc().sql("""
                        update rec.staffing_plan_line set remap_status = :r, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("r", remapStatus).param("u", user()).param("t", tenant()).param("id", lineId).update();
    }

    public void setCoreSync(UUID planId, String status) {
        db.jdbc().sql("""
                        update rec.staffing_plan_line set core_sync_status = :s, updated_by = :u, version = version + 1
                         where tenant_id = :t and staffing_plan_id = :p""")
                .param("s", status).param("u", user()).param("t", tenant()).param("p", planId).update();
    }

    /** Open vacancies and accepted-not-started of the live requisitions of a plan's lines (BR-REC-005). */
    public record LineDemand(UUID lineId, int openVacancies, int acceptedNotStarted, int pendingVacancies) {
    }

    public Map<UUID, LineDemand> demand(UUID planId) {
        Map<UUID, LineDemand> out = new HashMap<>();
        db.jdbc().sql("""
                        select r.staffing_plan_line_id as line_id,
                               coalesce(sum(r.vacancies - r.filled_count - r.reserved_count)
                                        filter (where r.status in ('APPROVED','ON_HOLD')), 0) as open_vac,
                               coalesce(sum(r.reserved_count) filter (where r.status in ('APPROVED','ON_HOLD','FILLED')), 0)
                                        as accepted,
                               coalesce(sum(r.vacancies) filter (where r.status in ('PENDING_APPROVAL','RETURNED')), 0)
                                        as pending
                          from rec.requisition r
                          join rec.staffing_plan_line l on l.tenant_id = r.tenant_id and l.id = r.staffing_plan_line_id
                         where r.tenant_id = :t and l.staffing_plan_id = :p
                         group by r.staffing_plan_line_id""")
                .param("t", tenant()).param("p", planId)
                .query((rs, n) -> new LineDemand(rs.getObject("line_id", UUID.class), rs.getInt("open_vac"),
                        rs.getInt("accepted"), rs.getInt("pending")))
                .list().forEach(d -> out.put(d.lineId(), d));
        return out;
    }

    private static PlanRow plan(ResultSet rs, int n) throws SQLException {
        return new PlanRow(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("plan_code"), rs.getString("name"), rs.getObject("period_start", LocalDate.class),
                rs.getObject("period_end", LocalDate.class), rs.getInt("plan_version"),
                rs.getObject("previous_version_id", UUID.class), rs.getString("change_reason"),
                rs.getString("currency_code"), rs.getString("status"),
                rs.getObject("workflow_instance_id", UUID.class), instant(rs, "submitted_at"),
                rs.getObject("approved_by", UUID.class), instant(rs, "approved_at"), instant(rs, "superseded_at"),
                instant(rs, "created_at"), rs.getInt("version"));
    }

    private static LineRow line(ResultSet rs, int n) throws SQLException {
        return new LineRow(rs.getObject("id", UUID.class), rs.getObject("staffing_plan_id", UUID.class),
                rs.getObject("org_unit_id", UUID.class), rs.getObject("position_id", UUID.class),
                rs.getString("proposed_position_ref"), rs.getObject("job_title_id", UUID.class),
                rs.getObject("grade_id", UUID.class), (Integer) rs.getObject("actual_hc_at_start"),
                rs.getBigDecimal("actual_fte_at_start"), rs.getInt("planned_hc"), rs.getBigDecimal("planned_fte"),
                rs.getInt("planned_hires"), rs.getInt("planned_exits"), rs.getBigDecimal("budget_cost_month_amount"),
                rs.getBigDecimal("budget_cost_period_amount"), rs.getBigDecimal("on_cost_rate"),
                rs.getString("cost_basis"), rs.getString("core_sync_status"), rs.getString("remap_status"),
                rs.getInt("version"));
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
