package vn.yourhrm.payroll.internal.infra.run;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.domain.calc.SystemComponentNames;
import vn.yourhrm.payroll.internal.domain.run.RunChunks;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the payroll run (EP-PAY-04): {@code payroll_run}, the attendance mirror {@code run_attendance_version}, the
 * input snapshots, the results ({@code run_employee}, {@code result_line}), the change report, unlocks and the
 * postings of an approved run. The state machine and the freezing are enforced again by the database triggers.
 */
@Component
public class RunStore {

    /** A run header. */
    public record RunRow(UUID id, String runNo, UUID payGroupId, UUID payPeriodId, UUID legalEntityId,
            LocalDate periodMonth, String runType, String subtypeCode, String calcMode, String status,
            String calcPhase, int calcSeq, Instant calcStartedAt, Instant calcFinishedAt, String calcError,
            Integer chunkCount, int chunksDone, String pitMonthMode, LocalDate taxMonth, LocalDate paymentDate,
            UUID configSnapshotId, UUID legalPackId, Long legalPackVersion, String configVersion, String codeVersion,
            Instant peopleWatermark, Instant inputCutoffAt, boolean stale, String staleReason, boolean inputsChanged,
            UUID workflowInstanceId, int approvalVersion, Instant submittedAt, UUID submittedBy, Instant approvedAt,
            UUID approvedBy, Instant rejectedAt, UUID rejectedBy, Instant cancelledAt, UUID cancelledBy,
            String cancelReason, Instant paidAt, Instant closedAt, int unlockSeq, Instant unlockedAt,
            UUID finalSettlementId, Integer headcount, BigDecimal grossTotal, BigDecimal netTotal, BigDecimal pitTotal,
            BigDecimal siEeTotal, BigDecimal siErTotal, BigDecimal employerCostTotal, Instant createdAt,
            UUID createdBy, int version, String populationFilterJson, List<String> enabledComponents) {

        /** The cut after which People / input changes are "changed inputs" (watermark or the last deferral). */
        public Instant changeCut() {
            if (inputCutoffAt != null && (peopleWatermark == null || inputCutoffAt.isAfter(peopleWatermark))) {
                return inputCutoffAt;
            }
            return peopleWatermark;
        }
    }

    public record NewRun(String runNo, UUID payGroupId, UUID payPeriodId, UUID legalEntityId, LocalDate periodMonth,
            String runType, String subtypeCode, String pitMonthMode, LocalDate taxMonth, LocalDate paymentDate,
            UUID finalSettlementId, Map<String, Object> populationFilter, List<String> enabledComponents) {
    }

    /** What the population filter of an off-cycle run reads of an employment (US-PAY-084). */
    public record PopulationFacts(UUID employmentId, UUID personId, UUID orgUnitId, String workerCategoryCode,
            String employeeCategoryCode, String employeeNo) {
    }

    /** A mirror row of an attendance version used / held by the run (D1). */
    public record AttVersion(UUID id, UUID attPeriodId, UUID attResultId, int resultVersion, String scope,
            String kind, UUID employmentId, String checksum, String holdStatus, UUID attHoldId, Instant acquiredAt,
            Instant releasedAt, String releaseReason, Instant lockedConfirmedAt, Instant supersededAt) {
    }

    public record Snapshot(UUID id, UUID employmentId, int calcSeq, String payload, String sha256) {
    }

    public record EmployeeRow(UUID id, UUID employmentId, UUID personId, UUID orgUnitId, int chunkNo, int calcSeq,
            UUID inputSnapshotId, String status, String payBasis, BigDecimal gross, BigDecimal taxable,
            BigDecimal siEe, BigDecimal siEr, BigDecimal pit, BigDecimal deductions, BigDecimal net,
            BigDecimal employerCost, int exceptionCount, String exceptionsJson, String contributionsJson,
            String resultSha256, String employeeNo, String fullName, String recoveriesJson) {
    }

    public record NewEmployee(UUID employmentId, UUID personId, UUID legalEntityId, UUID orgUnitId, UUID costCentreId,
            int chunkNo,
            int calcSeq, UUID inputSnapshotId, String status, String payBasis, BigDecimal gross, BigDecimal taxable,
            BigDecimal siEe, BigDecimal siEr, BigDecimal pit, BigDecimal deductions, BigDecimal net,
            BigDecimal employerCost, List<?> exceptions, List<?> contributions, String resultSha256,
            List<?> recoveries) {
    }

    public record NewLine(UUID componentId, String componentCode, int lineSeq, LocalDate segmentFrom,
            LocalDate segmentTo, BigDecimal qty, BigDecimal rate, BigDecimal amount, BigDecimal amountUnrounded,
            BigDecimal taxable, BigDecimal exempt, Map<String, Object> sourceRef) {
    }

    public record LineRow(String componentCode, String componentName, String componentType, int lineSeq,
            String segmentKey, LocalDate segmentFrom, LocalDate segmentTo, BigDecimal qty, BigDecimal rate,
            BigDecimal amount, BigDecimal amountUnrounded, BigDecimal taxable, BigDecimal exempt, String sourceRef) {
    }

    public record ChangeRow(UUID employmentId, String employeeNo, String fullName, int calcSeq, int previousCalcSeq,
            String kind, String componentCode, BigDecimal previous, BigDecimal current, BigDecimal delta) {
    }

    public record UnlockRequest(UUID id, UUID runId, String reason, UUID requestedBy, Instant requestedAt,
            UUID workflowInstanceId, String status, UUID decidedBy, Instant decidedAt, Integer unlockSeq,
            String failure, int version) {
    }

    private final PayDb db;
    private final JsonMapper json;

