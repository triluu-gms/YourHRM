package vn.yourhrm.payroll.internal.infra.bonus;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.bonus.BonusRules;
import vn.yourhrm.payroll.internal.domain.bonus.BonusRules.Result;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the 13th-month / Tết bonus rules and their eligibility lists ({@code pay.bonus_rule},
 * {@code pay.bonus_eligibility}; BR-PAY-070/077 P2, R2-14). Runs in the caller's Payroll transaction.
 */
@Component
public class BonusStore {

    /** A stored rule. */
    public record RuleRow(UUID id, String code, String nameVi, String nameEn, String kind, UUID legalEntityId,
            String componentCode, String basisKind, BigDecimal fixedAmount, BigDecimal multiplier,
            int minServiceMonths, List<String> excludedWorkerCategories, List<String> excludedContractTypes,
            String leaverPolicy, String prorationMethod, int monthMinDays, int roundingUnit,
            boolean settlementProrata, String status, LocalDate validFrom, LocalDate validTo, String note,
            int version) {

        public BonusRules.Rule rule() {
            return new BonusRules.Rule(kind, basisKind, fixedAmount, multiplier, minServiceMonths,
                    Set.copyOf(excludedWorkerCategories), Set.copyOf(excludedContractTypes), leaverPolicy,
                    prorationMethod, monthMinDays, roundingUnit, settlementProrata);
        }
    }

    /** A row of an eligibility list. */
    public record EligibilityRow(UUID id, UUID ruleId, int bonusYear, LocalDate referenceDate, UUID employmentId,
            UUID legalEntityId, String employeeNo, boolean eligible, String reasonCode, int serviceMonths,
            BigDecimal workedUnits, BigDecimal prorationFactor, BigDecimal basisAmount, BigDecimal amount,
            String status, UUID payPeriodId, UUID inputBatchId) {
    }

    private static final String RULE_COLUMNS = """
            select id, code, name_vi, name_en, bonus_kind, legal_entity_id, component_code, basis_kind, fixed_amount,
                   multiplier, min_service_months, excluded_worker_categories, excluded_contract_types, leaver_policy,
                   proration_method, month_min_days, rounding_unit, settlement_prorata, status, valid_from, valid_to,
                   note, version
              from pay.bonus_rule""";

    private static final String ELIGIBILITY_COLUMNS = """
            select id, rule_id, bonus_year, reference_date, employment_id, legal_entity_id, employee_no, eligible,
                   reason_code, service_months, worked_units, proration_factor, basis_amount, amount, status,
                   pay_period_id, input_batch_id
              from pay.bonus_eligibility""";

    private final PayDb db;

    public BonusStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    // ------------------------------------------------------------------------------------------------ rules

    public List<RuleRow> rules() {
        return db.jdbc().sql(RULE_COLUMNS + " where tenant_id = :t order by code").param("t", tenant())
                .query(BonusStore::rule).list();
    }

    public Optional<RuleRow> rule(UUID id) {
        return db.jdbc().sql(RULE_COLUMNS + " where tenant_id = :t and id = :id").param("t", tenant())
                .param("id", id).query(BonusStore::rule).optional();
    }

    /** ACTIVE 13th-month rules paying a prorated amount in settlements, valid on {@code day}, for the legal entity. */
    public List<RuleRow> settlementRules(UUID legalEntityId, LocalDate day) {
        return db.jdbc().sql(RULE_COLUMNS + " " + """
                         where tenant_id = :t and status = 'ACTIVE' and bonus_kind = 'THIRTEENTH_MONTH'
                           and settlement_prorata and (legal_entity_id is null or legal_entity_id = :le)
                           and valid_from <= :d and (valid_to is null or valid_to > :d)
                         order by legal_entity_id nulls last, code""")
                .param("t", tenant()).param("le", legalEntityId).param("d", day).query(BonusStore::rule).list();
    }

    public boolean componentExists(String code) {
        return db.jdbc().sql("""
                        select count(*) from pay.salary_component
                         where tenant_id = :t and code = :c and status = 'ACTIVE'""")
                .param("t", tenant()).param("c", code).query(Integer.class).single() > 0;
    }

