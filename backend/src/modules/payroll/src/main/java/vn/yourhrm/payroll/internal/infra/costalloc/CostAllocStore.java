package vn.yourhrm.payroll.internal.infra.costalloc;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.domain.costalloc.CostAllocator;
import vn.yourhrm.payroll.internal.domain.costalloc.CostAllocator.Target;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of {@code pay.cost_allocation_rule}, {@code pay.cost_allocation_hours} and {@code pay.cost_allocation}
 * (BR-PAY-114), inside the caller's Payroll transaction.
 */
@Component
public class CostAllocStore {

    /** A rule; splits are PERCENT targets with {@code weight} = pct; {@code validTo} exclusive. */
    public record RuleRow(UUID id, UUID legalEntityId, UUID orgUnitId, UUID employmentId, String basis,
            List<Target> splits, LocalDate validFrom, LocalDate validTo, String note, int version) {
    }

    public record HoursRow(UUID id, UUID employmentId, LocalDate periodMonth, UUID costCentreId, String projectCode,
            BigDecimal hours, String source) {
    }

    /** An employee of a run with the cost of the run (gross + employer contributions + KPCĐ). */
    public record CostRow(UUID runEmployeeId, UUID employmentId, UUID costCentreId, UUID orgUnitId, BigDecimal cost) {
    }

    public record AllocationRow(UUID id, UUID runEmployeeId, UUID employmentId, UUID costCentreId, String projectCode,
            String basis, BigDecimal pct, BigDecimal amount) {
    }

    record SplitJson(UUID costCentreId, String projectCode, BigDecimal pct) {
    }

    private static final String RULE = """
            select id, legal_entity_id, org_unit_id, employment_id, basis, splits::text as splits, valid_from,
                   valid_to, note, version from pay.cost_allocation_rule
            """;

    private final PayDb db;
    private final JsonMapper json = JsonMapper.builder().build();

    public CostAllocStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ------------------------------------------------------------------------------------------ rules

    public List<RuleRow> rules(UUID legalEntityId) {
        return db.jdbc().sql(RULE + """
                         where tenant_id = :t and (cast(:le as uuid) is null or legal_entity_id = :le)
                         order by legal_entity_id, org_unit_id nulls first, employment_id nulls first, valid_from""")
                .param("t", tenant()).param("le", legalEntityId).query(this::ruleRow).list();
    }

    public Optional<RuleRow> rule(UUID id) {
        return db.jdbc().sql(RULE + " where tenant_id = :t and id = :id").param("t", tenant()).param("id", id)
                .query(this::ruleRow).optional();
    }

    /** The rules of the legal entity in force on {@code asOf} (all scopes). */
    public List<RuleRow> rulesInForce(UUID legalEntityId, LocalDate asOf) {
        return db.jdbc().sql(RULE + """
                         where tenant_id = :t and legal_entity_id = :le
                           and valid_from <= :d and (valid_to is null or valid_to > :d)""")
                .param("t", tenant()).param("le", legalEntityId).param("d", asOf).query(this::ruleRow).list();
    }

    public UUID insert(UUID le, UUID orgUnit, UUID employment, String basis, List<Target> splits, LocalDate from,
            LocalDate to, String note) {
        UUID id = Ids.newId();
        overlapSafe(() -> db.jdbc().sql("""
                        insert into pay.cost_allocation_rule (tenant_id, id, legal_entity_id, org_unit_id,
                               employment_id, basis, splits, valid_from, valid_to, note, created_by, updated_by)
                        values (:t, :id, :le, :ou, :e, :b, cast(:s as jsonb), :from, :to, :note, :by, :by)""")
                .param("t", tenant()).param("id", id).param("le", le).param("ou", orgUnit).param("e", employment)
                .param("b", basis).param("s", splitsJson(splits)).param("from", from).param("to", to)
                .param("note", note).param("by", actor()).update());
        return id;
    }

