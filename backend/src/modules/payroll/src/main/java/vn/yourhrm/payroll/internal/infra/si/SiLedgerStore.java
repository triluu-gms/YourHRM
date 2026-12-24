package vn.yourhrm.payroll.internal.infra.si;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.si_contribution} (US-PAY-064): one CURRENT row per employment x month x type; a correction
 * supersedes the current row and inserts a new one (never an update in place). Rates are fractions (0.08 = 8%).
 * Runs inside the caller's Payroll transaction; every write is row-audited by the database.
 */
@Component
public class SiLedgerStore {

    /** A row as stored. */
    public record Row(UUID id, UUID employmentId, UUID personId, UUID legalEntityId, String siUnitCode,
            LocalDate contributionMonth, String insuranceType, String source, String status,
            String exemptionReasonCode, BigDecimal basisAmount, BigDecimal capAmount, BigDecimal eeRate,
            BigDecimal erRate, BigDecimal eeAmount, BigDecimal erAmount, String ruleApplied, Long legalPackVersion,
            UUID runId, UUID importJobId, UUID adjustsId, int version) {
    }

    /** A row to insert (the reference columns depend on {@code source}). */
    public record NewRow(UUID employmentId, UUID personId, UUID legalEntityId, String siUnitCode,
            LocalDate contributionMonth, String insuranceType, String source, String status,
            String exemptionReasonCode, BigDecimal basisAmount, BigDecimal capAmount, BigDecimal eeRate,
            BigDecimal erRate, BigDecimal eeAmount, BigDecimal erAmount, String ruleApplied, Long legalPackVersion,
            UUID runId, UUID runEmployeeId, UUID importJobId, UUID adjustsId) {
    }

    private final PayDb db;

    public SiLedgerStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    private static final String COLUMNS = """
            select id, employment_id, person_id, legal_entity_id, si_unit_code, contribution_month, insurance_type,
                   source, status, exemption_reason_code, basis_amount, cap_amount, ee_rate, er_rate, ee_amount,
                   er_amount, rule_applied, legal_pack_version, run_id, import_job_id, adjusts_id, version
              from pay.si_contribution""";

