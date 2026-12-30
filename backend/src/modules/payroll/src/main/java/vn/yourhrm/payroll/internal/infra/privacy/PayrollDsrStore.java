package vn.yourhrm.payroll.internal.infra.privacy;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Reads of the Payroll data-subject-request handler (BR-SAAS-081): the person's employments known to Payroll
 * ({@code pay.employee_pay_profile}, plus employments that only appear on results) and, per record group, every row
 * of the person or of those employments as JSON. Sealed and blind-index columns ({@code *_enc}, {@code *_bidx}) and
 * {@code tenant_id} are left out; the subject's own P3 values are read by the handler through
 * {@link PaySealedColumnStore}.
 */
@Component
public class PayrollDsrStore {

    /** A record group: export section name (= table), the key column ({@code person_id} / {@code employment_id}). */
    public record Section(String table, String keyColumn, boolean byPerson) {
    }

    private static Section emp(String table) {
        return new Section(table, "employment_id", false);
    }

    private static Section person(String table, String column) {
        return new Section(table, column, true);
    }

    /** Record groups exported; fixed, no user input. */
    public static final List<Section> SECTIONS = List.of(
            emp("pay.employee_pay_profile"), emp("pay.pay_group_assignment"), emp("pay.payment_method"),
            emp("pay.ext_hr_salary"), emp("pay.ext_hr_dependant_count"), emp("pay.ext_hr_dependant_claim"),
            emp("pay.ext_hr_insurance_participation"), emp("pay.ext_hr_work_interruption"),
            person("pay.ext_hr_bank_split", "person_id"), person("pay.ext_hr_presence_period", "person_id"),
            emp("pay.ext_att_result"), emp("pay.variable_input"), emp("pay.fx_conversion"),
            emp("pay.people_event_intake"), emp("pay.run_input_snapshot"), emp("pay.run_employee"),
            emp("pay.result_line"), emp("pay.run_result_history"), emp("pay.result_archive"),
            emp("pay.run_calc_change"), emp("pay.retro_case"), emp("pay.retro_item"), emp("pay.ytd_balance"),
            emp("pay.legacy_payroll_line"), emp("pay.si_contribution"), emp("pay.si_declaration_line"),
            emp("pay.si_retro_adjustment"), emp("pay.si_debt_employee"), emp("pay.pit_withholding"),
            emp("pay.pit_retro_recalc"), emp("pay.prior_employer_income"), emp("pay.residency_check"),
            emp("pay.pit_commitment"), emp("pay.pit_finalisation_auth"), emp("pay.pit_finalisation_line"),
            emp("pay.pit_certificate"), emp("pay.loan"), emp("pay.deduction_order"), emp("pay.deduction_recovery"),
            emp("pay.advance_request"), emp("pay.bonus_eligibility"), emp("pay.final_settlement"),
            emp("pay.payslip"), person("pay.payslip_delivery_preference", "person_id"),
            emp("pay.bank_payment_line"), emp("pay.split_payment_cash"), emp("pay.cost_allocation"),
            emp("pay.cost_allocation_hours"), person("pay.casual_payee", "hr_person_id"));

    /** An employment of the person as Payroll knows it ({@code endDate} null while live or unknown). */
    public record Employment(UUID employmentId, UUID legalEntityId, LocalDate hireDate, LocalDate endDate,
            String status) {

        public boolean live() {
            return !"TERMINATED".equals(status) && !"CANCELLED".equals(status);
        }
    }

    private final PayDb db;
    private final JsonMapper json;

    public PayrollDsrStore(PayDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static String[] ids(List<UUID> ids) {
        return ids.stream().map(UUID::toString).toArray(String[]::new);
    }

    public List<Employment> employmentsOfPerson(UUID personId) {
        return db.jdbc().sql("""
                        select employment_id, legal_entity_id, hire_date, end_date, employment_status
                          from pay.employee_pay_profile where tenant_id = :t and person_id = :p
                        union all
                        select distinct r.employment_id, r.legal_entity_id, null::date, null::date, 'UNKNOWN'
                          from pay.run_employee r
                         where r.tenant_id = :t and r.person_id = :p
                           and not exists (select 1 from pay.employee_pay_profile e
                                            where e.tenant_id = r.tenant_id and e.employment_id = r.employment_id)
                         order by 3 nulls last, 1""")
                .param("t", tenant()).param("p", personId)
                .query((rs, n) -> new Employment(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, LocalDate.class), rs.getObject(4, LocalDate.class), rs.getString(5)))
                .list();
    }

    /** Every row of the section for the person / the employments, as JSON objects. */
    public List<Map<String, Object>> rows(Section s, UUID personId, List<UUID> employments) {
        if (!s.byPerson() && employments.isEmpty()) {
            return List.of();
        }
        String key = s.byPerson() ? "x." + s.keyColumn() + " = cast(:k as uuid)"
                : "x." + s.keyColumn() + " = any(cast(:e as uuid[]))";
        var q = db.jdbc().sql("""
                        select (select coalesce(jsonb_object_agg(j.key, j.value), '{}'::jsonb)
                                  from jsonb_each(to_jsonb(x)) j
                                 where j.key <> 'tenant_id' and j.key not like '%\\_enc' and j.key not like '%\\_bidx'
                               )::text
                          from """ + " " + s.table() + " x where x.tenant_id = :t and " + key + " order by x.id")
                .param("t", tenant());
        q = s.byPerson() ? q.param("k", personId.toString()) : q.param("e", ids(employments));
        TypeReference<Map<String, Object>> type = new TypeReference<>() {
        };
        return q.query(String.class).list().stream().map(t -> json.readValue(t, type)).toList();
    }

    /** The end of the last pay period with a result of the employments (anchor of the record retention), or null. */
    public LocalDate lastResultPeriodEnd(List<UUID> employments) {
        if (employments.isEmpty()) {
            return null;
        }
        return db.jdbc().sql("""
                        select max(p.period_end)
                          from pay.run_employee r
                          join pay.payroll_run u on u.tenant_id = r.tenant_id and u.id = r.run_id
                          join pay.pay_period p on p.tenant_id = u.tenant_id and p.id = u.pay_period_id
                         where r.tenant_id = :t and r.employment_id = any(cast(:e as uuid[]))""")
                .param("t", tenant()).param("e", ids(employments)).query(LocalDate.class).optional().orElse(null);
    }

    /** Whether the person has a payslip password set. */
    public boolean hasPayslipPassword(UUID personId) {
        return db.jdbc().sql("""
                        select count(*) from pay.payslip_delivery_preference
                         where tenant_id = :t and person_id = :p and pdf_password_enc is not null""")
                .param("t", tenant()).param("p", personId).query(Long.class).single() > 0;
    }
}