    /** @return false when stale */
    public boolean update(UUID id, String basis, List<Target> splits, LocalDate from, LocalDate to, String note,
            int version) {
        return overlapSafe(() -> db.jdbc().sql("""
                        update pay.cost_allocation_rule
                           set basis = :b, splits = cast(:s as jsonb), valid_from = :from, valid_to = :to,
                               note = :note, updated_by = :by, updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("b", basis).param("s", splitsJson(splits)).param("from", from).param("to", to)
                .param("note", note).param("by", actor()).param("t", tenant()).param("id", id)
                .param("v", version).update()) == 1;
    }

    public boolean delete(UUID id, int version) {
        return db.jdbc().sql("delete from pay.cost_allocation_rule where tenant_id = :t and id = :id and version = :v")
                .param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    // ------------------------------------------------------------------------------------------ hours

    public List<HoursRow> hours(LocalDate periodMonth, UUID employmentId) {
        return db.jdbc().sql("""
                        select id, employment_id, period_month, cost_centre_id, project_code, hours, source
                          from pay.cost_allocation_hours
                         where tenant_id = :t and period_month = :pm
                           and (cast(:e as uuid) is null or employment_id = :e)
                         order by employment_id, target_key""")
                .param("t", tenant()).param("pm", periodMonth).param("e", employmentId)
                .query((rs, n) -> new HoursRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, LocalDate.class), rs.getObject(4, UUID.class), rs.getString(5),
                        rs.getBigDecimal(6), rs.getString(7)))
                .list();
    }

    /** The row written by {@link #upsertHours}: {@code created} false = an existing row was replaced. */
    public record Upserted(UUID id, boolean created) {
    }

    /** Inserts or replaces the hours of one employment x month x target (source MANUAL, IMPORT or ATT). */
    public Upserted upsertHours(UUID employmentId, LocalDate periodMonth, UUID costCentreId, String projectCode,
            BigDecimal hours, String source) {
        return db.jdbc().sql("""
                        insert into pay.cost_allocation_hours (tenant_id, employment_id, period_month, cost_centre_id,
                               project_code, hours, source, created_by, updated_by)
                        values (:t, :e, :pm, :cc, :p, :h, :s, :by, :by)
                        on conflict (tenant_id, employment_id, period_month, target_key)
                        do update set hours = excluded.hours, source = excluded.source, updated_by = excluded.updated_by,
                                      updated_at = now()
                        returning id, (xmax = 0) as created""")
                .param("t", tenant()).param("e", employmentId).param("pm", periodMonth).param("cc", costCentreId)
                .param("p", projectCode).param("h", hours).param("s", source).param("by", actor())
                .query((rs, n) -> new Upserted(rs.getObject(1, UUID.class), rs.getBoolean(2))).single();
    }

    /** Deletes the given hours rows (rollback of an import job); returns how many were deleted. */
    public int deleteHours(java.util.Collection<UUID> ids) {
        if (ids.isEmpty()) {
            return 0;
        }
        return db.jdbc().sql("delete from pay.cost_allocation_hours where tenant_id = :t and id = any(:ids)")
                .param("t", tenant()).param("ids", ids.toArray(UUID[]::new)).update();
    }

    /** The employment of a hours row. */
    public Optional<UUID> hoursEmployment(UUID id) {
        return db.jdbc().sql("select employment_id from pay.cost_allocation_hours where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query(UUID.class).optional();
    }

    public boolean deleteHours(UUID id) {
        return db.jdbc().sql("delete from pay.cost_allocation_hours where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).update() == 1;
    }

    // ------------------------------------------------------------------------------------------ run allocation

    /** The run's employees (not excluded) with their cost of the run. */
    public List<CostRow> runCosts(UUID runId, LocalDate periodMonth) {
        return db.jdbc().sql("""
                        select e.id, e.employment_id, e.cost_centre_id, e.org_unit_id,
                               coalesce(sum(l.amount) filter (where coalesce(l.source_ref ->> 'kind', c.component_type)
                                                                    = any(:kinds)), 0) as cost
                          from pay.run_employee e
                          left join pay.result_line l on l.tenant_id = e.tenant_id and l.run_employee_id = e.id
                                and l.run_id = e.run_id and l.period_month = :pm
                          left join pay.salary_component c on c.tenant_id = l.tenant_id and c.id = l.component_id
                         where e.tenant_id = :t and e.run_id = :r and e.status <> 'EXCLUDED'
                         group by e.id, e.employment_id, e.cost_centre_id, e.org_unit_id
                         order by e.employment_id""")
                .param("t", tenant()).param("r", runId).param("pm", periodMonth)
                .param("kinds", CostAllocator.COST_KINDS.stream().sorted().toArray(String[]::new))
                .query((rs, n) -> new CostRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getBigDecimal(5)))
                .list();
    }

    public void deleteAllocation(UUID runId) {
        db.jdbc().sql("delete from pay.cost_allocation where tenant_id = :t and run_id = :r")
                .param("t", tenant()).param("r", runId).update();
    }

    public void insertAllocation(UUID runId, UUID runEmployeeId, UUID employmentId, LocalDate periodMonth,
            UUID costCentreId, String projectCode, String basis, BigDecimal pct, BigDecimal amount) {
        db.jdbc().sql("""
                        insert into pay.cost_allocation (tenant_id, run_id, run_employee_id, employment_id,
                               period_month, cost_centre_id, project_code, basis, pct, amount, created_by)
                        values (:t, :r, :re, :e, :pm, :cc, :p, :b, :pct, :a, :by)""")
                .param("t", tenant()).param("r", runId).param("re", runEmployeeId).param("e", employmentId)
                .param("pm", periodMonth).param("cc", costCentreId).param("p", projectCode).param("b", basis)
                .param("pct", pct).param("a", amount).param("by", actor()).update();
    }

    public List<AllocationRow> allocation(UUID runId) {
        return db.jdbc().sql("""
                        select id, run_employee_id, employment_id, cost_centre_id, project_code, basis, pct, amount
                          from pay.cost_allocation where tenant_id = :t and run_id = :r
                         order by employment_id, pct desc, id""")
                .param("t", tenant()).param("r", runId)
                .query((rs, n) -> new AllocationRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getString(5),
                        rs.getString(6), rs.getBigDecimal(7), rs.getBigDecimal(8)))
                .list();
    }

    /** The allocation percentages of the run per employment (empty = the run was not allocated). */
    public Map<UUID, List<AllocationRow>> allocationByEmployment(UUID runId) {
        Map<UUID, List<AllocationRow>> out = new java.util.LinkedHashMap<>();
        for (AllocationRow a : allocation(runId)) {
            out.computeIfAbsent(a.employmentId(), k -> new ArrayList<>()).add(a);
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------ helpers

    private RuleRow ruleRow(ResultSet rs, int n) throws SQLException {
        List<SplitJson> splits = json.readValue(rs.getString("splits"), new TypeReference<List<SplitJson>>() {
        });
        return new RuleRow(rs.getObject("id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("org_unit_id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getString("basis"), splits.stream().map(s -> new Target(s.costCentreId(), s.projectCode(), s.pct()))
                        .toList(),
                rs.getObject("valid_from", LocalDate.class), rs.getObject("valid_to", LocalDate.class),
                rs.getString("note"), rs.getInt("version"));
    }

    private String splitsJson(List<Target> splits) {
        return json.writeValueAsString(splits == null ? List.of() : splits.stream()
                .map(t -> new SplitJson(t.costCentreId(), t.projectCode(), t.weight())).toList());
    }

    private int overlapSafe(java.util.function.IntSupplier write) {
        try {
            return write.getAsInt();
        } catch (DataIntegrityViolationException e) {
            if (String.valueOf(e.getMessage()).contains("cost_allocation_rule_ex")) {
                throw ApiException.conflict("cost-allocation-rule-overlap", "Another cost allocation rule of the same"
                        + " scope is in force in the same period");
            }
            throw e;
        }
    }
}
