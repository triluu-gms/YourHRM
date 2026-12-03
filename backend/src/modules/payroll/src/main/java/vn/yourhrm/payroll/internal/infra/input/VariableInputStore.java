package vn.yourhrm.payroll.internal.infra.input;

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
 * SQL of {@code pay.variable_input} and {@code pay.input_batch} (BR-PAY-029, US-PAY-052). Runs inside the caller's
 * Payroll transaction; every write is row-audited by the database.
 */
@Component
public class VariableInputStore {

    /** An ACTIVE input as the kernel reads it: amount, or qty x rate. */
    public record ActiveInput(UUID id, UUID employmentId, UUID componentId, String componentCode, BigDecimal qty,
            BigDecimal rate, BigDecimal amount, LocalDate effectiveDate, String targetRunType) {

        public BigDecimal value() {
            if (amount != null) {
                return amount;
            }
            return qty.multiply(rate == null ? BigDecimal.ONE : rate);
        }
    }

    /** An input as listed. */
    public record InputRow(UUID id, UUID batchId, UUID payPeriodId, UUID employmentId, String employeeNo,
            String fullName, UUID componentId, String componentCode, String componentName, BigDecimal qty,
            BigDecimal rate, BigDecimal amount, LocalDate effectiveDate, String targetRunType, String sourceType,
            String status, UUID consumedRunId, int version) {
    }

    public record BatchRow(UUID id, UUID payGroupId, UUID payPeriodId, String source, UUID importJobId,
            int batchVersion, int rowCount, String status, java.time.Instant appliedAt,
            java.time.Instant rolledBackAt, int version) {
    }

    /** A row to insert. */
    public record NewInput(UUID employmentId, UUID componentId, BigDecimal qty, BigDecimal rate, BigDecimal amount,
            LocalDate effectiveDate, String targetRunType, String sourceType) {
    }

    private final PayDb db;

    public VariableInputStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    /** The ACTIVE REGULAR-run inputs of an employment in a period, in entry order. */
    public List<ActiveInput> active(UUID payPeriodId, UUID employmentId) {
        return active(payPeriodId, employmentId, "REGULAR");
    }

    /** The ACTIVE inputs of an employment in a period for a run type ({@code target_run_type}), in entry order. */
    public List<ActiveInput> active(UUID payPeriodId, UUID employmentId, String runType) {
        return db.jdbc().sql("""
                        select v.id, v.employment_id, v.component_id, c.code, v.qty, v.rate, v.amount, v.effective_date,
                               v.target_run_type
                          from pay.variable_input v
                          join pay.salary_component c on c.tenant_id = v.tenant_id and c.id = v.component_id
                         where v.tenant_id = :t and v.pay_period_id = :p and v.employment_id = :e
                           and v.status = 'ACTIVE' and v.target_run_type = :rt
                         order by v.created_at, v.id""")
                .param("t", tenant()).param("p", payPeriodId).param("e", employmentId).param("rt", runType)
                .query((rs, n) -> new ActiveInput(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getBigDecimal(5), rs.getBigDecimal(6),
                        rs.getBigDecimal(7), rs.getObject(8, LocalDate.class), rs.getString(9)))
                .list();
    }

    // ------------------------------------------------------------------------------------------ batches