    public RunStore(PayDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    public String json(Object value) {
        return json.writeValueAsString(value);
    }

    // ============================================================================================ header

    public UUID insert(NewRun r) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.payroll_run (tenant_id, id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                               period_month, run_type, run_subtype_code, pit_month_mode, tax_month, payment_date,
                               final_settlement_id, population_filter, enabled_components, created_by, updated_by)
                        values (:t, :id, :no, :pg, :pp, :le, :pm, :type, :sub, :mode, :tm, :pay, :fs,
                                cast(:pf as jsonb), cast(:ec as text[]), :u, :u)""")
                .param("t", tenant()).param("id", id).param("no", r.runNo()).param("pg", r.payGroupId())
                .param("pp", r.payPeriodId()).param("le", r.legalEntityId()).param("pm", r.periodMonth())
                .param("type", r.runType()).param("sub", r.subtypeCode()).param("mode", r.pitMonthMode())
                .param("tm", r.taxMonth()).param("pay", r.paymentDate()).param("fs", r.finalSettlementId())
                .param("pf", r.populationFilter() == null ? null : json(r.populationFilter()))
                .param("ec", textArray(r.enabledComponents())).param("u", user()).update();
        return id;
    }

    /** US-PAY-084: the chosen employees and enabled components of an off-cycle run (DRAFT only). */
    public void population(UUID id, Map<String, Object> populationFilter, List<String> enabledComponents) {
        db.jdbc().sql("""
                        update pay.payroll_run
                           set population_filter = cast(:pf as jsonb), enabled_components = cast(:ec as text[]),
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id and status = 'DRAFT'""")
                .param("pf", populationFilter == null ? null : json(populationFilter))
                .param("ec", textArray(enabledComponents)).param("u", user()).param("t", tenant()).param("id", id)
                .update();
    }

    /** Facts of the employments for the population filter (US-PAY-084). */
    public Map<UUID, PopulationFacts> populationFacts(Collection<UUID> employments) {
        Map<UUID, PopulationFacts> out = new LinkedHashMap<>();
        if (employments.isEmpty()) {
            return out;
        }
        db.jdbc().sql("""
                        select employment_id, person_id, org_unit_id, worker_category_code, employee_category_code,
                               employee_no
                          from pay.employee_pay_profile where tenant_id = :t and employment_id in (:e)""")
                .param("t", tenant()).param("e", employments)
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class), new PopulationFacts(rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class), rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5),
                        rs.getString(6))))
                .list();
        return out;
    }

    /** A Postgres text[] literal (null for null); codes are plain identifiers, quoted for safety. */
    static String textArray(List<String> values) {
        if (values == null) {
            return null;
        }
        StringBuilder b = new StringBuilder("{");
        for (int i = 0; i < values.size(); i++) {
            String v = values.get(i).replace("\\", "\\\\").replace("\"", "\\\"");
            b.append(i == 0 ? "" : ",").append('"').append(v).append('"');
        }
        return b.append('}').toString();
    }

    public int countRuns(UUID payPeriodId, String runType) {
        return db.jdbc().sql("""
                        select count(*) from pay.payroll_run
                         where tenant_id = :t and pay_period_id = :pp and run_type = :type""")
                .param("t", tenant()).param("pp", payPeriodId).param("type", runType).query(Integer.class).single();
    }

    /** Live (not cancelled) runs of the period and type. */
    public List<RunRow> liveRuns(UUID payPeriodId, String runType) {
        return db.jdbc().sql(RUN + " where tenant_id = :t and pay_period_id = :pp and run_type = :type"
                        + " and status not in ('CANCELLED', 'REVERSED') order by created_at")
                .param("t", tenant()).param("pp", payPeriodId).param("type", runType).query(RunStore::run).list();
    }

    public Optional<RunRow> run(UUID id, boolean lock) {
        return db.jdbc().sql(RUN + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(RunStore::run).optional();
    }

    public List<RunRow> runs(Collection<UUID> legalEntities, UUID payGroupId, UUID payPeriodId, String status,
            String runType, int limit) {
        if (legalEntities != null && legalEntities.isEmpty()) {
            return List.of();
        }
        StringBuilder sql = new StringBuilder(RUN).append(" where tenant_id = :t");
        Map<String, Object> p = new HashMap<>();
        p.put("t", tenant());
        if (legalEntities != null) {
            sql.append(" and legal_entity_id in (:les)");
            p.put("les", legalEntities);
        }
        if (payGroupId != null) {
            sql.append(" and pay_group_id = :pg");
            p.put("pg", payGroupId);
        }
        if (payPeriodId != null) {
            sql.append(" and pay_period_id = :pp");
            p.put("pp", payPeriodId);
        }
        if (status != null) {
            sql.append(" and status = :st");
            p.put("st", status);
        }
        if (runType != null) {
            sql.append(" and run_type = :rt");
            p.put("rt", runType);
        }
        sql.append(" order by period_month desc, created_at desc limit :lim");
        p.put("lim", limit);
        return db.jdbc().sql(sql.toString()).params(p).query(RunStore::run).list();
    }

    /** Approved (or later) runs of a legal entity and period month (IF for bank files, payslips, GL, reports). */
    public List<RunRow> approvedRuns(UUID legalEntityId, LocalDate periodMonth) {
        return db.jdbc().sql(RUN + """
                         where tenant_id = :t and legal_entity_id = :le and period_month = :pm
                           and status in ('APPROVED', 'PAID', 'CLOSED')
                         order by approved_at""")
                .param("t", tenant()).param("le", legalEntityId).param("pm", periodMonth).query(RunStore::run)
                .list();
    }

    public Optional<RunRow> runByWorkflow(UUID runId) {
        return run(runId, true);
    }

    /** Back to DRAFT (from CALCULATED, REJECTED or UNLOCKED) before a recalculation. */
    public void toDraft(UUID id) {
        db.jdbc().sql("""
                        update pay.payroll_run set status = 'DRAFT', updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id and status in ('CALCULATED', 'REJECTED', 'UNLOCKED')""")
                .param("u", user()).param("t", tenant()).param("id", id).update();
    }

    /** SNAPSHOTTING: a new calculation attempt with its stamps (ADR-0029 §3). */
    public void startCalculation(UUID id, int calcSeq, String calcMode, int chunkCount, UUID configSnapshotId,
            UUID legalPackId, long legalPackVersion, int overrideVersion, String configVersion, String codeVersion) {
        db.jdbc().sql("""
                        update pay.payroll_run
                           set calc_seq = :seq, calc_phase = 'SNAPSHOTTING', calc_mode = :mode, calc_started_at = now(),
                               calc_finished_at = null, calc_error = null, chunk_count = :chunks, chunks_done = 0,
                               config_snapshot_id = :cfg, legal_pack_id = :pack, legal_pack_version = :pv,
                               override_version = :ov, config_version = :cv, code_version = :code,
                               people_watermark = now(), input_cutoff_at = null, is_stale = false,
                               stale_reason = null, inputs_changed = false, inputs_changed_at = null,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id and status = 'DRAFT'""")
                .param("seq", calcSeq).param("mode", calcMode).param("chunks", chunkCount)
                .param("cfg", configSnapshotId).param("pack", legalPackId).param("pv", legalPackVersion)
                .param("ov", overrideVersion).param("cv", configVersion).param("code", codeVersion)
                .param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void phase(UUID id, String phase) {
        db.jdbc().sql("""
                        update pay.payroll_run set calc_phase = :ph, updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("ph", phase).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void chunkDone(UUID id) {
        db.jdbc().sql("""
                        update pay.payroll_run set chunks_done = chunks_done + 1
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id).update();
    }

    public void failed(UUID id, String error) {
        db.jdbc().sql("""
                        update pay.payroll_run
                           set calc_phase = 'FAILED', calc_error = :e, calc_finished_at = now(), updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id and status = 'DRAFT'""")
                .param("e", error).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    /** DONE: totals from the run employees and CALCULATED. */
    public void calculated(UUID id) {
        db.jdbc().sql("""
                        update pay.payroll_run r
                           set calc_phase = 'DONE', status = 'CALCULATED', calc_finished_at = now(),
                               headcount = s.n, gross_total = s.gross, net_total = s.net, pit_total = s.pit,
                               si_ee_total = s.ee, si_er_total = s.er, employer_cost_total = s.cost,
                               updated_by = :u, version = r.version + 1
                          from (select count(*) n, coalesce(sum(gross_amount), 0) gross,
                                       coalesce(sum(net_amount), 0) net, coalesce(sum(pit_amount), 0) pit,
                                       coalesce(sum(si_ee_amount), 0) ee, coalesce(sum(si_er_amount), 0) er,
                                       coalesce(sum(employer_cost_amount), 0) cost
                                  from pay.run_employee where tenant_id = :t and run_id = :id) s
                         where r.tenant_id = :t and r.id = :id""")
                .param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void markStale(UUID id, String reason) {
        db.jdbc().sql("""
                        update pay.payroll_run set is_stale = true, stale_reason = :r, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("r", reason).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void inputsChanged(UUID id, boolean changed) {
        db.jdbc().sql("""
                        update pay.payroll_run
                           set inputs_changed = :c, inputs_changed_at = case when :c then now() end,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("c", changed).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    /** The changes known now are left to retro: the cut moves to now (US-PAY-032). */
    public void deferInputChanges(UUID id) {
        db.jdbc().sql("""
                        update pay.payroll_run
                           set input_cutoff_at = now(), inputs_changed = false, inputs_changed_at = null,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id and status in ('DRAFT', 'CALCULATED')""")
                .param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void submitted(UUID id) {
        db.jdbc().sql("""
                        update pay.payroll_run
                           set status = 'SUBMITTED', submitted_at = now(), submitted_by = :u,
                               approval_version = approval_version + 1, workflow_instance_id = null,
                               rejected_at = null, rejected_by = null, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id and status = 'CALCULATED'""")
                .param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void workflowInstance(UUID id, UUID instanceId) {
        db.jdbc().sql("""
                        update pay.payroll_run set workflow_instance_id = :w, updated_by = :u
                         where tenant_id = :t and id = :id""")
                .param("w", instanceId).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void status(UUID id, String from, String to) {
        int n = db.jdbc().sql("""
                        update pay.payroll_run set status = :to, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id and status = :from""")
                .param("to", to).param("from", from).param("u", user()).param("t", tenant()).param("id", id)
                .update();
        if (n != 1) {
            throw new IllegalStateException("Run " + id + " is not " + from);
        }
    }

    public void withdrawn(UUID id, String staleReason) {
        db.jdbc().sql("""
                        update pay.payroll_run
                           set status = 'CALCULATED', is_stale = :stale, stale_reason = :r, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id and status = 'SUBMITTED'""")
                .param("stale", staleReason != null).param("r", staleReason).param("u", user())
                .param("t", tenant()).param("id", id).update();
    }

    public void approved(UUID id, UUID approvedBy) {
        db.jdbc().sql("""
                        update pay.payroll_run
                           set status = 'APPROVED', approved_at = now(), approved_by = :a, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id and status = 'SUBMITTED'""")
                .param("a", approvedBy).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void rejected(UUID id, UUID rejectedBy) {
        db.jdbc().sql("""
                        update pay.payroll_run
                           set status = 'REJECTED', rejected_at = now(), rejected_by = :a, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id and status = 'SUBMITTED'""")
                .param("a", rejectedBy).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void cancelled(UUID id, String reason) {
        db.jdbc().sql("""
                        update pay.payroll_run
                           set status = 'CANCELLED', cancelled_at = now(), cancelled_by = :u, cancel_reason = :r,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("r", reason).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void paid(UUID id, OffsetDateTime paidAt) {
        db.jdbc().sql("""
                        update pay.payroll_run set status = 'PAID', paid_at = :p, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id and status = 'APPROVED'""")
                .param("p", paidAt).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void closed(UUID id) {
        db.jdbc().sql("""
                        update pay.payroll_run set status = 'CLOSED', closed_at = now(), updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id and status = 'PAID'""")
                .param("u", user()).param("t", tenant()).param("id", id).update();
    }

    /** Deletes a never-approved DRAFT run and everything it calculated. */
    public void delete(UUID id) {
        for (String sql : List.of(
                "delete from pay.run_calc_change where tenant_id = :t and run_id = :id",
                "delete from pay.run_employee where tenant_id = :t and run_id = :id",
                "delete from pay.run_input_snapshot where tenant_id = :t and run_id = :id",
                "delete from pay.run_attendance_version where tenant_id = :t and payroll_run_id = :id",
                "delete from pay.payroll_run where tenant_id = :t and id = :id")) {
            db.jdbc().sql(sql).param("t", tenant()).param("id", id).update();
        }
    }

    // ============================================================================================ population

    /** Employments with an ACTIVE assignment to the pay group overlapping the period (BR-PAY-085). */
    public List<RunChunks.Member> payGroupPopulation(UUID payGroupId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select distinct a.employment_id, p.person_id
                          from pay.pay_group_assignment a
                          join pay.employee_pay_profile p on p.tenant_id = a.tenant_id and p.employment_id = a.employment_id
                         where a.tenant_id = :t and a.pay_group_id = :pg and a.status = 'ACTIVE'
                           and a.valid_during && daterange(:f, :to, '[]')
                           and p.employment_status <> 'CANCELLED'""")
                .param("t", tenant()).param("pg", payGroupId).param("f", from).param("to", to)
                .query((rs, n) -> new RunChunks.Member(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)))
                .list();
    }

    /** Employments of the pay group with ACTIVE variable inputs for the run type in the period. */
    public List<RunChunks.Member> inputPopulation(UUID payPeriodId, UUID legalEntityId, String runType) {
        return db.jdbc().sql("""
                        select distinct v.employment_id, p.person_id
                          from pay.variable_input v
                          join pay.employee_pay_profile p on p.tenant_id = v.tenant_id and p.employment_id = v.employment_id
                         where v.tenant_id = :t and v.pay_period_id = :pp and v.status = 'ACTIVE'
                           and v.target_run_type = :rt and p.legal_entity_id = :le""")
                .param("t", tenant()).param("pp", payPeriodId).param("rt", runType).param("le", legalEntityId)
                .query((rs, n) -> new RunChunks.Member(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)))
                .list();
    }

    /** Employments of the legal entity with PENDING PIT finalisation adjustments (US-PAY-080). */
    public List<RunChunks.Member> finalisationPopulation(UUID legalEntityId) {
        return db.jdbc().sql("""
                        select distinct l.employment_id, l.person_id
                          from pay.pit_finalisation_line l
                          join pay.pit_finalisation f on f.tenant_id = l.tenant_id and f.id = l.finalisation_id
                         where l.tenant_id = :t and f.legal_entity_id = :le and l.adjustment_status = 'PENDING'
                           and f.status in ('APPROVED', 'EXPORTED', 'SUBMITTED')""")
                .param("t", tenant()).param("le", legalEntityId)
                .query((rs, n) -> new RunChunks.Member(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)))
                .list();
    }

    public Optional<RunChunks.Member> settlementEmployment(UUID finalSettlementId, UUID legalEntityId) {
        return db.jdbc().sql("""
                        select employment_id, person_id from pay.final_settlement
                         where tenant_id = :t and id = :id and legal_entity_id = :le""")
                .param("t", tenant()).param("id", finalSettlementId).param("le", legalEntityId)
                .query((rs, n) -> new RunChunks.Member(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)))
                .optional();
    }

    // ============================================================================================ attendance mirror

    public List<AttVersion> attVersions(UUID runId, boolean currentOnly) {
        return db.jdbc().sql(ATT + " where tenant_id = :t and payroll_run_id = :r"
                        + (currentOnly ? " and superseded_at is null" : "") + " order by created_at, id")
                .param("t", tenant()).param("r", runId).query(RunStore::att).list();
    }

    /** Before a new calculation: versions never held are dropped, released ones superseded. */
    public void resetAttVersions(UUID runId) {
        db.jdbc().sql("""
                        delete from pay.run_attendance_version
                         where tenant_id = :t and payroll_run_id = :r and hold_status = 'NONE'""")
                .param("t", tenant()).param("r", runId).update();
        db.jdbc().sql("""
                        update pay.run_attendance_version set superseded_at = now(), updated_by = :u
                         where tenant_id = :t and payroll_run_id = :r and superseded_at is null
                           and hold_status = 'RELEASED'""")
                .param("u", user()).param("t", tenant()).param("r", runId).update();
    }

    /**
     * Before a new submit without recalculation (after a withdrawal): each current released row is superseded by a
     * fresh row of the same version waiting for its hold (a mirror row never takes a second hold, D1).
     */
    public void renewReleased(UUID runId) {
        List<AttVersion> released = attVersions(runId, true).stream()
                .filter(v -> "RELEASED".equals(v.holdStatus())).toList();
        for (AttVersion v : released) {
            db.jdbc().sql("""
                            update pay.run_attendance_version set superseded_at = now(), updated_by = :u
                             where tenant_id = :t and id = :id""")
                    .param("u", user()).param("t", tenant()).param("id", v.id()).update();
            insertAttVersion(runId, v.attPeriodId(), v.attResultId(), v.resultVersion(), v.scope(), v.kind(),
                    v.employmentId(), v.checksum());
        }
    }

    public void insertAttVersion(UUID runId, UUID attPeriodId, UUID attResultId, int version, String scope,
            String kind, UUID employmentId, String checksum) {
        db.jdbc().sql("""
                        insert into pay.run_attendance_version (tenant_id, payroll_run_id, att_period_id, att_result_id,
                               result_version, result_scope, result_kind, employment_id, result_checksum, created_by,
                               updated_by)
                        values (:t, :r, :p, :res, :v, :s, :k, :e, :c, :u, :u)""")
                .param("t", tenant()).param("r", runId).param("p", attPeriodId).param("res", attResultId)
                .param("v", version).param("s", scope).param("k", kind).param("e", employmentId)
                .param("c", checksum).param("u", user()).update();
    }

    public void holdAcquired(UUID mirrorId, UUID attHoldId) {
        db.jdbc().sql("""
                        update pay.run_attendance_version
                           set hold_status = 'ACTIVE', att_hold_id = :h, hold_acquired_at = now(), updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("h", attHoldId).param("u", user()).param("t", tenant()).param("id", mirrorId).update();
    }

    /** Mirrors a released hold (any held row of the run, or of one attendance result when given). */
    public int holdsReleased(UUID runId, UUID attResultId, String reason) {
        return db.jdbc().sql("""
                        update pay.run_attendance_version
                           set hold_status = 'RELEASED', hold_released_at = now(), release_reason = :r, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and payroll_run_id = :run and hold_status in ('ACTIVE', 'CONSUMED')
                           and (cast(:res as uuid) is null or att_result_id = :res)""")
                .param("r", reason).param("u", user()).param("t", tenant()).param("run", runId)
                .param("res", attResultId).update();
    }

    /**
     * PAY-P2-33: the current mirror rows of a run whose attendance version was already held and consumed by a REVERSED
     * run of the same pay period, with that hold. That version is LOCKED in T&amp;A and immutable, so re-paying the
     * reversed month takes no new hold on it (T&amp;A would refuse one with {@code period-locked}): the mirror row
     * inherits the hold that locked it, which keeps the close-hold invariant of the run (BR-PAY-082/084).
     */
    public Map<UUID, UUID> versionsLockedByReversedRun(UUID runId, UUID payPeriodId) {
        Map<UUID, UUID> out = new java.util.LinkedHashMap<>();
        db.jdbc().sql("""
                        select v.id, (select o.att_hold_id from pay.run_attendance_version o
                                        join pay.payroll_run p on p.tenant_id = o.tenant_id and p.id = o.payroll_run_id
                                       where o.tenant_id = v.tenant_id and p.status = 'REVERSED'
                                         and p.pay_period_id = :pp and o.superseded_at is null
                                         and o.hold_status in ('ACTIVE', 'CONSUMED')
                                         and o.att_period_id = v.att_period_id and o.att_result_id = v.att_result_id
                                         and o.result_version = v.result_version and o.scope_key = v.scope_key
                                       order by p.approved_at desc nulls last limit 1) as hold
                          from pay.run_attendance_version v
                         where v.tenant_id = :t and v.payroll_run_id = :r and v.superseded_at is null""")
                .param("t", tenant()).param("r", runId).param("pp", payPeriodId)
                .query((rs, n) -> {
                    UUID hold = rs.getObject(2, UUID.class);
                    if (hold != null) {
                        out.put(rs.getObject(1, UUID.class), hold);
                    }
                    return null;
                }).list();
        return out;
    }

    /**
     * PAY-P2-35: per employment, the retro deltas already PAID whose origin is a REVERSED run of the pay period. Re-paying
     * the reversed month "as known now" may include them again.
     */
    public Map<UUID, BigDecimal> retroPaidOnReversedOrigin(UUID payPeriodId, java.util.Collection<UUID> employments) {
        if (employments.isEmpty()) {
            return Map.of();
        }
        Map<UUID, BigDecimal> out = new java.util.HashMap<>();
        db.jdbc().sql("""
                        select i.employment_id, sum(i.delta_amount) as paid
                          from pay.retro_item i
                          join pay.payroll_run o on o.tenant_id = i.tenant_id and o.id = i.origin_run_id
                         where i.tenant_id = :t and i.status = 'PAID' and o.status = 'REVERSED'
                           and o.pay_period_id = :pp and i.employment_id in (:e)
                         group by i.employment_id""")
                .param("t", tenant()).param("pp", payPeriodId).param("e", employments)
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class), rs.getBigDecimal(2))).list();
        return out;
    }

    public int holdConsumed(UUID runId, UUID attResultId) {
        return db.jdbc().sql("""
                        update pay.run_attendance_version
                           set hold_status = 'CONSUMED', locked_confirmed_at = now(), updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and payroll_run_id = :run and att_result_id = :res
                           and hold_status = 'ACTIVE'""")
                .param("u", user()).param("t", tenant()).param("run", runId).param("res", attResultId).update();
    }

    /** Every current Attendance Result of a pay group period: the PERIOD one and the employments' early closes. */
    public List<vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.AttResult> currentAttResults(
            UUID payGroupId, LocalDate periodStart) {
        return db.jdbc().sql("""
                        select att_period_id, att_result_id, result_version, result_scope, result_kind,
                               employment_id, legal_entity_id, pay_group_id, period_start, period_end,
                               result_checksum, result_status, att_period_status, is_current
                          from pay.ext_att_result
                         where tenant_id = :t and pay_group_id = :pg and period_start = :ps and is_current
                           and result_status <> 'WITHDRAWN'
                         order by (employment_id is not null), result_version desc""")
                .param("t", tenant()).param("pg", payGroupId).param("ps", periodStart)
                .query((rs, n) -> new vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore.AttResult(
                        rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3), rs.getString(4),
                        rs.getString(5), rs.getObject(6, UUID.class), rs.getObject(7, UUID.class),
                        rs.getObject(8, UUID.class), rs.getObject(9, LocalDate.class),
                        rs.getObject(10, LocalDate.class), rs.getString(11), rs.getString(12), rs.getString(13),
                        rs.getBoolean(14)))
                .list();
    }

    /** Current mirror rows whose attendance result is no longer the current version T&amp;A published. */
    public int staleAttVersions(UUID runId) {
        return db.jdbc().sql("""
                        select count(*) from pay.run_attendance_version v
                         where v.tenant_id = :t and v.payroll_run_id = :r and v.superseded_at is null
                           and not exists (select 1 from pay.ext_att_result x
                                            where x.tenant_id = v.tenant_id and x.att_result_id = v.att_result_id
                                              and x.is_current and x.result_status <> 'WITHDRAWN')""")
                .param("t", tenant()).param("r", runId).query(Integer.class).single();
    }

    /** Runs not yet submitted whose current attendance versions include the period (stale on reopen / new close). */
    public List<UUID> openRunsUsingPeriod(UUID attPeriodId, String scope, UUID employmentId, Integer olderThan) {
        return db.jdbc().sql("""
                        select distinct r.id
                          from pay.run_attendance_version v
                          join pay.payroll_run r on r.tenant_id = v.tenant_id and r.id = v.payroll_run_id
                         where v.tenant_id = :t and v.att_period_id = :p and v.superseded_at is null
                           and r.status in ('DRAFT', 'CALCULATED', 'REJECTED')
                           and (cast(:scope as text) is null or v.result_scope = :scope)
                           and (cast(:emp as uuid) is null or v.employment_id = :emp)
                           and (cast(:older as int) is null or v.result_version < :older)""")
                .param("t", tenant()).param("p", attPeriodId).param("scope", scope).param("emp", employmentId)
                .param("older", olderThan).query(UUID.class).list();
    }

    // ============================================================================================ snapshots

    public UUID insertSnapshot(UUID runId, LocalDate periodMonth, UUID employmentId, int calcSeq, String payload,
            String sha256, Map<String, Object> sourceVersions) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.run_input_snapshot (tenant_id, id, period_month, run_id, employment_id, calc_seq,
                               payload, payload_sha256, source_versions, created_by)
                        values (:t, :id, :pm, :r, :e, :seq, cast(:p as jsonb), :sha, cast(:sv as jsonb), :u)""")
                .param("t", tenant()).param("id", id).param("pm", periodMonth).param("r", runId)
                .param("e", employmentId).param("seq", calcSeq).param("p", payload).param("sha", sha256)
                .param("sv", json(sourceVersions)).param("u", user()).update();
        return id;
    }

    /** The snapshots of one calculation attempt, by employment. */
    public Map<UUID, Snapshot> snapshots(UUID runId, LocalDate periodMonth, int calcSeq, Collection<UUID> employments) {
        Map<UUID, Snapshot> out = new LinkedHashMap<>();
        if (employments.isEmpty()) {
            return out;
        }
        db.jdbc().sql("""
                        select id, employment_id, calc_seq, payload::text, payload_sha256 from pay.run_input_snapshot
                         where tenant_id = :t and period_month = :pm and run_id = :r and calc_seq = :seq
                           and employment_id in (:emps)""")
                .param("t", tenant()).param("pm", periodMonth).param("r", runId).param("seq", calcSeq)
                .param("emps", employments)
                .query((rs, n) -> new Snapshot(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                        rs.getString(4), rs.getString(5)))
                .list().forEach(s -> out.put(s.employmentId(), s));
        return out;
    }

    public Optional<Snapshot> snapshot(UUID snapshotId, LocalDate periodMonth) {
        return db.jdbc().sql("""
                        select id, employment_id, calc_seq, payload::text, payload_sha256 from pay.run_input_snapshot
                         where tenant_id = :t and period_month = :pm and id = :id""")
                .param("t", tenant()).param("pm", periodMonth).param("id", snapshotId)
                .query((rs, n) -> new Snapshot(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                        rs.getString(4), rs.getString(5)))
                .optional();
    }

    // ============================================================================================ results

    public List<EmployeeRow> employees(UUID runId, String status) {
        return db.jdbc().sql(EMP + " where e.tenant_id = :t and e.run_id = :r"
                        + (status == null ? "" : " and e.status = :st") + " order by p.employee_no, e.employment_id")
                .param("t", tenant()).param("r", runId).param("st", status == null ? "" : status)
                .query(RunStore::employee).list();
    }

    public Optional<EmployeeRow> employee(UUID runId, UUID employmentId) {
        return db.jdbc().sql(EMP + " where e.tenant_id = :t and e.run_id = :r and e.employment_id = :emp")
                .param("t", tenant()).param("r", runId).param("emp", employmentId).query(RunStore::employee)
                .optional();
    }

    /** Amount per component of each employment of the run as calculated now (before a rewrite). */
    public Map<UUID, Map<String, BigDecimal>> componentAmounts(UUID runId, LocalDate periodMonth,
            Collection<UUID> employments) {
        Map<UUID, Map<String, BigDecimal>> out = new HashMap<>();
        if (employments != null && employments.isEmpty()) {
            return out;
        }
        db.jdbc().sql("""
                        select employment_id, component_code, sum(amount) from pay.result_line
                         where tenant_id = :t and period_month = :pm and run_id = :r"""
                        + (employments == null ? "" : " and employment_id in (:emps)")
                        + " group by employment_id, component_code")
                .param("t", tenant()).param("pm", periodMonth).param("r", runId)
                .param("emps", employments == null ? List.of(Ids.newId()) : employments)
                .query((rs, n) -> {
                    out.computeIfAbsent(rs.getObject(1, UUID.class), k -> new java.util.TreeMap<>())
                            .put(rs.getString(2), rs.getBigDecimal(3));
                    return null;
                }).list();
        return out;
    }

    /** The calc_seq of the current result of each employment of the run. */
    public Map<UUID, Integer> resultSeqs(UUID runId) {
        Map<UUID, Integer> out = new HashMap<>();
        db.jdbc().sql("select employment_id, calc_seq from pay.run_employee where tenant_id = :t and run_id = :r")
                .param("t", tenant()).param("r", runId)
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class), rs.getInt(2))).list();
        return out;
    }

    public void deleteResults(UUID runId, Collection<UUID> employments) {
        if (employments.isEmpty()) {
            return;
        }
        db.jdbc().sql("delete from pay.run_employee where tenant_id = :t and run_id = :r and employment_id in (:e)")
                .param("t", tenant()).param("r", runId).param("e", employments).update();
    }

    public UUID insertEmployee(UUID runId, LocalDate periodMonth, NewEmployee e) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.run_employee (tenant_id, id, run_id, employment_id, person_id, legal_entity_id,
                               org_unit_id, cost_centre_id, period_month, chunk_no, calc_seq, input_snapshot_id, status, pay_basis,
                               gross_amount, taxable_income_amount, si_ee_amount, si_er_amount, pit_amount,
                               deduction_amount, net_amount, employer_cost_amount, exception_count, exceptions,
                               contributions, result_sha256, recoveries, created_by)
                        values (:t, :id, :r, :e, :p, :le, :ou, :cc, :pm, :chunk, :seq, :snap, :st, :basis, :gross, :tax,
                                :ee, :er, :pit, :ded, :net, :cost, :xc, cast(:x as jsonb), cast(:c as jsonb), :sha,
                                cast(:rec as jsonb), :u)""")
                .param("t", tenant()).param("id", id).param("r", runId).param("e", e.employmentId())
                .param("p", e.personId()).param("le", e.legalEntityId()).param("ou", e.orgUnitId())
                .param("cc", e.costCentreId()).param("pm", periodMonth).param("chunk", e.chunkNo()).param("seq", e.calcSeq())
                .param("snap", e.inputSnapshotId()).param("st", e.status()).param("basis", e.payBasis())
                .param("gross", e.gross()).param("tax", e.taxable()).param("ee", e.siEe()).param("er", e.siEr())
                .param("pit", e.pit()).param("ded", e.deductions()).param("net", e.net())
                .param("cost", e.employerCost()).param("xc", e.exceptions().size())
                .param("x", json(e.exceptions())).param("c", json(e.contributions())).param("sha", e.resultSha256())
                .param("rec", json(e.recoveries() == null ? List.of() : e.recoveries())).param("u", user()).update();
        return id;
    }