    public Optional<Row> current(UUID employmentId, LocalDate month, String type) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and employment_id = :e and contribution_month = :m
                           and insurance_type = :type and superseded_at is null for update""")
                .param("t", tenant()).param("e", employmentId).param("m", month.withDayOfMonth(1))
                .param("type", type).query(SiLedgerStore::row).optional();
    }

    public Optional<Row> row(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id for update")
                .param("t", tenant()).param("id", id).query(SiLedgerStore::row).optional();
    }

    public List<Row> currentOfEmployment(UUID employmentId) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and employment_id = :e and superseded_at is null
                         order by contribution_month, insurance_type""")
                .param("t", tenant()).param("e", employmentId).query(SiLedgerStore::row).list();
    }

    /** Current rows of a legal entity's month, by employment then type. */
    public List<Row> currentOfMonth(UUID legalEntityId, LocalDate month) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and legal_entity_id = :le and contribution_month = :m
                           and superseded_at is null
                         order by employment_id, insurance_type""")
                .param("t", tenant()).param("le", legalEntityId).param("m", month.withDayOfMonth(1))
                .query(SiLedgerStore::row).list();
    }

    /** Distinct months of a person with a current row of {@code type} in one of {@code statuses}, up to a month. */
    public int months(UUID personId, String type, List<String> statuses, LocalDate upTo) {
        return db.jdbc().sql("""
                        select count(distinct contribution_month) from pay.si_contribution
                         where tenant_id = :t and person_id = :p and insurance_type = :type
                           and superseded_at is null and status in (:st) and contribution_month <= :m""")
                .param("t", tenant()).param("p", personId).param("type", type).param("st", statuses)
                .param("m", upTo.withDayOfMonth(1)).query(Integer.class).single();
    }

    // Dev2 pay-p2 (BR-PAY-079): the reversal of a run restores the rows its approval superseded

    /** Current rows posted by a run. */
    public List<Row> currentOfRun(UUID runId) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and run_id = :r and superseded_at is null
                         order by employment_id, contribution_month, insurance_type for update""")
                .param("t", tenant()).param("r", runId).query(SiLedgerStore::row).list();
    }

    /** The row {@code id} replaced (the one whose superseded_by is {@code id}). */
    public Optional<Row> predecessor(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and superseded_by = :id")
                .param("t", tenant()).param("id", id).query(SiLedgerStore::row).optional();
    }
    // end Dev2 pay-p2

    public UUID insert(NewRow r) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.si_contribution (tenant_id, id, employment_id, person_id, legal_entity_id,
                               si_unit_code, contribution_month, insurance_type, source, status, exemption_reason_code,
                               basis_amount, cap_amount, ee_rate, er_rate, ee_amount, er_amount, rule_applied,
                               legal_pack_version, run_id, run_employee_id, import_job_id, adjusts_id, created_by,
                               updated_by)
                        values (:t, :id, :e, :p, :le, :unit, :m, :type, :src, :st, :reason, :basis, :cap, :eer, :err,
                                :eea, :era, :rule, :pack, :run, :runEmp, :job, :adj, :a, :a)""")
                .param("t", tenant()).param("id", id).param("e", r.employmentId()).param("p", r.personId())
                .param("le", r.legalEntityId()).param("unit", r.siUnitCode())
                .param("m", r.contributionMonth().withDayOfMonth(1)).param("type", r.insuranceType())
                .param("src", r.source()).param("st", r.status()).param("reason", r.exemptionReasonCode())
                .param("basis", r.basisAmount()).param("cap", r.capAmount()).param("eer", r.eeRate())
                .param("err", r.erRate()).param("eea", r.eeAmount()).param("era", r.erAmount())
                .param("rule", r.ruleApplied() == null ? "SINGLE" : r.ruleApplied())
                .param("pack", r.legalPackVersion()).param("run", r.runId()).param("runEmp", r.runEmployeeId())
                .param("job", r.importJobId()).param("adj", r.adjustsId()).param("a", actor())
                .update();
        return id;
    }

    /** Marks the current row superseded before its replacement is inserted (the unique index allows one current). */
    public void retire(UUID id) {
        db.jdbc().sql("""
                        update pay.si_contribution set superseded_at = now(), updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id and superseded_at is null""")
                .param("a", actor()).param("t", tenant()).param("id", id).update();
    }

    public void linkSuperseded(UUID id, UUID by) {
        db.jdbc().sql("update pay.si_contribution set superseded_by = :by where tenant_id = :t and id = :id")
                .param("by", by).param("t", tenant()).param("id", id).update();
    }

    /** Rows an opening-balance import job wrote. */
    public List<Row> ofImportJob(UUID jobId) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and import_job_id = :j order by id")
                .param("t", tenant()).param("j", jobId).query(SiLedgerStore::row).list();
    }

    public void deleteOpening(UUID jobId) {
        db.jdbc().sql("delete from pay.si_contribution where tenant_id = :t and import_job_id = :j and source = 'OPENING'")
                .param("t", tenant()).param("j", jobId).update();
    }

    /** Whether the tenant has a payroll run calculated or later (opening balances can no longer be rolled back). */
    public boolean anyRunCalculated() {
        return db.jdbc().sql("""
                        select exists (select 1 from pay.payroll_run where tenant_id = :t
                                          and status not in ('DRAFT', 'CANCELLED'))""")
                .param("t", tenant()).query(Boolean.class).single();
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getObject("id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("person_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("si_unit_code"), rs.getObject("contribution_month", LocalDate.class),
                rs.getString("insurance_type"), rs.getString("source"), rs.getString("status"),
                rs.getString("exemption_reason_code"), rs.getBigDecimal("basis_amount"),
                rs.getBigDecimal("cap_amount"), rs.getBigDecimal("ee_rate"), rs.getBigDecimal("er_rate"),
                rs.getBigDecimal("ee_amount"), rs.getBigDecimal("er_amount"), rs.getString("rule_applied"),
                rs.getObject("legal_pack_version", Long.class), rs.getObject("run_id", UUID.class),
                rs.getObject("import_job_id", UUID.class), rs.getObject("adjusts_id", UUID.class),
                rs.getInt("version"));
    }
}