    public UUID insertBatch(UUID payGroupId, UUID payPeriodId, String source, UUID importJobId) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.input_batch (tenant_id, id, pay_group_id, pay_period_id, source, import_job_id,
                               status, applied_at, created_by, updated_by)
                        values (:t, :id, :g, :p, :src, :job, 'APPLIED', now(), :a, :a)""")
                .param("t", tenant()).param("id", id).param("g", payGroupId).param("p", payPeriodId)
                .param("src", source).param("job", importJobId).param("a", actor())
                .update();
        return id;
    }

    /** The APPLIED batch of an import job for a period, if any. */
    public Optional<UUID> importBatch(UUID importJobId, UUID payPeriodId) {
        return db.jdbc().sql("""
                        select id from pay.input_batch
                         where tenant_id = :t and import_job_id = :j and pay_period_id = :p and status = 'APPLIED'""")
                .param("t", tenant()).param("j", importJobId).param("p", payPeriodId).query(UUID.class).optional();
    }

    public List<UUID> importBatches(UUID importJobId) {
        return db.jdbc().sql("select id from pay.input_batch where tenant_id = :t and import_job_id = :j")
                .param("t", tenant()).param("j", importJobId).query(UUID.class).list();
    }

    public Optional<BatchRow> lockBatch(UUID id) {
        return db.jdbc().sql(BATCH_COLUMNS + " where tenant_id = :t and id = :id for update")
                .param("t", tenant()).param("id", id).query(VariableInputStore::batch).optional();
    }

    public List<BatchRow> batches(UUID payPeriodId) {
        return db.jdbc().sql(BATCH_COLUMNS + " where tenant_id = :t and pay_period_id = :p order by created_at, id")
                .param("t", tenant()).param("p", payPeriodId).query(VariableInputStore::batch).list();
    }

    /** Recounts the batch's ACTIVE rows. */
    public void recount(UUID batchId) {
        db.jdbc().sql("""
                        update pay.input_batch b
                           set row_count = (select count(*) from pay.variable_input v
                                             where v.tenant_id = b.tenant_id and v.input_batch_id = b.id
                                               and v.status = 'ACTIVE'),
                               updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("a", actor()).param("t", tenant()).param("id", batchId).update();
    }

    /** Rolls a batch back: its ACTIVE rows are cancelled. */
    public int rollBack(UUID batchId) {
        int rows = db.jdbc().sql("""
                        update pay.variable_input set status = 'CANCELLED', updated_by = :a, version = version + 1
                         where tenant_id = :t and input_batch_id = :b and status = 'ACTIVE'""")
                .param("a", actor()).param("t", tenant()).param("b", batchId).update();
        db.jdbc().sql("""
                        update pay.input_batch
                           set status = 'ROLLED_BACK', rolled_back_at = now(), row_count = 0, updated_by = :a,
                               version = version + 1
                         where tenant_id = :t and id = :b""")
                .param("a", actor()).param("t", tenant()).param("b", batchId).update();
        return rows;
    }

    /** Whether an approved run consumed a row of the batch. */
    public boolean consumed(UUID batchId) {
        return db.jdbc().sql("""
                        select exists (select 1 from pay.variable_input where tenant_id = :t and input_batch_id = :b
                                          and (consumed_run_id is not null or status = 'CONSUMED'))""")
                .param("t", tenant()).param("b", batchId).query(Boolean.class).single();
    }

    private static final String BATCH_COLUMNS = """
            select id, pay_group_id, pay_period_id, source, import_job_id, batch_version, row_count, status,
                   applied_at, rolled_back_at, version
              from pay.input_batch""";

    private static BatchRow batch(ResultSet rs, int n) throws SQLException {
        var applied = rs.getObject("applied_at", java.time.OffsetDateTime.class);
        var rolled = rs.getObject("rolled_back_at", java.time.OffsetDateTime.class);
        return new BatchRow(rs.getObject("id", UUID.class), rs.getObject("pay_group_id", UUID.class),
                rs.getObject("pay_period_id", UUID.class), rs.getString("source"),
                rs.getObject("import_job_id", UUID.class), rs.getInt("batch_version"), rs.getInt("row_count"),
                rs.getString("status"), applied == null ? null : applied.toInstant(),
                rolled == null ? null : rolled.toInstant(), rs.getInt("version"));
    }

    // ------------------------------------------------------------------------------------------ inputs

    public UUID insert(UUID batchId, UUID payPeriodId, NewInput in) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.variable_input (tenant_id, id, input_batch_id, pay_period_id, employment_id,
                               component_id, qty, rate, amount, effective_date, target_run_type, source_type,
                               created_by, updated_by)
                        values (:t, :id, :b, :p, :e, :c, :q, :r, :amt, :d, :rt, :st, :a, :a)""")
                .param("t", tenant()).param("id", id).param("b", batchId).param("p", payPeriodId)
                .param("e", in.employmentId()).param("c", in.componentId()).param("q", in.qty())
                .param("r", in.rate()).param("amt", in.amount()).param("d", in.effectiveDate())
                .param("rt", in.targetRunType()).param("st", in.sourceType()).param("a", actor())
                .update();
        return id;
    }

    public boolean update(UUID id, BigDecimal qty, BigDecimal rate, BigDecimal amount, LocalDate effectiveDate,
            int version) {
        return db.jdbc().sql("""
                        update pay.variable_input
                           set qty = :q, rate = :r, amount = :amt, effective_date = :d, updated_by = :a,
                               version = version + 1
                         where tenant_id = :t and id = :id and version = :v and status = 'ACTIVE'""")
                .param("q", qty).param("r", rate).param("amt", amount).param("d", effectiveDate)
                .param("a", actor()).param("t", tenant()).param("id", id).param("v", version)
                .update() == 1;
    }

    public boolean cancel(UUID id, int version) {
        return db.jdbc().sql("""
                        update pay.variable_input set status = 'CANCELLED', updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id and version = :v and status = 'ACTIVE'""")
                .param("a", actor()).param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    public Optional<InputRow> input(UUID id) {
        return db.jdbc().sql(INPUT_COLUMNS + " where v.tenant_id = :t and v.id = :id")
                .param("t", tenant()).param("id", id).query(VariableInputStore::input).optional();
    }

    public List<InputRow> inputs(UUID payPeriodId, UUID employmentId, String status) {
        return db.jdbc().sql(INPUT_COLUMNS + " " + """
                         where v.tenant_id = :t and v.pay_period_id = :p
                           and (cast(:e as uuid) is null or v.employment_id = :e)
                           and (cast(:s as text) is null or v.status = :s)
                         order by p.employee_no, c.code, v.created_at, v.id""")
                .param("t", tenant()).param("p", payPeriodId).param("e", employmentId).param("s", status)
                .query(VariableInputStore::input).list();
    }

    public List<InputRow> batchInputs(UUID batchId) {
        return db.jdbc().sql(INPUT_COLUMNS + " where v.tenant_id = :t and v.input_batch_id = :b order by v.created_at, v.id")
                .param("t", tenant()).param("b", batchId).query(VariableInputStore::input).list();
    }

    private static final String INPUT_COLUMNS = """
            select v.id, v.input_batch_id, v.pay_period_id, v.employment_id, p.employee_no, p.full_name, v.component_id,
                   c.code, c.name, v.qty, v.rate, v.amount, v.effective_date, v.target_run_type, v.source_type,
                   v.status, v.consumed_run_id, v.version
              from pay.variable_input v
              join pay.salary_component c on c.tenant_id = v.tenant_id and c.id = v.component_id
              left join pay.employee_pay_profile p on p.tenant_id = v.tenant_id and p.employment_id = v.employment_id""";

    private static InputRow input(ResultSet rs, int n) throws SQLException {
        return new InputRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, UUID.class),
                rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6), rs.getObject(7, UUID.class),
                rs.getString(8), rs.getString(9), rs.getBigDecimal(10), rs.getBigDecimal(11), rs.getBigDecimal(12),
                rs.getObject(13, LocalDate.class), rs.getString(14), rs.getString(15), rs.getString(16),
                rs.getObject(17, UUID.class), rs.getInt(18));
    }
}
