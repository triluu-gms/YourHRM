package vn.yourhrm.payroll.internal.infra.reversal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.reversal.Reversals;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the reversal of a paid run (BR-PAY-079): {@code pay.run_reversal} and the reversal run itself (a CORRECTION
 * run whose employees and result lines are the original's with the sign changed). Runs in the caller's Payroll
 * transaction.
 */
@Component
public class ReversalStore {

    /** A reversal request. */
    public record Request(UUID id, UUID originalRunId, UUID reversalRunId, UUID legalEntityId, String reason,
            UUID requestedBy, Instant requestedAt, UUID workflowInstanceId, String status, UUID decidedBy,
            Instant decidedAt, String failure, int version) {
    }

    private static final String COLUMNS = """
            select id, original_run_id, reversal_run_id, legal_entity_id, reason, requested_by, requested_at,
                   workflow_instance_id, status, decided_by, decided_at, failure, version
              from pay.run_reversal""";

    private final PayDb db;

    public ReversalStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    // ------------------------------------------------------------------------------------------------ requests

    public UUID insert(UUID originalRunId, UUID legalEntityId, String reason) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.run_reversal (tenant_id, id, original_run_id, legal_entity_id, reason,
                               requested_by, created_by, updated_by)
                        values (:t, :id, :r, :le, :reason, :u, :u, :u)""")
                .param("t", tenant()).param("id", id).param("r", originalRunId).param("le", legalEntityId)
                .param("reason", reason).param("u", user()).update();
        return id;
    }

    public Optional<Request> find(UUID id, boolean lock) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(ReversalStore::row).optional();
    }

    public List<Request> ofRun(UUID originalRunId) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and original_run_id = :r order by requested_at desc")
                .param("t", tenant()).param("r", originalRunId).query(ReversalStore::row).list();
    }

    /** The applied reversal whose reversal run is {@code reversalRunId}, if any. */
    public Optional<Request> ofReversalRun(UUID reversalRunId) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and reversal_run_id = :r")
                .param("t", tenant()).param("r", reversalRunId).query(ReversalStore::row).optional();
    }

    public void workflow(UUID id, UUID instanceId) {
        db.jdbc().sql("""
                        update pay.run_reversal set workflow_instance_id = :w, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id and workflow_instance_id is null""")
                .param("w", instanceId).param("u", user()).param("t", tenant()).param("id", id).update();
    }

    /** Closes a PENDING request (REJECTED, WITHDRAWN, FAILED or APPLIED with the reversal run). */
    public int decided(UUID id, String status, UUID decidedBy, UUID reversalRunId, String failure) {
        return db.jdbc().sql("""
                        update pay.run_reversal
                           set status = :s, decided_by = :d, decided_at = case when cast(:d as uuid) is null then null else now() end,
                               reversal_run_id = :rr, failure = :f, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id and status = 'PENDING'""")
                .param("s", status).param("d", decidedBy).param("rr", reversalRunId).param("f", failure)
                .param("u", user()).param("t", tenant()).param("id", id).update();
    }

    // ------------------------------------------------------------------------------------------------ reversal run

    /**
     * Inserts the reversal run of {@code originalRunId}: a DRAFT CORRECTION run (subtype REVERSAL) of the same pay group,
     * period, legal entity and tax month, carrying the original's reproducibility stamps, calculation DONE and FINAL.
     */
    public UUID insertReversalRun(UUID originalRunId, String runNo, java.time.LocalDate taxMonth) {
        UUID id = Ids.newId();
        int n = db.jdbc().sql("""
                        insert into pay.payroll_run (tenant_id, id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                               period_month, run_type, run_subtype_code, calc_mode, status, calc_phase, calc_seq,
                               calc_started_at, calc_finished_at, chunk_count, chunks_done, pit_month_mode, tax_month,
                               payment_date, currency_code, config_snapshot_id, legal_pack_id, legal_pack_version,
                               override_version, config_version, code_version, people_watermark, input_cutoff_at,
                               reverses_run_id, created_by, updated_by)
                        select tenant_id, :id, :no, pay_group_id, pay_period_id, legal_entity_id, period_month,
                               'CORRECTION', :sub, 'FINAL', 'DRAFT', 'DONE', 1, now(), now(), 1, 1, pit_month_mode,
                               :tm, payment_date, currency_code, config_snapshot_id, legal_pack_id,
                               legal_pack_version, override_version, config_version, code_version, people_watermark,
                               input_cutoff_at, id, :u, :u
                          from pay.payroll_run where tenant_id = :t and id = :r""")
                .param("id", id).param("no", runNo).param("sub", Reversals.SUBTYPE).param("tm", taxMonth).param("u", user())
                .param("t", tenant()).param("r", originalRunId).update();
        if (n != 1) {
            throw new IllegalStateException("Run " + originalRunId + " not found");
        }
        return id;
    }

    /**
     * Copies the original's employees (not ERROR) and their result lines into the reversal run with every amount of the
     * opposite sign (quantities too, rates kept); a line's source points at the original line. Returns the employees.
     */
    public int copyNegated(UUID originalRunId, UUID reversalRunId) {
        int employees = db.jdbc().sql("""
                        insert into pay.run_employee (tenant_id, id, run_id, employment_id, person_id, legal_entity_id,
                               org_unit_id, cost_centre_id, period_month, chunk_no, calc_seq, input_snapshot_id, status,
                               pay_basis, gross_amount, taxable_income_amount, si_ee_amount, si_er_amount, pit_amount,
                               deduction_amount, net_amount, employer_cost_amount, currency_code, fx_rate,
                               exception_count, created_by)
                        select tenant_id, sys.uuid_v7(), :rev, employment_id, person_id, legal_entity_id, org_unit_id,
                               cost_centre_id, period_month, 0, 1, input_snapshot_id,
                               case when status = 'EXCLUDED' then 'EXCLUDED' else 'OK' end, pay_basis, -gross_amount,
                               -taxable_income_amount, -si_ee_amount, -si_er_amount, -pit_amount, -deduction_amount,
                               -net_amount, -employer_cost_amount, currency_code, fx_rate, 0, :u
                          from pay.run_employee
                         where tenant_id = :t and run_id = :orig and status <> 'ERROR'""")
                .param("rev", reversalRunId).param("u", user()).param("t", tenant()).param("orig", originalRunId)
                .update();
        db.jdbc().sql("""
                        insert into pay.result_line (tenant_id, id, period_month, run_id, run_employee_id, employment_id,
                               component_id, component_code, component_version_id, line_seq, segment_key, segment_from,
                               segment_to, qty, rate, amount, amount_unrounded, taxable_amount, exempt_amount,
                               si_basis_amount, tu_basis_amount, retro_of_period, source_ref, created_by)
                        select l.tenant_id, sys.uuid_v7(), l.period_month, :rev, n.id, l.employment_id, l.component_id,
                               l.component_code, l.component_version_id, l.line_seq, l.segment_key, l.segment_from,
                               l.segment_to, -l.qty, l.rate, -l.amount, -l.amount_unrounded, -l.taxable_amount,
                               -l.exempt_amount, -l.si_basis_amount, -l.tu_basis_amount, l.retro_of_period,
                               jsonb_build_object('type', 'pay.RunReversal', 'runId', cast(:orig as text),
                                                  'lineId', cast(l.id as text)), :u
                          from pay.result_line l
                          join pay.run_employee o on o.tenant_id = l.tenant_id and o.id = l.run_employee_id
                                                 and o.run_id = :orig and o.status <> 'ERROR'
                          join pay.run_employee n on n.tenant_id = l.tenant_id and n.run_id = :rev
                                                 and n.employment_id = o.employment_id
                         where l.tenant_id = :t and l.run_id = :orig and l.period_month = o.period_month""")
                .param("rev", reversalRunId).param("u", user()).param("t", tenant()).param("orig", originalRunId)
                .update();
        return employees;
    }

    /**
     * PAY-P2-10: the original's PIT withholding rows copied into the reversal run with every amount of the opposite sign,
     * in the reversal's tax month (dependant count 0: a reversal claims no deduction of its own). Returns the rows.
     */
    public int copyNegatedPit(UUID originalRunId, UUID reversalRunId, java.time.LocalDate taxMonth) {
        return db.jdbc().sql("""
                        insert into pay.pit_withholding (tenant_id, run_id, run_employee_id, employment_id, person_id,
                               legal_entity_id, tax_month, residency, method, is_family_deduction_applied,
                               gross_taxable_amount, exempt_amount, si_deduction_amount, self_deduction_amount,
                               dependant_count, dependant_deduction_amount, other_deduction_amount, assessable_amount,
                               pit_month_total, pit_already_withheld, pit_amount, pit_borne_by_employer,
                               legal_pack_version, created_by)
                        select w.tenant_id, :rev, n.id, w.employment_id, w.person_id, w.legal_entity_id, :tm,
                               w.residency, w.method, w.is_family_deduction_applied, -w.gross_taxable_amount,
                               -w.exempt_amount, -w.si_deduction_amount, -w.self_deduction_amount, 0,
                               -w.dependant_deduction_amount, -w.other_deduction_amount, -w.assessable_amount,
                               -w.pit_month_total, 0, -w.pit_amount, -w.pit_borne_by_employer, w.legal_pack_version, :u
                          from pay.pit_withholding w
                          join pay.run_employee o on o.tenant_id = w.tenant_id and o.id = w.run_employee_id
                                                 and o.run_id = :orig and o.status <> 'ERROR'
                          join pay.run_employee n on n.tenant_id = w.tenant_id and n.run_id = :rev
                                                 and n.employment_id = o.employment_id
                         where w.tenant_id = :t and w.run_id = :orig""")
                .param("rev", reversalRunId).param("tm", taxMonth).param("u", user()).param("t", tenant())
                .param("orig", originalRunId).update();
    }

    /** The original is REVERSED (from PAID or CLOSED). */
    public void reversed(UUID originalRunId) {
        int n = db.jdbc().sql("""
                        update pay.payroll_run set status = 'REVERSED', reversed_at = now(), updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id and status in ('PAID', 'CLOSED')""")
                .param("u", user()).param("t", tenant()).param("id", originalRunId).update();
        if (n != 1) {
            throw new IllegalStateException("Run " + originalRunId + " is no longer PAID or CLOSED");
        }
    }

    private static Request row(ResultSet rs, int n) throws SQLException {
        return new Request(rs.getObject("id", UUID.class), rs.getObject("original_run_id", UUID.class),
                rs.getObject("reversal_run_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("reason"), rs.getObject("requested_by", UUID.class),
                instant(rs, "requested_at"), rs.getObject("workflow_instance_id", UUID.class),
                rs.getString("status"), rs.getObject("decided_by", UUID.class), instant(rs, "decided_at"),
                rs.getString("failure"), rs.getInt("version"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
