package vn.yourhrm.payroll.internal.infra.pit;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Prior;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the PIT withholding ledger (US-PAY-068..073): {@code pay.pit_withholding} (one row per run x employment,
 * frozen with the run) and the month-cumulative base of a tax month (BR-PAY-052) from the frozen runs of the month and
 * the opening balances of {@code pay.ytd_balance} (pre-go-live part of the month, ADR-0037). Also the PIT facts of the
 * person the kernel needs: PIT-primary claims across employments (R2-16) and valid 08/CK-TNCN commitments
 * (BR-PAY-055). Runs inside the caller's Payroll transaction.
 */
@Component
public class PitStore {

    /**
     * Run statuses whose results are frozen (D2) and count for the month-cumulative PIT of later runs. A REVERSED run
     * keeps counting (PAY-P2-10): its reversal run (PAID) carries the negative rows in the reversal's month.
     */
    public static final List<String> FROZEN = List.of("SUBMITTED", "APPROVED", "PAID", "CLOSED", "REVERSED");

    /** A {@code pay.pit_withholding} row. */
    public record Withholding(UUID id, UUID runId, UUID runEmployeeId, UUID employmentId, UUID personId,
            UUID legalEntityId, LocalDate taxMonth, String residency, String method, boolean familyApplied,
            BigDecimal taxable, BigDecimal exempt, BigDecimal siDeduction, BigDecimal selfDeduction, int dependants,
            BigDecimal dependantDeduction, BigDecimal otherDeduction, BigDecimal assessable, BigDecimal monthTotal,
            BigDecimal alreadyWithheld, BigDecimal pit, BigDecimal borneByEmployer, long legalPackVersion,
            String runStatus, String runType) {
    }

    private final PayDb db;

    public PitStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    // ------------------------------------------------------------------------------------------ withholding