    public void insertLines(UUID runId, UUID runEmployeeId, UUID employmentId, LocalDate periodMonth,
            List<NewLine> lines) {
        for (NewLine l : lines) {
            String key = l.segmentFrom() == null && l.segmentTo() == null ? "-"
                    : l.segmentFrom() + ".." + l.segmentTo();
            db.jdbc().sql("""
                            insert into pay.result_line (tenant_id, period_month, run_id, run_employee_id, employment_id,
                                   component_id, component_code, line_seq, segment_key, segment_from, segment_to, qty,
                                   rate, amount, amount_unrounded, taxable_amount, exempt_amount, source_ref,
                                   retro_of_period, created_by)
                            values (:t, :pm, :r, :re, :e, :c, :code, :seq, :key, :f, :to, :q, :rate, :a, :au, :tax,
                                    :ex, cast(:src as jsonb), :rp, :u)""")
                    .param("t", tenant()).param("pm", periodMonth).param("r", runId).param("re", runEmployeeId)
                    .param("e", employmentId).param("c", l.componentId()).param("code", l.componentCode())
                    .param("seq", l.lineSeq()).param("key", key).param("f", l.segmentFrom())
                    .param("to", l.segmentTo()).param("q", l.qty()).param("rate", l.rate()).param("a", l.amount())
                    .param("au", l.amountUnrounded()).param("tax", l.taxable()).param("ex", l.exempt())
                    .param("src", json(l.sourceRef())).param("rp", retroOf(l.sourceRef())).param("u", user())
                    .update();
        }
    }

