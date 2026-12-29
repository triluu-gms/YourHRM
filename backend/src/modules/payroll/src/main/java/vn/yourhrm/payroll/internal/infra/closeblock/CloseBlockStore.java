package vn.yourhrm.payroll.internal.infra.closeblock;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.domain.closeblock.CloseBlocks;
import vn.yourhrm.payroll.internal.domain.closeblock.CloseBlocks.Rule;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the close blockers (BR-PAY-080): the rules ({@code pay.close_block_rule}), the close attempts
 * ({@code pay.close_block_check}) and the counts each rule reads of the run's outputs. Only reads the bank file, GL,
 * declaration and payslip tables; writes only its own two tables.
 */
@Component
public class CloseBlockStore {

    /** A logged close attempt. */
    public record Check(UUID id, UUID runId, String outcome, String findingsJson, Instant checkedAt, UUID checkedBy) {
    }

    private final PayDb db;
    private final JsonMapper json;

    public CloseBlockStore(PayDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    // ------------------------------------------------------------------------------------------ rules

    public List<Rule> rules() {
        return db.jdbc().sql(RULE + " where tenant_id = :t order by legal_entity_id nulls first, rule_code")
                .param("t", tenant()).query(CloseBlockStore::rule).list();
    }

    /** The tenant-wide rows and those of the legal entity. */
    public List<Rule> rulesFor(UUID legalEntityId) {
        return db.jdbc().sql(RULE + " where tenant_id = :t and (legal_entity_id is null or legal_entity_id = :le)")
                .param("t", tenant()).param("le", legalEntityId).query(CloseBlockStore::rule).list();
    }

    public Optional<Rule> rule(UUID id) {
        return db.jdbc().sql(RULE + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query(CloseBlockStore::rule).optional();
    }

    public Optional<Rule> rule(UUID legalEntityId, String code) {
        return db.jdbc().sql(RULE + " where tenant_id = :t and legal_entity_id is not distinct from :le"
                        + " and rule_code = :c")
                .param("t", tenant()).param("le", legalEntityId).param("c", code).query(CloseBlockStore::rule)
                .optional();
    }

    public UUID insert(UUID legalEntityId, String code, String level, int maxCount, String note) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.close_block_rule (tenant_id, id, legal_entity_id, rule_code, level, max_count,
                               note, created_by, updated_by)
                        values (:t, :id, :le, :c, :l, :m, :n, :u, :u)""")
                .param("t", tenant()).param("id", id).param("le", legalEntityId).param("c", code).param("l", level)
                .param("m", maxCount).param("n", note).param("u", user()).update();
        return id;
    }

    public int update(UUID id, String level, int maxCount, String note, int version) {
        return db.jdbc().sql("""
                        update pay.close_block_rule set level = :l, max_count = :m, note = :n, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("l", level).param("m", maxCount).param("n", note).param("u", user()).param("t", tenant())
                .param("id", id).param("v", version).update();
    }

    public int delete(UUID id) {
        return db.jdbc().sql("delete from pay.close_block_rule where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).update();
    }

    // ------------------------------------------------------------------------------------------ checks

    public UUID logCheck(UUID runId, UUID legalEntityId, String outcome, List<CloseBlocks.Finding> findings) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.close_block_check (tenant_id, id, run_id, legal_entity_id, outcome, findings,
                               checked_by)
                        values (:t, :id, :r, :le, :o, cast(:f as jsonb), :u)""")
                .param("t", tenant()).param("id", id).param("r", runId).param("le", legalEntityId)
                .param("o", outcome).param("f", json.writeValueAsString(findings)).param("u", user()).update();
        return id;
    }

    public List<Check> checks(UUID runId) {
        return db.jdbc().sql("""
                        select id, run_id, outcome, findings::text, checked_at, checked_by from pay.close_block_check
                         where tenant_id = :t and run_id = :r order by checked_at desc, id desc""")
                .param("t", tenant()).param("r", runId)
                .query((rs, n) -> new Check(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getTimestamp(5).toInstant(),
                        rs.getObject(6, UUID.class)))
                .list();
    }

    // ------------------------------------------------------------------------------------------ counts

    public boolean bankFileExists(UUID runId) {
        return exists("select 1 from pay.bank_payment_file where tenant_id = :t and run_id = :r"
                + " and status <> 'CANCELLED'", runId);
    }

    public boolean glExported(UUID runId) {
        return exists("select 1 from pay.gl_journal where tenant_id = :t and run_id = :r and status = 'EXPORTED'",
                runId);
    }

    public boolean siDeclared(UUID legalEntityId, LocalDate month) {
        return db.jdbc().sql("""
                        select count(*) from pay.si_declaration
                         where tenant_id = :t and legal_entity_id = :le and declaration_month = :m
                           and status not in ('DRAFT', 'CANCELLED')""")
                .param("t", tenant()).param("le", legalEntityId).param("m", month).query(Integer.class).single() > 0;
    }

    /** A PIT return of the tax month (monthly filer) or of its quarter (quarterly filer) past DRAFT. */
    public boolean pitDeclared(UUID legalEntityId, LocalDate taxMonth) {
        LocalDate quarter = taxMonth.withMonth(((taxMonth.getMonthValue() - 1) / 3) * 3 + 1);
        return db.jdbc().sql("""
                        select count(*) from pay.pit_declaration
                         where tenant_id = :t and legal_entity_id = :le and status not in ('DRAFT', 'CANCELLED')
                           and ((period_type = 'MONTH' and period_start_month = :m)
                             or (period_type = 'QUARTER' and period_start_month = :q))""")
                .param("t", tenant()).param("le", legalEntityId).param("m", taxMonth).param("q", quarter)
                .query(Integer.class).single() > 0;
    }

    /** Employees of the run without a PUBLISHED payslip. */
    public int unpublishedPayslips(UUID runId) {
        return db.jdbc().sql("""
                        select count(*) from pay.run_employee e
                         where e.tenant_id = :t and e.run_id = :r
                           and not exists (select 1 from pay.payslip p where p.tenant_id = e.tenant_id
                                              and p.run_id = e.run_id and p.employment_id = e.employment_id
                                              and p.status = 'PUBLISHED')""")
                .param("t", tenant()).param("r", runId).query(Integer.class).single();
    }

    /** Employees of the run with a WARNING, EXCEPTION or ERROR status (index run_employee_flagged_ix). */
    public int flaggedEmployees(UUID runId) {
        return db.jdbc().sql("""
                        select count(*) from pay.run_employee
                         where tenant_id = :t and run_id = :r and status in ('WARNING', 'EXCEPTION', 'ERROR')""")
                .param("t", tenant()).param("r", runId).query(Integer.class).single();
    }

    /** Employees of the run with a finding of the code (BR-PAY-074 codes stored in run_employee.exceptions). */
    public int employeesWithFinding(UUID runId, String code) {
        return db.jdbc().sql("""
                        select count(*) from pay.run_employee
                         where tenant_id = :t and run_id = :r and status in ('WARNING', 'EXCEPTION', 'ERROR')
                           and exceptions @> cast(:f as jsonb)""")
                .param("t", tenant()).param("r", runId).param("f", "[{\"code\":\"" + code + "\"}]")
                .query(Integer.class).single();
    }

    private boolean exists(String sql, UUID runId) {
        return !db.jdbc().sql(sql).param("t", tenant()).param("r", runId).query(Integer.class).list().isEmpty();
    }

    private static final String RULE = """
            select id, legal_entity_id, rule_code, level, max_count, note, version from pay.close_block_rule""";

    private static Rule rule(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Rule(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getInt(5), rs.getString(6), rs.getInt(7));
    }
}