    /** Replaces the row of a run employee (results are written until the run is SUBMITTED, D2). */
    public UUID upsert(Withholding w) {
        db.jdbc().sql("delete from pay.pit_withholding where tenant_id = :t and run_employee_id = :re")
                .param("t", tenant()).param("re", w.runEmployeeId()).update();
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.pit_withholding (tenant_id, id, run_id, run_employee_id, employment_id,
                               person_id, legal_entity_id, tax_month, residency, method, is_family_deduction_applied,
                               gross_taxable_amount, exempt_amount, si_deduction_amount, self_deduction_amount,
                               dependant_count, dependant_deduction_amount, other_deduction_amount, assessable_amount,
                               pit_month_total, pit_already_withheld, pit_amount, pit_borne_by_employer,
                               legal_pack_version, created_by)
                        values (:t, :id, :run, :re, :emp, :p, :le, :m, :res, :method, :fam, :taxable, :exempt, :si,
                                :self, :deps, :depded, :other, :assessable, :total, :already, :pit, :borne, :pack,
                                :by)""")
                .param("t", tenant()).param("id", id).param("run", w.runId()).param("re", w.runEmployeeId())
                .param("emp", w.employmentId()).param("p", w.personId()).param("le", w.legalEntityId())
                .param("m", w.taxMonth().withDayOfMonth(1)).param("res", w.residency()).param("method", w.method())
                .param("fam", w.familyApplied()).param("taxable", w.taxable()).param("exempt", w.exempt())
                .param("si", w.siDeduction()).param("self", w.selfDeduction()).param("deps", (short) w.dependants())
                .param("depded", w.dependantDeduction()).param("other", w.otherDeduction())
                .param("assessable", w.assessable()).param("total", w.monthTotal())
                .param("already", w.alreadyWithheld()).param("pit", w.pit()).param("borne", w.borneByEmployer())
                .param("pack", w.legalPackVersion()).param("by", actor()).update();
        return id;
    }

    private static final String SELECT = """
            select w.id, w.run_id, w.run_employee_id, w.employment_id, w.person_id, w.legal_entity_id, w.tax_month,
                   w.residency, w.method, w.is_family_deduction_applied, w.gross_taxable_amount, w.exempt_amount,
                   w.si_deduction_amount, w.self_deduction_amount, w.dependant_count, w.dependant_deduction_amount,
                   w.other_deduction_amount, w.assessable_amount, w.pit_month_total, w.pit_already_withheld,
                   w.pit_amount, w.pit_borne_by_employer, w.legal_pack_version, r.status as run_status, r.run_type
              from pay.pit_withholding w
              join pay.payroll_run r on r.tenant_id = w.tenant_id and r.id = w.run_id""";

    /** Frozen rows of a person in a tax year (every legal entity), by month then legal entity. */
    public List<Withholding> ofPersonYear(UUID personId, int taxYear) {
        return db.jdbc().sql(SELECT + " " + """
                         where w.tenant_id = :t and w.person_id = :p and r.status in (:st)
                           and w.tax_month >= :from and w.tax_month < :to
                         order by w.tax_month, w.legal_entity_id, w.created_at""")
                .param("t", tenant()).param("p", personId).param("st", FROZEN)
                .param("from", LocalDate.of(taxYear, 1, 1)).param("to", LocalDate.of(taxYear + 1, 1, 1))
                .query(PitStore::row).list();
    }

    /** Frozen rows of a legal entity's tax months {@code [from, to)}, by employment then month. */
    public List<Withholding> ofLegalEntity(UUID legalEntityId, LocalDate fromMonth, LocalDate toMonthExclusive) {
        return db.jdbc().sql(SELECT + " " + """
                         where w.tenant_id = :t and w.legal_entity_id = :le and r.status in (:st)
                           and w.tax_month >= :from and w.tax_month < :to
                         order by w.employment_id, w.tax_month, w.created_at""")
                .param("t", tenant()).param("le", legalEntityId).param("st", FROZEN)
                .param("from", fromMonth.withDayOfMonth(1)).param("to", toMonthExclusive.withDayOfMonth(1))
                .query(PitStore::row).list();
    }

    /** The row of one run employee, whatever the run status. */
    public java.util.Optional<Withholding> ofRunEmployee(UUID runEmployeeId) {
        return db.jdbc().sql(SELECT + " where w.tenant_id = :t and w.run_employee_id = :re")
                .param("t", tenant()).param("re", runEmployeeId).query(PitStore::row).optional();
    }

    /**
     * The month-cumulative base of earlier runs (BR-PAY-052): the frozen runs of the tax month for the employment and
     * legal entity, except {@code excludeRunId}, plus the opening balances of the month (TAXABLE, PIT_WITHHELD,
     * SI_EE + HI_EE + UI_EE, OTHER_DEDUCTION).
     */
    public Prior prior(UUID employmentId, UUID legalEntityId, LocalDate taxMonth, UUID excludeRunId) {
        return prior(employmentId, legalEntityId, taxMonth, excludeRunId, null);
    }

    /**
     * As {@link #prior(UUID, UUID, LocalDate, UUID)}, also leaving out the REGULAR runs of
     * {@code excludeRegularOfPeriodId} (a simulation that stands in for that run, FE-BUG-024).
     */
    public Prior prior(UUID employmentId, UUID legalEntityId, LocalDate taxMonth, UUID excludeRunId,
            UUID excludeRegularOfPeriodId) {
        LocalDate m = taxMonth.withDayOfMonth(1);
        Prior runs = db.jdbc().sql("""
                        select coalesce(sum(w.gross_taxable_amount), 0) as taxable,
                               coalesce(sum(w.si_deduction_amount), 0) as ins,
                               coalesce(sum(w.other_deduction_amount), 0) as other,
                               coalesce(sum(w.pit_amount), 0) as withheld, count(*) as runs
                          from pay.pit_withholding w
                          join pay.payroll_run r on r.tenant_id = w.tenant_id and r.id = w.run_id
                         where w.tenant_id = :t and w.employment_id = :emp and w.legal_entity_id = :le
                           and w.tax_month = :m and r.status in (:st)
                           and (cast(:ex as uuid) is null or w.run_id <> :ex)
                           and (cast(:xp as uuid) is null or r.run_type <> 'REGULAR' or r.pay_period_id <> :xp)""")
                .param("t", tenant()).param("emp", employmentId).param("le", legalEntityId).param("m", m)
                .param("st", FROZEN).param("ex", excludeRunId).param("xp", excludeRegularOfPeriodId)
                .query((rs, n) -> new Prior(rs.getBigDecimal("taxable"), rs.getBigDecimal("ins"),
                        rs.getBigDecimal("other"), rs.getBigDecimal("withheld"), rs.getInt("runs"))).single();
        Map<String, BigDecimal> opening = openingOfMonth(employmentId, legalEntityId, m);
        if (opening.isEmpty()) {
            return runs;
        }
        BigDecimal ins = opening.getOrDefault("SI_EE", BigDecimal.ZERO)
                .add(opening.getOrDefault("HI_EE", BigDecimal.ZERO)).add(opening.getOrDefault("UI_EE", BigDecimal.ZERO));
        return new Prior(runs.taxable().add(opening.getOrDefault("TAXABLE", BigDecimal.ZERO)),
                runs.insurance().add(ins),
                runs.otherDeductions().add(opening.getOrDefault("OTHER_DEDUCTION", BigDecimal.ZERO)),
                runs.withheld().add(opening.getOrDefault("PIT_WITHHELD", BigDecimal.ZERO)), runs.runs() + 1);
    }

    /** Opening balances ({@code source = OPENING}) of one month, by code. */
    public Map<String, BigDecimal> openingOfMonth(UUID employmentId, UUID legalEntityId, LocalDate month) {
        Map<String, BigDecimal> out = new java.util.LinkedHashMap<>();
        db.jdbc().sql("""
                        select balance_code, sum(amount) as amount from pay.ytd_balance
                         where tenant_id = :t and employment_id = :emp and legal_entity_id = :le
                           and balance_month = :m and source = 'OPENING'
                         group by balance_code""")
                .param("t", tenant()).param("emp", employmentId).param("le", legalEntityId)
                .param("m", month.withDayOfMonth(1))
                .query((rs, n) -> out.put(rs.getString("balance_code"), rs.getBigDecimal("amount"))).list();
        return out;
    }

    /** Opening balances of a person's tax year, by employment, legal entity and month: code → amount. */
    public List<Opening> openingOfPersonYear(UUID personId, int taxYear) {
        return db.jdbc().sql("""
                        select b.employment_id, b.legal_entity_id, b.balance_month, b.balance_code, sum(b.amount) as amount
                          from pay.ytd_balance b
                          join pay.employee_pay_profile p on p.tenant_id = b.tenant_id and p.employment_id = b.employment_id
                         where b.tenant_id = :t and p.person_id = :p and b.tax_year = :y and b.source = 'OPENING'
                         group by b.employment_id, b.legal_entity_id, b.balance_month, b.balance_code
                         order by b.balance_month""")
                .param("t", tenant()).param("p", personId).param("y", (short) taxYear)
                .query((rs, n) -> new Opening(rs.getObject("employment_id", UUID.class),
                        rs.getObject("legal_entity_id", UUID.class), rs.getObject("balance_month", LocalDate.class),
                        rs.getString("balance_code"), rs.getBigDecimal("amount"))).list();
    }

    public record Opening(UUID employmentId, UUID legalEntityId, LocalDate month, String code, BigDecimal amount) {
    }

    /** Opening balances of a legal entity's tax year (every employment), by employment then month. */
    public List<Opening> openingOfLegalEntityYear(UUID legalEntityId, int taxYear) {
        return db.jdbc().sql("""
                        select employment_id, legal_entity_id, balance_month, balance_code, sum(amount) as amount
                          from pay.ytd_balance
                         where tenant_id = :t and legal_entity_id = :le and tax_year = :y and source = 'OPENING'
                         group by employment_id, legal_entity_id, balance_month, balance_code
                         order by employment_id, balance_month, balance_code""")
                .param("t", tenant()).param("le", legalEntityId).param("y", (short) taxYear)
                .query((rs, n) -> new Opening(rs.getObject("employment_id", UUID.class),
                        rs.getObject("legal_entity_id", UUID.class), rs.getObject("balance_month", LocalDate.class),
                        rs.getString("balance_code"), rs.getBigDecimal("amount"))).list();
    }

    // ------------------------------------------------------------------------------------------ person facts

    /**
     * Employments of the person active in {@code [monthStart, monthEnd]} and, of those, how many claim the family
     * deduction ({@code PIT_FAMILY_DEDUCTION} entry covering {@code asOf}) (US-PAY-072).
     */
    public int[] familyClaims(UUID personId, LocalDate monthStart, LocalDate monthEnd, LocalDate asOf) {
        return db.jdbc().sql("""
                        select count(*) as employments,
                               count(*) filter (where exists (
                                   select 1 from jsonb_array_elements(p.primary_purposes) e
                                    where e->>'purpose' = 'PIT_FAMILY_DEDUCTION'
                                      and (e->>'from' is null or cast(e->>'from' as date) <= :d)
                                      and (e->>'to' is null or cast(e->>'to' as date) > :d))) as claims
                          from pay.employee_pay_profile p
                         where p.tenant_id = :t and p.person_id = :p
                           and p.employment_status not in ('CANCELLED', 'PRE_HIRE')
                           and p.hire_date <= :me and (p.end_date is null or p.end_date >= :ms)""")
                .param("t", tenant()).param("p", personId).param("d", asOf).param("ms", monthStart)
                .param("me", monthEnd)
                .query((rs, n) -> new int[] {rs.getInt("employments"), rs.getInt("claims")}).single();
    }

    /** The employment has a {@code PIT_FAMILY_DEDUCTION} entry covering {@code asOf}. */
    public boolean claimsFamily(UUID employmentId, LocalDate asOf) {
        return db.jdbc().sql("""
                        select exists (select 1 from pay.employee_pay_profile p, jsonb_array_elements(p.primary_purposes) e
                                        where p.tenant_id = :t and p.employment_id = :emp
                                          and e->>'purpose' = 'PIT_FAMILY_DEDUCTION'
                                          and (e->>'from' is null or cast(e->>'from' as date) <= :d)
                                          and (e->>'to' is null or cast(e->>'to' as date) > :d))""")
                .param("t", tenant()).param("emp", employmentId).param("d", asOf).query(Boolean.class).single();
    }

    /** A valid 08/CK-TNCN of an employee for the tax year (BR-PAY-055). */
    public boolean employeeCommitment(UUID employmentId, int taxYear) {
        return db.jdbc().sql("""
                        select exists (select 1 from pay.pit_commitment where tenant_id = :t and payee_kind = 'EMPLOYEE'
                                          and employment_id = :e and tax_year = :y and status = 'VALID')""")
                .param("t", tenant()).param("e", employmentId).param("y", (short) taxYear)
                .query(Boolean.class).single();
    }

    private static Withholding row(ResultSet rs, int n) throws SQLException {
        return new Withholding(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class),
                rs.getObject("run_employee_id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("person_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("tax_month", LocalDate.class), rs.getString("residency"), rs.getString("method"),
                rs.getBoolean("is_family_deduction_applied"), rs.getBigDecimal("gross_taxable_amount"),
                rs.getBigDecimal("exempt_amount"), rs.getBigDecimal("si_deduction_amount"),
                rs.getBigDecimal("self_deduction_amount"), rs.getInt("dependant_count"),
                rs.getBigDecimal("dependant_deduction_amount"), rs.getBigDecimal("other_deduction_amount"),
                rs.getBigDecimal("assessable_amount"), rs.getBigDecimal("pit_month_total"),
                rs.getBigDecimal("pit_already_withheld"), rs.getBigDecimal("pit_amount"),
                rs.getBigDecimal("pit_borne_by_employer"), rs.getLong("legal_pack_version"),
                rs.getString("run_status"), rs.getString("run_type"));
    }
}