    /** The origin month of a retro line ({@code detail} = {@code RETRO:yyyy-MM}, US-PAY-086); null otherwise. */
    static LocalDate retroOf(Map<String, Object> sourceRef) {
        Object d = sourceRef == null ? null : sourceRef.get("detail");
        if (d instanceof String s && s.startsWith("RETRO:") && s.length() >= 13) {
            return LocalDate.parse(s.substring(6, 13) + "-01");
        }
        return null;
    }

    public List<LineRow> lines(UUID runId, LocalDate periodMonth, UUID runEmployeeId) {
        return db.jdbc().sql("""
                        select l.component_code, c.name, c.component_type, l.line_seq, l.segment_key, l.segment_from,
                               l.segment_to, l.qty, l.rate, l.amount, l.amount_unrounded, l.taxable_amount,
                               l.exempt_amount, l.source_ref::text
                          from pay.result_line l
                          join pay.salary_component c on c.tenant_id = l.tenant_id and c.id = l.component_id
                         where l.tenant_id = :t and l.period_month = :pm and l.run_id = :r and l.run_employee_id = :re
                         order by l.line_seq""")
                .param("t", tenant()).param("pm", periodMonth).param("r", runId).param("re", runEmployeeId)
                .query((rs, n) -> new LineRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                        rs.getString(5), rs.getObject(6, LocalDate.class), rs.getObject(7, LocalDate.class),
                        rs.getBigDecimal(8), rs.getBigDecimal(9), rs.getBigDecimal(10), rs.getBigDecimal(11),
                        rs.getBigDecimal(12), rs.getBigDecimal(13), rs.getString(14)))
                .list();
    }

    /** The net of the employment in its last approved regular run before {@code periodMonth} (variance check). */
    public Map<UUID, BigDecimal> previousNets(Collection<UUID> employments, LocalDate periodMonth) {
        Map<UUID, BigDecimal> out = new HashMap<>();
        if (employments.isEmpty()) {
            return out;
        }
        db.jdbc().sql("""
                        select distinct on (e.employment_id) e.employment_id, e.net_amount
                          from pay.run_employee e
                          join pay.payroll_run r on r.tenant_id = e.tenant_id and r.id = e.run_id
                         where e.tenant_id = :t and e.employment_id in (:emps) and r.run_type = 'REGULAR'
                           and r.status in ('APPROVED', 'PAID', 'CLOSED') and r.period_month < :pm
                         order by e.employment_id, r.period_month desc""")
                .param("t", tenant()).param("emps", employments).param("pm", periodMonth)
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class), rs.getBigDecimal(2))).list();
        return out;
    }

    public Set<UUID> personsWithBank(Collection<UUID> persons, LocalDate asOf) {
        if (persons.isEmpty()) {
            return Set.of();
        }
        return new java.util.HashSet<>(db.jdbc().sql("""
                        select distinct person_id from pay.ext_hr_bank_split
                         where tenant_id = :t and person_id in (:p) and status = 'ACTIVE'
                           and valid_from <= :d and (valid_to is null or valid_to > :d)""")
                .param("t", tenant()).param("p", persons).param("d", asOf).query(UUID.class).list());
    }

    /** ACTIVE accounts per person in the local projection (fallback of the PAY-P2-25 check without People). */
    public Map<UUID, Integer> bankAccountCounts(Collection<UUID> persons, LocalDate asOf) {
        Map<UUID, Integer> out = new HashMap<>();
        if (persons.isEmpty()) {
            return out;
        }
        db.jdbc().sql("""
                        select person_id, count(*) from pay.ext_hr_bank_split
                         where tenant_id = :t and person_id in (:p) and status = 'ACTIVE'
                           and valid_from <= :d and (valid_to is null or valid_to > :d)
                         group by person_id""")
                .param("t", tenant()).param("p", persons).param("d", asOf)
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class), rs.getInt(2))).list();
        return out;
    }

    // ============================================================================================ components

    /**
     * Component ids by code; the kernel's own codes are seeded as system components when missing, with their
     * bilingual names ({@link SystemComponentNames}). A system row still named after its code (seeded before
     * FE-BUG-019) gets the names; a renamed one is left alone.
     */
    public Map<String, UUID> componentIds(Map<String, String> systemCodes) {
        for (Map.Entry<String, String> e : systemCodes.entrySet()) {
            SystemComponentNames.Name name = SystemComponentNames.of(e.getKey());
            db.jdbc().sql("""
                            insert into pay.salary_component (tenant_id, code, name, name_en, component_type, is_system,
                                   created_by, updated_by)
                            values (:t, :code, :name, :nameEn, :type, true, :u, :u)
                            on conflict (tenant_id, code) do update
                               set name = excluded.name, name_en = excluded.name_en, updated_by = excluded.updated_by,
                                   version = pay.salary_component.version + 1
                             where pay.salary_component.is_system
                               and pay.salary_component.name = pay.salary_component.code
                               and excluded.name <> excluded.code""")
                    .param("t", tenant()).param("code", e.getKey()).param("name", name.vi())
                    .param("nameEn", name.en()).param("type", e.getValue()).param("u", user()).update();
        }
        Map<String, UUID> out = new HashMap<>();
        db.jdbc().sql("select code, id from pay.salary_component where tenant_id = :t").param("t", tenant())
                .query((rs, n) -> out.put(rs.getString(1), rs.getObject(2, UUID.class))).list();
        return out;
    }

    // ============================================================================================ change report

    public void deleteChanges(UUID runId, Integer beforeSeq) {
        db.jdbc().sql("delete from pay.run_calc_change where tenant_id = :t and run_id = :r"
                        + (beforeSeq == null ? "" : " and calc_seq < :seq"))
                .param("t", tenant()).param("r", runId).param("seq", beforeSeq == null ? 0 : beforeSeq).update();
    }

    public void insertChange(UUID runId, int calcSeq, int previousSeq, UUID employmentId, String kind, String code,
            BigDecimal previous, BigDecimal current, BigDecimal delta) {
        db.jdbc().sql("""
                        insert into pay.run_calc_change (tenant_id, run_id, calc_seq, previous_calc_seq, employment_id,
                               change_kind, component_code, previous_amount, current_amount, delta_amount, created_by)
                        values (:t, :r, :seq, :prev, :e, :k, :c, :pa, :ca, :d, :u)""")
                .param("t", tenant()).param("r", runId).param("seq", calcSeq).param("prev", previousSeq)
                .param("e", employmentId).param("k", kind).param("c", code).param("pa", previous)
                .param("ca", current).param("d", delta).param("u", user()).update();
    }

    public List<ChangeRow> changes(UUID runId) {
        return db.jdbc().sql("""
                        select c.employment_id, p.employee_no, p.full_name, c.calc_seq, c.previous_calc_seq,
                               c.change_kind, c.component_code, c.previous_amount, c.current_amount, c.delta_amount
                          from pay.run_calc_change c
                          left join pay.employee_pay_profile p on p.tenant_id = c.tenant_id
                               and p.employment_id = c.employment_id
                         where c.tenant_id = :t and c.run_id = :r
                         order by p.employee_no, c.employment_id, c.component_code""")
                .param("t", tenant()).param("r", runId)
                .query((rs, n) -> new ChangeRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getInt(4), rs.getInt(5), rs.getString(6), rs.getString(7), rs.getBigDecimal(8),
                        rs.getBigDecimal(9), rs.getBigDecimal(10)))
                .list();
    }

    // ============================================================================================ change detection

    /** People and input facts of the run's employments recorded after {@code cut} (US-PAY-032, M7). */
    public List<String> changedSince(UUID runId, UUID payPeriodId, String inputRunType, Instant cut) {
        if (cut == null) {
            return List.of();
        }
        OffsetDateTime at = OffsetDateTime.ofInstant(cut, java.time.ZoneOffset.UTC);
        return db.jdbc().sql("""
                        with emp as (select employment_id from pay.run_employee where tenant_id = :t and run_id = :r)
                        select 'SALARY:' || s.employment_id from pay.ext_hr_salary s
                         where s.tenant_id = :t and s.employment_id in (select employment_id from emp)
                           and (s.recorded_at > :cut or s.superseded_at > :cut)
                        union
                        select 'PROFILE:' || p.employment_id from pay.employee_pay_profile p
                         where p.tenant_id = :t and p.employment_id in (select employment_id from emp)
                           and p.updated_at > :cut
                        union
                        select 'INPUT:' || v.employment_id from pay.variable_input v
                         where v.tenant_id = :t and v.pay_period_id = :pp and v.target_run_type = :rt
                           and v.updated_at > :cut and v.status <> 'CONSUMED'
                        order by 1""")
                .param("t", tenant()).param("r", runId).param("pp", payPeriodId).param("rt", inputRunType)
                .param("cut", at).query(String.class).list();
    }

    // ============================================================================================ approval postings

    /** Variable inputs used by the approved run become CONSUMED (BR-PAY-029). */
    public int consumeInputs(UUID runId, Collection<UUID> inputIds) {
        if (inputIds.isEmpty()) {
            return 0;
        }
        return db.jdbc().sql("""
                        update pay.variable_input set status = 'CONSUMED', consumed_run_id = :r, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id in (:ids) and status = 'ACTIVE'""")
                .param("r", runId).param("u", user()).param("t", tenant()).param("ids", inputIds).update();
    }

    public int restoreInputs(UUID runId) {
        return db.jdbc().sql("""
                        update pay.variable_input set status = 'ACTIVE', consumed_run_id = null, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and consumed_run_id = :r and status = 'CONSUMED'""")
                .param("r", runId).param("u", user()).param("t", tenant()).update();
    }

    /** The PENDING finalisation lines paid / withheld by the approved run become INCLUDED (US-PAY-080). */
    public int includeFinalisationLines(UUID runId, Collection<UUID> lineIds) {
        if (lineIds.isEmpty()) {
            return 0;
        }
        return db.jdbc().sql("""
                        update pay.pit_finalisation_line
                           set adjustment_status = 'INCLUDED', adjustment_run_id = :r
                         where tenant_id = :t and id in (:ids) and adjustment_status = 'PENDING'""")
                .param("r", runId).param("t", tenant()).param("ids", lineIds).update();
    }

    public int restoreFinalisationLines(UUID runId) {
        return db.jdbc().sql("""
                        update pay.pit_finalisation_line
                           set adjustment_status = 'PENDING', adjustment_run_id = null
                         where tenant_id = :t and adjustment_run_id = :r and adjustment_status = 'INCLUDED'""")
                .param("r", runId).param("t", tenant()).update();
    }

    /** Year-to-date balances of the approved run, one row per employment x code (source RUN). */
    public int postYtd(UUID runId, LocalDate taxMonth, Collection<String> lineCodes) {
        int n = db.jdbc().sql("""
                        insert into pay.ytd_balance (tenant_id, employment_id, legal_entity_id, tax_year, balance_month,
                               balance_code, amount, source, run_id, created_by)
                        select e.tenant_id, e.employment_id, e.legal_entity_id, :y, :m, x.code, x.amount, 'RUN', e.run_id, :u
                          from pay.run_employee e
                          cross join lateral (values ('GROSS', e.gross_amount), ('TAXABLE', e.taxable_income_amount),
                                                     ('PIT_WITHHELD', e.pit_amount), ('NET', e.net_amount)) x(code, amount)
                         where e.tenant_id = :t and e.run_id = :r and x.amount <> 0""")
                .param("y", taxMonth.getYear()).param("m", taxMonth).param("u", user()).param("t", tenant())
                .param("r", runId).update();
        if (!lineCodes.isEmpty()) {
            n += db.jdbc().sql("""
                            insert into pay.ytd_balance (tenant_id, employment_id, legal_entity_id, tax_year,
                                   balance_month, balance_code, amount, source, run_id, created_by)
                            select l.tenant_id, l.employment_id, e.legal_entity_id, :y, :m, l.component_code,
                                   sum(l.amount), 'RUN', l.run_id, :u
                              from pay.result_line l
                              join pay.run_employee e on e.tenant_id = l.tenant_id and e.id = l.run_employee_id
                             where l.tenant_id = :t and l.run_id = :r and l.component_code in (:codes)
                             group by l.tenant_id, l.employment_id, e.legal_entity_id, l.component_code, l.run_id
                            having sum(l.amount) <> 0""")
                    .param("y", taxMonth.getYear()).param("m", taxMonth).param("u", user()).param("t", tenant())
                    .param("r", runId).param("codes", lineCodes).update();
        }
        return n;
    }

    public int deleteYtd(UUID runId) {
        return db.jdbc().sql("delete from pay.ytd_balance where tenant_id = :t and run_id = :r and source = 'RUN'")
                .param("t", tenant()).param("r", runId).update();
    }

    // ============================================================================================ unlock

    public UUID insertUnlockRequest(UUID runId, String reason) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.run_unlock_request (tenant_id, id, run_id, reason, requested_by, created_by,
                               updated_by)
                        values (:t, :id, :r, :reason, :u, :u, :u)""")
                .param("t", tenant()).param("id", id).param("r", runId).param("reason", reason).param("u", user())
                .update();
        return id;
    }

    public Optional<UnlockRequest> unlockRequest(UUID id, boolean lock) {
        return db.jdbc().sql(UNLOCK + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(RunStore::unlock).optional();
    }

    public List<UnlockRequest> unlockRequests(UUID runId) {
        return db.jdbc().sql(UNLOCK + " where tenant_id = :t and run_id = :r order by requested_at")
                .param("t", tenant()).param("r", runId).query(RunStore::unlock).list();
    }

    public void unlockRequestWorkflow(UUID id, UUID instanceId) {
        db.jdbc().sql("""
                        update pay.run_unlock_request set workflow_instance_id = :w, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("w", instanceId).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    public void unlockRequestDecided(UUID id, String status, UUID decidedBy, Integer unlockSeq, String failure) {
        db.jdbc().sql("""
                        update pay.run_unlock_request
                           set status = :s, decided_by = :d, decided_at = now(), unlock_seq = :seq, failure = :f,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id and status = 'PENDING'""")
                .param("s", status).param("d", decidedBy).param("seq", unlockSeq).param("f", failure)
                .param("u", user()).param("t", tenant()).param("id", id).update();
    }

    /**
     * Applies an approved unlock (BR-PAY-071): the run_unlock log row, the approved results copied to
     * run_result_history, then UNLOCKED with the next unlock_seq.
     */
    public int unlock(RunRow run, String reason, UUID requestedBy, UUID approvedBy, UUID workflowInstanceId) {
        int seq = run.unlockSeq() + 1;
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("headcount", run.headcount());
        totals.put("gross", run.grossTotal());
        totals.put("net", run.netTotal());
        totals.put("pit", run.pitTotal());
        totals.put("siEe", run.siEeTotal());
        totals.put("siEr", run.siErTotal());
        totals.put("employerCost", run.employerCostTotal());
        db.jdbc().sql("""
                        insert into pay.run_unlock (tenant_id, run_id, unlock_seq, prior_status, prior_approved_at,
                               prior_approved_by, prior_totals, reason, requested_by, approved_by, workflow_instance_id,
                               created_by)
                        values (:t, :r, :seq, 'APPROVED', :at, :by, cast(:tot as jsonb), :reason, :req, :appr, :w, :u)""")
                .param("t", tenant()).param("r", run.id()).param("seq", seq)
                .param("at", OffsetDateTime.ofInstant(run.approvedAt(), java.time.ZoneOffset.UTC))
                .param("by", run.approvedBy()).param("tot", json(totals)).param("reason", reason)
                .param("req", requestedBy).param("appr", approvedBy).param("w", workflowInstanceId)
                .param("u", user()).update();
        db.jdbc().sql("""
                        insert into pay.run_result_history (tenant_id, run_id, unlock_seq, run_employee_id, employment_id,
                               period_month, input_snapshot_id, header, lines, result_sha256, archived_by)
                        select e.tenant_id, e.run_id, :seq, e.id, e.employment_id, e.period_month, e.input_snapshot_id,
                               to_jsonb(e), coalesce((select jsonb_agg(to_jsonb(l) order by l.line_seq)
                                                        from pay.result_line l
                                                       where l.tenant_id = e.tenant_id and l.period_month = e.period_month
                                                         and l.run_employee_id = e.id), '[]'::jsonb),
                               e.result_sha256, :u
                          from pay.run_employee e
                         where e.tenant_id = :t and e.run_id = :r""")
                .param("seq", seq).param("u", user()).param("t", tenant()).param("r", run.id()).update();
        db.jdbc().sql("""
                        update pay.payroll_run
                           set status = 'UNLOCKED', unlock_seq = :seq, unlocked_at = now(), updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :r and status = 'APPROVED'""")
                .param("seq", seq).param("u", user()).param("t", tenant()).param("r", run.id()).update();
        return seq;
    }

    public int historyCount(UUID runId, int unlockSeq) {
        return db.jdbc().sql("""
                        select count(*) from pay.run_result_history where tenant_id = :t and run_id = :r
                           and unlock_seq = :s""")
                .param("t", tenant()).param("r", runId).param("s", unlockSeq).query(Integer.class).single();
    }

    // ============================================================================================ mapping

    private static final String RUN = "select * from pay.payroll_run\n";

    private static final String ATT = "select * from pay.run_attendance_version\n";

    private static final String UNLOCK = "select * from pay.run_unlock_request\n";

    private static final String EMP = """
            select e.*, p.employee_no, p.full_name
              from pay.run_employee e
              left join pay.employee_pay_profile p on p.tenant_id = e.tenant_id and p.employment_id = e.employment_id
            """;

    static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static Integer integer(ResultSet rs, String col) throws SQLException {
        int v = rs.getInt(col);
        return rs.wasNull() ? null : v;
    }

    static Long longOrNull(ResultSet rs, String col) throws SQLException {
        long v = rs.getLong(col);
        return rs.wasNull() ? null : v;
    }

    static RunRow run(ResultSet rs, int n) throws SQLException {
        return new RunRow(rs.getObject("id", UUID.class), rs.getString("run_no"),
                rs.getObject("pay_group_id", UUID.class), rs.getObject("pay_period_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("period_month", LocalDate.class),
                rs.getString("run_type"), rs.getString("run_subtype_code"), rs.getString("calc_mode"),
                rs.getString("status"), rs.getString("calc_phase"), rs.getInt("calc_seq"),
                instant(rs, "calc_started_at"), instant(rs, "calc_finished_at"), rs.getString("calc_error"),
                integer(rs, "chunk_count"), rs.getInt("chunks_done"), rs.getString("pit_month_mode"),
                rs.getObject("tax_month", LocalDate.class), rs.getObject("payment_date", LocalDate.class),
                rs.getObject("config_snapshot_id", UUID.class), rs.getObject("legal_pack_id", UUID.class),
                longOrNull(rs, "legal_pack_version"), rs.getString("config_version"), rs.getString("code_version"),
                instant(rs, "people_watermark"), instant(rs, "input_cutoff_at"), rs.getBoolean("is_stale"),
                rs.getString("stale_reason"), rs.getBoolean("inputs_changed"),
                rs.getObject("workflow_instance_id", UUID.class), rs.getInt("approval_version"),
                instant(rs, "submitted_at"), rs.getObject("submitted_by", UUID.class), instant(rs, "approved_at"),
                rs.getObject("approved_by", UUID.class), instant(rs, "rejected_at"),
                rs.getObject("rejected_by", UUID.class), instant(rs, "cancelled_at"),
                rs.getObject("cancelled_by", UUID.class), rs.getString("cancel_reason"), instant(rs, "paid_at"),
                instant(rs, "closed_at"), rs.getInt("unlock_seq"), instant(rs, "unlocked_at"),
                rs.getObject("final_settlement_id", UUID.class), integer(rs, "headcount"),
                rs.getBigDecimal("gross_total"), rs.getBigDecimal("net_total"), rs.getBigDecimal("pit_total"),
                rs.getBigDecimal("si_ee_total"), rs.getBigDecimal("si_er_total"),
                rs.getBigDecimal("employer_cost_total"), instant(rs, "created_at"),
                rs.getObject("created_by", UUID.class), rs.getInt("version"), rs.getString("population_filter"),
                textList(rs.getArray("enabled_components")));
    }

    static List<String> textList(java.sql.Array a) throws SQLException {
        if (a == null) {
            return null;
        }
        List<String> out = new ArrayList<>();
        for (Object v : (Object[]) a.getArray()) {
            out.add(String.valueOf(v));
        }
        return out;
    }

    static AttVersion att(ResultSet rs, int n) throws SQLException {
        return new AttVersion(rs.getObject("id", UUID.class), rs.getObject("att_period_id", UUID.class),
                rs.getObject("att_result_id", UUID.class), rs.getInt("result_version"), rs.getString("result_scope"),
                rs.getString("result_kind"), rs.getObject("employment_id", UUID.class),
                rs.getString("result_checksum"), rs.getString("hold_status"), rs.getObject("att_hold_id", UUID.class),
                instant(rs, "hold_acquired_at"), instant(rs, "hold_released_at"), rs.getString("release_reason"),
                instant(rs, "locked_confirmed_at"), instant(rs, "superseded_at"));
    }

    static EmployeeRow employee(ResultSet rs, int n) throws SQLException {
        return new EmployeeRow(rs.getObject("id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("person_id", UUID.class), rs.getObject("org_unit_id", UUID.class), rs.getInt("chunk_no"),
                rs.getInt("calc_seq"), rs.getObject("input_snapshot_id", UUID.class), rs.getString("status"),
                rs.getString("pay_basis"), rs.getBigDecimal("gross_amount"), rs.getBigDecimal("taxable_income_amount"),
                rs.getBigDecimal("si_ee_amount"), rs.getBigDecimal("si_er_amount"), rs.getBigDecimal("pit_amount"),
                rs.getBigDecimal("deduction_amount"), rs.getBigDecimal("net_amount"),
                rs.getBigDecimal("employer_cost_amount"), rs.getInt("exception_count"), rs.getString("exceptions"),
                rs.getString("contributions"), rs.getString("result_sha256"), rs.getString("employee_no"),
                rs.getString("full_name"), rs.getString("recoveries"));
    }

    static UnlockRequest unlock(ResultSet rs, int n) throws SQLException {
        return new UnlockRequest(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class),
                rs.getString("reason"), rs.getObject("requested_by", UUID.class), instant(rs, "requested_at"),
                rs.getObject("workflow_instance_id", UUID.class), rs.getString("status"),
                rs.getObject("decided_by", UUID.class), instant(rs, "decided_at"), integer(rs, "unlock_seq"),
                rs.getString("failure"), rs.getInt("version"));
    }

    /** Helper for callers that build id lists. */
    public static List<UUID> ids(Collection<UUID> c) {
        return new ArrayList<>(c);
    }
}