    public UUID insert(RuleRow r) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.bonus_rule (tenant_id, id, code, name_vi, name_en, bonus_kind, legal_entity_id,
                               component_code, basis_kind, fixed_amount, multiplier, min_service_months,
                               excluded_worker_categories, excluded_contract_types, leaver_policy, proration_method,
                               month_min_days, rounding_unit, settlement_prorata, status, valid_from, valid_to, note,
                               created_by, updated_by)
                        values (:t, :id, :code, :vi, :en, :kind, :le, :comp, :basis, :fixed, :mult, :svc,
                                cast(:cats as text[]), cast(:ctr as text[]), :leaver, :pro, :days, :round, :sett,
                                :status, :from, :to, :note, :u, :u)""")
                .param("t", tenant()).param("id", id).param("code", r.code()).param("vi", r.nameVi())
                .param("en", r.nameEn()).param("kind", r.kind()).param("le", r.legalEntityId())
                .param("comp", r.componentCode()).param("basis", r.basisKind()).param("fixed", r.fixedAmount())
                .param("mult", r.multiplier()).param("svc", r.minServiceMonths())
                .param("cats", array(r.excludedWorkerCategories())).param("ctr", array(r.excludedContractTypes()))
                .param("leaver", r.leaverPolicy()).param("pro", r.prorationMethod()).param("days", r.monthMinDays())
                .param("round", r.roundingUnit()).param("sett", r.settlementProrata()).param("status", r.status())
                .param("from", r.validFrom()).param("to", r.validTo()).param("note", r.note()).param("u", user())
                .update();
        return id;
    }

    /** Updates every field but the code; false when the version is stale. */
    public boolean update(UUID id, RuleRow r, int version) {
        return db.jdbc().sql("""
                        update pay.bonus_rule
                           set name_vi = :vi, name_en = :en, bonus_kind = :kind, legal_entity_id = :le,
                               component_code = :comp, basis_kind = :basis, fixed_amount = :fixed, multiplier = :mult,
                               min_service_months = :svc, excluded_worker_categories = cast(:cats as text[]),
                               excluded_contract_types = cast(:ctr as text[]), leaver_policy = :leaver,
                               proration_method = :pro, month_min_days = :days, rounding_unit = :round,
                               settlement_prorata = :sett, status = :status, valid_from = :from, valid_to = :to,
                               note = :note, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .param("vi", r.nameVi()).param("en", r.nameEn()).param("kind", r.kind())
                .param("le", r.legalEntityId()).param("comp", r.componentCode()).param("basis", r.basisKind())
                .param("fixed", r.fixedAmount()).param("mult", r.multiplier()).param("svc", r.minServiceMonths())
                .param("cats", array(r.excludedWorkerCategories())).param("ctr", array(r.excludedContractTypes()))
                .param("leaver", r.leaverPolicy()).param("pro", r.prorationMethod()).param("days", r.monthMinDays())
                .param("round", r.roundingUnit()).param("sett", r.settlementProrata()).param("status", r.status())
                .param("from", r.validFrom()).param("to", r.validTo()).param("note", r.note()).param("u", user())
                .param("t", tenant()).param("id", id).param("v", version).update() == 1;
    }

    // ------------------------------------------------------------------------------------------------ eligibility

    /** The current (not superseded) list of a rule x year, optionally of one legal entity, by employee number. */
    public List<EligibilityRow> eligibility(UUID ruleId, int year, UUID legalEntityId) {
        return db.jdbc().sql(ELIGIBILITY_COLUMNS + " " + """
                         where tenant_id = :t and rule_id = :r and bonus_year = :y and status <> 'SUPERSEDED'
                           and (cast(:le as uuid) is null or legal_entity_id = :le)
                         order by employee_no, employment_id""")
                .param("t", tenant()).param("r", ruleId).param("y", (short) year).param("le", legalEntityId)
                .query(BonusStore::eligibility).list();
    }

    /** The COMPUTED rows of the legal entity become SUPERSEDED (a recomputation); APPLIED rows stay. */
    public int supersedeComputed(UUID ruleId, int year, UUID legalEntityId) {
        return db.jdbc().sql("""
                        update pay.bonus_eligibility set status = 'SUPERSEDED', updated_by = :u, version = version + 1
                         where tenant_id = :t and rule_id = :r and bonus_year = :y and legal_entity_id = :le
                           and status = 'COMPUTED'""")
                .param("u", user()).param("t", tenant()).param("r", ruleId).param("y", (short) year)
                .param("le", legalEntityId).update();
    }

    public void insertEligibility(UUID ruleId, int year, LocalDate referenceDate, UUID employmentId,
            UUID legalEntityId, String employeeNo, Result r) {
        db.jdbc().sql("""
                        insert into pay.bonus_eligibility (tenant_id, id, rule_id, bonus_year, reference_date,
                               employment_id, legal_entity_id, employee_no, eligible, reason_code, service_months,
                               worked_units, proration_factor, basis_amount, amount, computed_by, updated_by)
                        values (:t, :id, :r, :y, :ref, :emp, :le, :no, :ok, :reason, :svc, :units, :factor, :basis,
                                :amount, :u, :u)""")
                .param("t", tenant()).param("id", Ids.newId()).param("r", ruleId).param("y", (short) year)
                .param("ref", referenceDate).param("emp", employmentId).param("le", legalEntityId)
                .param("no", employeeNo).param("ok", r.eligible()).param("reason", r.reason())
                .param("svc", r.serviceMonths()).param("units", r.workedUnits()).param("factor", r.factor())
                .param("basis", r.basis()).param("amount", r.amount()).param("u", user()).update();
    }

    public int applied(Collection<UUID> ids, UUID payPeriodId, UUID inputBatchId) {
        if (ids.isEmpty()) {
            return 0;
        }
        return db.jdbc().sql("""
                        update pay.bonus_eligibility
                           set status = 'APPLIED', pay_period_id = :p, input_batch_id = :b, updated_by = :u,
                               version = version + 1
                         where tenant_id = :t and id in (:ids) and status = 'COMPUTED' and eligible""")
                .param("p", payPeriodId).param("b", inputBatchId).param("u", user()).param("t", tenant())
                .param("ids", ids).update();
    }

    private static String array(List<String> values) {
        if (values == null || values.isEmpty()) {
            return "{}";
        }
        return "{" + String.join(",", values.stream().map(v -> "\"" + v.replace("\"", "") + "\"").toList()) + "}";
    }

    private static List<String> list(Array a) throws SQLException {
        return a == null ? List.of() : Arrays.asList((String[]) a.getArray());
    }

    private static RuleRow rule(ResultSet rs, int n) throws SQLException {
        return new RuleRow(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name_vi"),
                rs.getString("name_en"), rs.getString("bonus_kind"), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("component_code"), rs.getString("basis_kind"), rs.getBigDecimal("fixed_amount"),
                rs.getBigDecimal("multiplier"), rs.getInt("min_service_months"),
                list(rs.getArray("excluded_worker_categories")), list(rs.getArray("excluded_contract_types")),
                rs.getString("leaver_policy"), rs.getString("proration_method"), rs.getInt("month_min_days"),
                rs.getInt("rounding_unit"), rs.getBoolean("settlement_prorata"), rs.getString("status"),
                rs.getObject("valid_from", LocalDate.class), rs.getObject("valid_to", LocalDate.class),
                rs.getString("note"), rs.getInt("version"));
    }

    private static EligibilityRow eligibility(ResultSet rs, int n) throws SQLException {
        return new EligibilityRow(rs.getObject("id", UUID.class), rs.getObject("rule_id", UUID.class),
                rs.getInt("bonus_year"), rs.getObject("reference_date", LocalDate.class),
                rs.getObject("employment_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("employee_no"), rs.getBoolean("eligible"), rs.getString("reason_code"),
                rs.getInt("service_months"), rs.getBigDecimal("worked_units"), rs.getBigDecimal("proration_factor"),
                rs.getBigDecimal("basis_amount"), rs.getBigDecimal("amount"), rs.getString("status"),
                rs.getObject("pay_period_id", UUID.class), rs.getObject("input_batch_id", UUID.class));
    }
}
