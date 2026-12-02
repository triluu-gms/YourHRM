package vn.yourhrm.payroll.internal.infra.structure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.structure.StructureRules.Criteria;
import vn.yourhrm.payroll.internal.domain.structure.StructureRules.LineSpec;
import vn.yourhrm.payroll.internal.domain.structure.StructureRules.StructureSpec;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.salary_structure} and {@code pay.structure_line} (US-PAY-014). Inside the caller's Payroll
 * transaction; row-audited (BR-PAY-121).
 */
@Component
public class StructureStore {

    public record StructureRow(UUID id, StructureSpec spec, String status, int version) {
    }

    /** A line with the component's code and name for display. */
    public record LineRow(UUID id, LineSpec spec, String componentCode, String componentName) {
    }

    private final PayDb db;

    public StructureStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    private static final String COLUMNS = """
            select id, code, name, legal_entity_id, grade_id, employee_category_code, worker_category_code,
                   contract_type_code, pay_group_id, priority, valid_from, valid_to, status, version
              from pay.salary_structure""";

    public List<StructureRow> structures(String status) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and (cast(:st as text) is null or status = :st)
                         order by priority, code""")
                .param("t", tenant()).param("st", status).query(StructureStore::row).list();
    }

    public Optional<StructureRow> structure(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(StructureStore::row).optional();
    }

    public Optional<StructureRow> lock(UUID id) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and id = :id for update")
                .param("t", tenant()).param("id", id).query(StructureStore::row).optional();
    }

    /** Serialises activations of the tenant's structures (decision P6-01 check). */
    public void lockActivations() {
        db.jdbc().sql("select pg_advisory_xact_lock(hashtextextended('pay.salary_structure:' || cast(:t as text), 0))")
                .param("t", tenant()).query((rs, n) -> 1).single();
    }

    /** ACTIVE structures in force on {@code asOf}. */
    public List<StructureRow> activeOn(LocalDate asOf) {
        return db.jdbc().sql(COLUMNS + " " + """
                         where tenant_id = :t and status = 'ACTIVE' and valid_during @> cast(:d as date)""")
                .param("t", tenant()).param("d", asOf).query(StructureStore::row).list();
    }

    public UUID insert(StructureSpec s) {
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into pay.salary_structure (tenant_id, id, code, name, legal_entity_id, grade_id,
                                   employee_category_code, worker_category_code, contract_type_code, pay_group_id,
                                   priority, valid_from, valid_to, status, created_by, updated_by)
                            values (:t, :id, :code, :name, :le, :grade, :ecat, :wcat, :ctype, :pg, :prio, :from, :to,
                                    'DRAFT', :by, :by)""")
                    .param("t", tenant()).param("id", id).param("code", s.code()).param("name", s.name())
                    .params(criteria(s.criteria())).param("prio", s.priority()).param("from", s.validFrom())
                    .param("to", s.validTo()).param("by", actor()).update();
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMostSpecificCause().getMessage()).contains("salary_structure_code_uq")) {
                throw ApiException.conflict("structure-code-taken", "A salary structure with code " + s.code()
                        + " already exists");
            }
            throw e;
        }
        return id;
    }

    /** @return false when stale */
    public boolean update(UUID id, StructureSpec s, String status, int version) {
        return db.jdbc().sql("""
                        update pay.salary_structure
                           set name = :name, legal_entity_id = :le, grade_id = :grade,
                               employee_category_code = :ecat, worker_category_code = :wcat,
                               contract_type_code = :ctype, pay_group_id = :pg, priority = :prio,
                               valid_from = :from, valid_to = :to, status = :st, updated_at = now(),
                               updated_by = :by, version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("name", s.name()).params(criteria(s.criteria())).param("prio", s.priority())
                .param("from", s.validFrom()).param("to", s.validTo()).param("st", status).param("by", actor())
                .param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    private static java.util.Map<String, Object> criteria(Criteria c) {
        java.util.Map<String, Object> m = new java.util.HashMap<>();
        m.put("le", c.legalEntityId());
        m.put("grade", c.gradeId());
        m.put("ecat", c.employeeCategoryCode());
        m.put("wcat", c.workerCategoryCode());
        m.put("ctype", c.contractTypeCode());
        m.put("pg", c.payGroupId());
        return m;
    }

    private static StructureRow row(ResultSet rs, int n) throws SQLException {
        Criteria c = new Criteria(rs.getObject("legal_entity_id", UUID.class), rs.getObject("grade_id", UUID.class),
                rs.getString("employee_category_code"), rs.getString("worker_category_code"),
                rs.getString("contract_type_code"), rs.getObject("pay_group_id", UUID.class));
        return new StructureRow(rs.getObject("id", UUID.class), new StructureSpec(rs.getString("code"),
                rs.getString("name"), c, rs.getInt("priority"), rs.getObject("valid_from", LocalDate.class),
                rs.getObject("valid_to", LocalDate.class)), rs.getString("status"), rs.getInt("version"));
    }

    // ============================================================================================ lines

    public List<LineRow> lines(UUID structureId) {
        return db.jdbc().sql("""
                        select l.id, l.component_id, l.default_amount, l.formula_id, l.calc_order, l.is_mandatory,
                               c.code, c.name
                          from pay.structure_line l
                          join pay.salary_component c on c.tenant_id = l.tenant_id and c.id = l.component_id
                         where l.tenant_id = :t and l.structure_id = :s
                         order by l.calc_order, c.code""")
                .param("t", tenant()).param("s", structureId)
                .query((rs, n) -> new LineRow(rs.getObject("id", UUID.class), new LineSpec(
                        rs.getObject("component_id", UUID.class), rs.getBigDecimal("default_amount"),
                        rs.getObject("formula_id", UUID.class), rs.getInt("calc_order"),
                        rs.getBoolean("is_mandatory")), rs.getString("code"), rs.getString("name")))
                .list();
    }

    /** Replaces every line of the structure. */
    public void replaceLines(UUID structureId, List<LineSpec> lines) {
        db.jdbc().sql("delete from pay.structure_line where tenant_id = :t and structure_id = :s")
                .param("t", tenant()).param("s", structureId).update();
        for (LineSpec l : lines) {
            db.jdbc().sql("""
                            insert into pay.structure_line (tenant_id, id, structure_id, component_id, default_amount,
                                   formula_id, calc_order, is_mandatory, created_by, updated_by)
                            values (:t, :id, :s, :c, :amt, :f, :ord, :mand, :by, :by)""")
                    .param("t", tenant()).param("id", Ids.newId()).param("s", structureId)
                    .param("c", l.componentId()).param("amt", l.defaultAmount()).param("f", l.formulaId())
                    .param("ord", l.calcOrder()).param("mand", l.mandatory()).param("by", actor()).update();
        }
    }
}
