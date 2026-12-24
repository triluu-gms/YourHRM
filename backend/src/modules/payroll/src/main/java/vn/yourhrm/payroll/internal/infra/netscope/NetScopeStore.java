package vn.yourhrm.payroll.internal.infra.netscope;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.net_scope_rule} (BR-PAY-021) and of the per-employee scope projected from People
 * ({@code pay.ext_hr_salary.net_guaranteed_components}). Runs inside the caller's Payroll transaction.
 */
@Component
public class NetScopeStore {

    /** A rule; {@code payGroupId} null = tenant-wide, {@code validTo} exclusive. */
    public record RuleRow(UUID id, UUID payGroupId, List<String> componentCodes, String note, LocalDate validFrom,
            LocalDate validTo, int version) {
    }

    private static final String COLUMNS = """
            select id, pay_group_id, component_codes, note, valid_from, valid_to, version from pay.net_scope_rule
            """;

    private final PayDb db;

    public NetScopeStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    public List<RuleRow> rules() {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t order by pay_group_id nulls first, valid_from")
                .param("t", tenant()).query(NetScopeStore::row).list();
    }

    public Optional<RuleRow> rule(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query(NetScopeStore::row).optional();
    }

    /** The rule of the pay group in force on {@code asOf}, else the tenant-wide one. */
    public Optional<RuleRow> ruleInForce(UUID payGroupId, LocalDate asOf) {
        return db.jdbc().sql(COLUMNS + """
                         where tenant_id = :t and (pay_group_id = :g or pay_group_id is null)
                           and valid_from <= :d and (valid_to is null or valid_to > :d)
                         order by pay_group_id nulls last limit 1""")
                .param("t", tenant()).param("g", payGroupId).param("d", asOf).query(NetScopeStore::row).optional();
    }

    public UUID insert(UUID payGroupId, List<String> codes, String note, LocalDate from, LocalDate to) {
        UUID id = Ids.newId();
        overlapSafe(() -> db.jdbc().sql("""
                        insert into pay.net_scope_rule (tenant_id, id, pay_group_id, component_codes, note, valid_from,
                               valid_to, created_by, updated_by)
                        values (:t, :id, :g, :codes, :note, :from, :to, :by, :by)""")
                .param("t", tenant()).param("id", id).param("g", payGroupId)
                .param("codes", codes.toArray(String[]::new)).param("note", note).param("from", from)
                .param("to", to).param("by", actor()).update());
        return id;
    }

    /** @return false when stale */
    public boolean update(UUID id, List<String> codes, String note, LocalDate from, LocalDate to, int version) {
        return overlapSafe(() -> db.jdbc().sql("""
                        update pay.net_scope_rule
                           set component_codes = :codes, note = :note, valid_from = :from, valid_to = :to,
                               updated_by = :by, updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("codes", codes.toArray(String[]::new)).param("note", note).param("from", from)
                .param("to", to).param("by", actor()).param("t", tenant()).param("id", id).param("v", version)
                .update()) == 1;
    }

    public boolean delete(UUID id, int version) {
        return db.jdbc().sql("delete from pay.net_scope_rule where tenant_id = :t and id = :id and version = :v")
                .param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    public boolean payGroupExists(UUID payGroupId) {
        return db.jdbc().sql("select count(*) from pay.pay_group where tenant_id = :t and id = :g")
                .param("t", tenant()).param("g", payGroupId).query(Integer.class).single() > 0;
    }

    /** The codes of the tenant's pay components among {@code codes}. */
    public List<String> knownComponents(List<String> codes) {
        return db.jdbc().sql("select code from pay.salary_component where tenant_id = :t and code = any(:codes)")
                .param("t", tenant()).param("codes", codes.toArray(String[]::new)).query(String.class).list();
    }

    // ------------------------------------------------------------------------------------------ People's scope

    /** People's per-employee scope of a salary-record version (null or empty = none). */
    public void setEmployeeScope(UUID salaryRecordId, List<String> codes) {
        db.jdbc().sql("""
                        update pay.ext_hr_salary set net_guaranteed_components = :codes
                         where tenant_id = :t and salary_record_id = :rec""")
                .param("codes", codes == null || codes.isEmpty() ? null : codes.toArray(String[]::new))
                .param("t", tenant()).param("rec", salaryRecordId).update();
    }

    /** The per-employee scope of the current salary version in force on {@code asOf}; empty = none. */
    public Optional<List<String>> employeeScope(UUID employmentId, LocalDate asOf) {
        return db.jdbc().sql("""
                        select net_guaranteed_components from pay.ext_hr_salary
                         where tenant_id = :t and employment_id = :e and superseded_at is null
                           and valid_from <= :d and (valid_to is null or valid_to > :d)
                         order by valid_from desc limit 1""")
                .param("t", tenant()).param("e", employmentId).param("d", asOf)
                .query((rs, n) -> codes(rs.getArray(1))).optional().filter(l -> !l.isEmpty());
    }

    private static RuleRow row(ResultSet rs, int n) throws SQLException {
        return new RuleRow(rs.getObject("id", UUID.class), rs.getObject("pay_group_id", UUID.class),
                codes(rs.getArray("component_codes")), rs.getString("note"),
                rs.getObject("valid_from", LocalDate.class), rs.getObject("valid_to", LocalDate.class),
                rs.getInt("version"));
    }

    private static List<String> codes(Array a) throws SQLException {
        return a == null ? List.of() : Arrays.asList((String[]) a.getArray());
    }

    private int overlapSafe(java.util.function.IntSupplier write) {
        try {
            return write.getAsInt();
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMessage()).contains("net_scope_rule_ex")) {
                throw ApiException.conflict("net-scope-overlap", "Another net scope rule of the same pay group (or"
                        + " tenant-wide) is in force in the same period");
            }
            throw e;
        }
    }
}
