package vn.yourhrm.people.internal.infra.assignment;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Dev1 ppl-p2: {@code hr.assignment_line}, the terms of a CONCURRENT (BR-PPL-033) or SECONDMENT (BR-PPL-034) line
 * that the versions in {@code hr.assignment} have no column for. One row per {@code assignment_key}; must run inside a
 * People transaction.
 */
@Component
public class AssignmentLineStore {

    /**
     * @param allowanceAmount P2 (X-01 plaintext): shown only with {@code hr.compensation.view}, never in events
     */
    public record LineRow(UUID id, UUID assignmentKey, UUID employmentId, String assignmentType,
            UUID homeLegalEntityId, UUID hostLegalEntityId, UUID payingLegalEntityId, boolean costRecharge,
            String allowanceComponentCode, BigDecimal allowanceAmount, String allowanceCurrencyCode, UUID requestId) {
    }

    private final HrDb db;

    public AssignmentLineStore(HrDb db) {
        this.db = db;
    }

    public void insert(LineRow r) {
        TenantContext ctx = TenantContext.current();
        db.jdbc().sql("""
                        insert into hr.assignment_line (tenant_id, id, assignment_key, employment_id, assignment_type,
                               home_legal_entity_id, host_legal_entity_id, paying_legal_entity_id, cost_recharge,
                               allowance_component_code, allowance_amount, allowance_currency_code, request_id,
                               created_by, updated_by)
                        values (:t, :id, :key, :emp, :type, :home, :host, :pay, :rc, :ac, :aa, :cur, :req, :u, :u)""")
                .param("t", ctx.tenantId()).param("id", r.id()).param("key", r.assignmentKey())
                .param("emp", r.employmentId()).param("type", r.assignmentType())
                .param("home", r.homeLegalEntityId()).param("host", r.hostLegalEntityId())
                .param("pay", r.payingLegalEntityId()).param("rc", r.costRecharge())
                .param("ac", r.allowanceComponentCode()).param("aa", r.allowanceAmount())
                .param("cur", r.allowanceCurrencyCode() == null ? "VND" : r.allowanceCurrencyCode())
                .param("req", r.requestId()).param("u", ctx.userAccountId()).update();
    }

    /** Changes the concurrent-position allowance of a line (compensation flow). */
    public void updateAllowance(UUID assignmentKey, String componentCode, BigDecimal amount) {
        db.jdbc().sql("""
                        update hr.assignment_line set allowance_component_code = :ac, allowance_amount = :aa,
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and assignment_key = :key""")
                .param("ac", componentCode).param("aa", amount).param("u", TenantContext.current().userAccountId())
                .param("t", TenantContext.current().tenantId()).param("key", assignmentKey).update();
    }

    public Optional<LineRow> find(UUID assignmentKey) {
        return db.jdbc().sql("select * from hr.assignment_line where tenant_id = :t and assignment_key = :key")
                .param("t", TenantContext.current().tenantId()).param("key", assignmentKey).query(this::map)
                .optional();
    }

    public List<LineRow> ofEmployment(UUID employmentId) {
        return db.jdbc().sql("""
                        select * from hr.assignment_line where tenant_id = :t and employment_id = :e
                         order by assignment_type, created_at""")
                .param("t", TenantContext.current().tenantId()).param("e", employmentId).query(this::map).list();
    }

    private LineRow map(ResultSet rs, int n) throws SQLException {
        return new LineRow(rs.getObject("id", UUID.class), rs.getObject("assignment_key", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getString("assignment_type"),
                rs.getObject("home_legal_entity_id", UUID.class), rs.getObject("host_legal_entity_id", UUID.class),
                rs.getObject("paying_legal_entity_id", UUID.class), rs.getBoolean("cost_recharge"),
                rs.getString("allowance_component_code"), rs.getBigDecimal("allowance_amount"),
                rs.getString("allowance_currency_code"), rs.getObject("request_id", UUID.class));
    }
}
