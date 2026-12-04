package vn.yourhrm.payroll.internal.infra.inbound;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Payroll's read-only copies of People and T&amp;A facts (DDL 005 §4, DESIGN §2.2): {@code employee_pay_profile},
 * {@code ext_hr_salary}, {@code ext_hr_dependant_claim}, {@code ext_hr_insurance_participation} and
 * {@code ext_att_result}. Every write is idempotent on the owner's id, so a redelivered event changes nothing. Must
 * run inside a Payroll transaction.
 */
@Component
public class ProjectionStore {

    private final PayDb db;
    private final JsonMapper json;

    public ProjectionStore(PayDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    // ------------------------------------------------------------------------------------------ profile

    /** An employment as People hired it (or re-sent it). Payroll-only settings are kept. */
    public record Hire(UUID employmentId, UUID personId, UUID legalEntityId, UUID orgUnitId, String employeeNo,
            String fullName, String status, LocalDate hireDate, String workerCategoryCode,
            String employeeCategoryCode, UUID locationId) {

        public Hire(UUID employmentId, UUID personId, UUID legalEntityId, UUID orgUnitId, String employeeNo,
                String fullName, String status, LocalDate hireDate, String workerCategoryCode) {
            this(employmentId, personId, legalEntityId, orgUnitId, employeeNo, fullName, status, hireDate,
                    workerCategoryCode, null, null);
        }
    }

    public void upsertHire(Hire h, UUID eventId) {
        db.jdbc().sql("""
                        insert into pay.employee_pay_profile (tenant_id, employment_id, person_id, legal_entity_id,
                               org_unit_id, employee_no, full_name, employment_status, hire_date, worker_category_code,
                               employee_category_code, location_id, source_event_id)
                        values (:t, :emp, :person, :le, :ou, :no, :name, :st, :hire, :wc, :ec, :loc, :ev)
                        on conflict (tenant_id, employment_id) do update
                           set person_id = excluded.person_id, legal_entity_id = excluded.legal_entity_id,
                               org_unit_id = coalesce(excluded.org_unit_id, pay.employee_pay_profile.org_unit_id),
                               employee_no = excluded.employee_no, full_name = excluded.full_name,
                               employment_status = case when pay.employee_pay_profile.employment_status
                                                            in ('TERMINATED', 'CANCELLED')
                                                        then pay.employee_pay_profile.employment_status
                                                        else excluded.employment_status end,
                               hire_date = excluded.hire_date, worker_category_code = excluded.worker_category_code,
                               employee_category_code = coalesce(excluded.employee_category_code,
                                                                 pay.employee_pay_profile.employee_category_code),
                               location_id = coalesce(excluded.location_id, pay.employee_pay_profile.location_id),
                               source_event_id = excluded.source_event_id, synced_at = now(),
                               version = pay.employee_pay_profile.version + 1""")
                .param("t", tenant()).param("emp", h.employmentId()).param("person", h.personId())
                .param("le", h.legalEntityId()).param("ou", h.orgUnitId()).param("no", h.employeeNo())
                .param("name", h.fullName()).param("st", h.status()).param("hire", h.hireDate())
                .param("wc", h.workerCategoryCode()).param("ec", h.employeeCategoryCode())
                .param("loc", h.locationId()).param("ev", eventId)
                .update();
    }

    /** Status and end date (termination date, inclusive; null clears it). False when the profile is unknown. */
    public boolean setStatus(UUID employmentId, String status, LocalDate endDate, UUID eventId) {
        return db.jdbc().sql("""
                        update pay.employee_pay_profile
                           set employment_status = :st, end_date = :end, source_event_id = :ev, synced_at = now(),
                               version = version + 1
                         where tenant_id = :t and employment_id = :emp""")
                .param("st", status).param("end", endDate).param("ev", eventId).param("t", tenant())
                .param("emp", employmentId).update() > 0;
    }

    /** The current contract: type and term ({@code endDate} inclusive, null for an indefinite contract). */
    public boolean setContract(UUID employmentId, String contractTypeCode, LocalDate startDate, LocalDate endDate,
            UUID eventId) {
        return db.jdbc().sql("""
                        update pay.employee_pay_profile
                           set contract_type_code = :c, contract_start_date = :s, contract_end_date = :e,
                               source_event_id = :ev, synced_at = now(), version = version + 1
                         where tenant_id = :t and employment_id = :emp""")
                .param("c", contractTypeCode).param("s", startDate).param("e", endDate).param("ev", eventId)
                .param("t", tenant()).param("emp", employmentId)
                .update() > 0;
    }

    /** Current pay basis cache (the dated truth is {@code ext_hr_salary}). */
    public void setPayBasis(UUID employmentId, String payBasis) {
        db.jdbc().sql("""
                        update pay.employee_pay_profile set pay_basis = :b, synced_at = now(), version = version + 1
                         where tenant_id = :t and employment_id = :emp""")
                .param("b", payBasis).param("t", tenant()).param("emp", employmentId).update();
    }

    /** Tax residency of every employment of the person. Returns the number of profiles updated. */
    public int setResidency(UUID personId, String residency, LocalDate from, UUID eventId) {
        return db.jdbc().sql("""
                        update pay.employee_pay_profile
                           set tax_residency = :r, tax_residency_from = :from, source_event_id = :ev,
                               synced_at = now(), version = version + 1
                         where tenant_id = :t and person_id = :p""")
                .param("r", residency).param("from", from).param("ev", eventId).param("t", tenant())
                .param("p", personId).update();
    }

    /** Union membership of the person's employments (People special status UNION_MEMBER, IF-PAY-C-16). */
    public int setUnionMember(UUID personId, boolean member, LocalDate from, UUID eventId) {
        return db.jdbc().sql("""
                        update pay.employee_pay_profile
                           set is_trade_union_member = :m, trade_union_member_from = :from, source_event_id = :ev,
                               synced_at = now(), version = version + 1
                         where tenant_id = :t and person_id = :p""")
                .param("m", member).param("from", member ? from : null).param("ev", eventId).param("t", tenant())
                .param("p", personId).update();
    }

    /** Replaces the employment's dated entry for {@code purpose} in {@code primary_purposes}. */
    public boolean setPrimaryPurpose(UUID employmentId, String purpose, LocalDate from, LocalDate to,
            UUID eventId) {
        Optional<String> current = db.jdbc().sql("""
                        select primary_purposes::text from pay.employee_pay_profile
                         where tenant_id = :t and employment_id = :emp for update""")
                .param("t", tenant()).param("emp", employmentId).query(String.class).optional();
        if (current.isEmpty()) {
            return false;
        }
        List<Map<String, Object>> entries = new ArrayList<>();
        for (Object o : json.readValue(current.get(), List.class)) {
            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) o;
            if (!purpose.equals(m.get("purpose"))) {
                entries.add(m);
            }
        }
        if (to == null || to.isAfter(from)) {
            Map<String, Object> e = new java.util.LinkedHashMap<>();
            e.put("purpose", purpose);
            e.put("from", from.toString());
            e.put("to", to == null ? null : to.toString());
            entries.add(e);
        }
        db.jdbc().sql("""
                        update pay.employee_pay_profile
                           set primary_purposes = cast(:p as jsonb), source_event_id = :ev, synced_at = now(),
                               version = version + 1
                         where tenant_id = :t and employment_id = :emp""")
                .param("p", json.writeValueAsString(entries)).param("ev", eventId).param("t", tenant())
                .param("emp", employmentId).update();
        return true;
    }

    /** The profile as the engine reads it. */
    public record ProfileRow(UUID employmentId, UUID personId, UUID legalEntityId, UUID orgUnitId,
            String employeeNo, String fullName, String status, LocalDate hireDate, LocalDate endDate,
            String workerCategoryCode, String contractTypeCode, String payBasis, String taxResidency,
            LocalDate taxResidencyFrom, boolean tradeUnionMember, String primaryPurposesJson) {
    }

    public Optional<ProfileRow> profile(UUID employmentId) {
        return db.jdbc().sql("""
                        select employment_id, person_id, legal_entity_id, org_unit_id, employee_no, full_name,
                               employment_status, hire_date, end_date, worker_category_code, contract_type_code,
                               pay_basis, tax_residency, tax_residency_from, is_trade_union_member,
                               primary_purposes::text as purposes
                          from pay.employee_pay_profile where tenant_id = :t and employment_id = :emp""")
                .param("t", tenant()).param("emp", employmentId)
                .query((rs, n) -> new ProfileRow(rs.getObject("employment_id", UUID.class),
                        rs.getObject("person_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                        rs.getObject("org_unit_id", UUID.class), rs.getString("employee_no"),
                        rs.getString("full_name"), rs.getString("employment_status"),
                        rs.getObject("hire_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                        rs.getString("worker_category_code"), rs.getString("contract_type_code"),
                        rs.getString("pay_basis"), rs.getString("tax_residency"),
                        rs.getObject("tax_residency_from", LocalDate.class), rs.getBoolean("is_trade_union_member"),
                        rs.getString("purposes")))
                .optional();
    }

    /** Employments of the legal entity employed at some point in {@code [from, to]}, by employee number. */
    public List<ProfileRow> profilesOf(UUID legalEntityId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select employment_id, person_id, legal_entity_id, org_unit_id, employee_no, full_name,
                               employment_status, hire_date, end_date, worker_category_code, contract_type_code,
                               pay_basis, tax_residency, tax_residency_from, is_trade_union_member,
                               primary_purposes::text as purposes
                          from pay.employee_pay_profile
                         where tenant_id = :t and legal_entity_id = :le and employment_status <> 'CANCELLED'
                           and hire_date <= :to and (end_date is null or end_date >= :from)
                         order by employee_no""")
                .param("t", tenant()).param("le", legalEntityId).param("from", from).param("to", to)
                .query((rs, n) -> new ProfileRow(rs.getObject("employment_id", UUID.class),
                        rs.getObject("person_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                        rs.getObject("org_unit_id", UUID.class), rs.getString("employee_no"),
                        rs.getString("full_name"), rs.getString("employment_status"),
                        rs.getObject("hire_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                        rs.getString("worker_category_code"), rs.getString("contract_type_code"),
                        rs.getString("pay_basis"), rs.getString("tax_residency"),
                        rs.getObject("tax_residency_from", LocalDate.class), rs.getBoolean("is_trade_union_member"),
                        rs.getString("purposes")))
                .list();
    }

    /** The employment of the legal entity with this employee number (case-insensitive). */
    public Optional<UUID> employmentByNumber(UUID legalEntityId, String employeeNo) {
        return db.jdbc().sql("""
                        select employment_id from pay.employee_pay_profile
                         where tenant_id = :t and legal_entity_id = :le and upper(employee_no) = upper(:no)
                           and employment_status <> 'CANCELLED'
                         order by hire_date desc limit 1""")
                .param("t", tenant()).param("le", legalEntityId).param("no", employeeNo.strip())
                .query(UUID.class).optional();
    }

    /** Number of profiles of the person (a single employment claims the family deduction by default). */
    public int employmentsOfPerson(UUID personId) {
        return db.jdbc().sql("""
                        select count(*) from pay.employee_pay_profile
                         where tenant_id = :t and person_id = :p and employment_status in ('ACTIVE','SUSPENDED')""")
                .param("t", tenant()).param("p", personId).query(Integer.class).single();
    }

    // ------------------------------------------------------------------------------------------ salary

    public record SalaryVersion(UUID salaryRecordId, UUID employmentId, String payBasis, String salaryKind,
            BigDecimal baseSalaryAmount, BigDecimal agreedNetAmount, BigDecimal siSalaryAmount,
            String currencyCode, String payScaleCode, String payScaleStepCode, BigDecimal probationPct,
            List<Map<String, Object>> allowances, LocalDate validFrom, LocalDate validTo) {
    }

    /** A salary-record version, inserted or refreshed (one row per {@code salary_record_id}). */
    public void upsertSalary(SalaryVersion v, UUID eventId) {
        db.jdbc().sql("""
                        insert into pay.ext_hr_salary (tenant_id, salary_record_id, employment_id, pay_basis,
                               salary_kind, base_salary_amount, agreed_net_amount, si_salary_amount, currency_code,
                               pay_scale_code, pay_scale_step_code, probation_pct, allowances, valid_from, valid_to,
                               recorded_at, source_event_id)
                        values (:t, :rec, :emp, :basis, :kind, :base, :net, :si, :cur, :scale, :step, :prob,
                                cast(:alw as jsonb), :from, :to, now(), :ev)
                        on conflict (tenant_id, salary_record_id) do update
                           set pay_basis = excluded.pay_basis, salary_kind = excluded.salary_kind,
                               base_salary_amount = excluded.base_salary_amount,
                               agreed_net_amount = excluded.agreed_net_amount,
                               si_salary_amount = excluded.si_salary_amount, currency_code = excluded.currency_code,
                               pay_scale_code = excluded.pay_scale_code,
                               pay_scale_step_code = excluded.pay_scale_step_code,
                               probation_pct = excluded.probation_pct, allowances = excluded.allowances,
                               valid_from = excluded.valid_from, valid_to = excluded.valid_to,
                               source_event_id = excluded.source_event_id, synced_at = now()""")
                .param("t", tenant()).param("rec", v.salaryRecordId()).param("emp", v.employmentId())
                .param("basis", v.payBasis()).param("kind", v.salaryKind()).param("base", v.baseSalaryAmount())
                .param("net", v.agreedNetAmount()).param("si", v.siSalaryAmount())
                .param("cur", v.currencyCode() == null ? "VND" : v.currencyCode()).param("scale", v.payScaleCode())
                .param("step", v.payScaleStepCode()).param("prob", v.probationPct())
                .param("alw", json.writeValueAsString(v.allowances())).param("from", v.validFrom())
                .param("to", v.validTo()).param("ev", eventId)
                .update();
    }

    /** A correction replaced the version: it stays for history (bi-temporal) but no longer applies. */
    public void supersedeSalary(UUID salaryRecordId) {
        db.jdbc().sql("""
                        update pay.ext_hr_salary set superseded_at = now(), synced_at = now()
                         where tenant_id = :t and salary_record_id = :rec and superseded_at is null""")
                .param("t", tenant()).param("rec", salaryRecordId).update();
    }

    /** A change closed the version on {@code validTo} (exclusive), unless it already ends earlier. */
    public void closeSalary(UUID salaryRecordId, LocalDate validTo) {
        db.jdbc().sql("""
                        update pay.ext_hr_salary set valid_to = :to, synced_at = now()
                         where tenant_id = :t and salary_record_id = :rec and valid_from < :to
                           and (valid_to is null or valid_to > :to)""")
                .param("to", validTo).param("t", tenant()).param("rec", salaryRecordId).update();
    }

    /** The current (not superseded) versions overlapping {@code [from, to]}, oldest first. */
    public List<SalaryVersion> salaries(UUID employmentId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select salary_record_id, employment_id, pay_basis, salary_kind, base_salary_amount,
                               agreed_net_amount, si_salary_amount, currency_code, pay_scale_code,
                               pay_scale_step_code, probation_pct, allowances::text as alw, valid_from, valid_to
                          from pay.ext_hr_salary
                         where tenant_id = :t and employment_id = :emp and superseded_at is null
                           and valid_from <= :to and (valid_to is null or valid_to > :from)
                         order by valid_from""")
                .param("t", tenant()).param("emp", employmentId).param("from", from).param("to", to)
                .query((rs, n) -> new SalaryVersion(rs.getObject("salary_record_id", UUID.class),
                        rs.getObject("employment_id", UUID.class), rs.getString("pay_basis"),
                        rs.getString("salary_kind"), rs.getBigDecimal("base_salary_amount"),
                        rs.getBigDecimal("agreed_net_amount"), rs.getBigDecimal("si_salary_amount"),
                        rs.getString("currency_code"), rs.getString("pay_scale_code"),
                        rs.getString("pay_scale_step_code"), rs.getBigDecimal("probation_pct"),
                        allowances(rs.getString("alw")), rs.getObject("valid_from", LocalDate.class),
                        rs.getObject("valid_to", LocalDate.class)))
                .list();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> allowances(String text) {
        return text == null ? List.of() : (List<Map<String, Object>>) (List<?>) json.readValue(text, List.class);
    }

    // ------------------------------------------------------------------------------------------ dependants

    public void upsertDependantClaim(UUID dependantId, UUID employmentId, UUID personId, LocalDate fromMonth,
            LocalDate toMonth, String reasonCode, String relationshipCode, UUID eventId) {
        db.jdbc().sql("""
                        insert into pay.ext_hr_dependant_claim (tenant_id, dependant_id, employment_id, person_id,
                               from_month, to_month, reason_code, relationship_code, source_event_id)
                        values (:t, :d, :emp, :p, :from, :to, :r, :rel, :ev)
                        on conflict (tenant_id, dependant_id) do update
                           set employment_id = excluded.employment_id, from_month = excluded.from_month,
                               to_month = excluded.to_month, reason_code = coalesce(excluded.reason_code,
                               pay.ext_hr_dependant_claim.reason_code),
                               relationship_code = coalesce(excluded.relationship_code,
                               pay.ext_hr_dependant_claim.relationship_code), source_event_id = excluded.source_event_id,
                               synced_at = now()""")
                .param("t", tenant()).param("d", dependantId).param("emp", employmentId).param("p", personId)
                .param("from", fromMonth.withDayOfMonth(1))
                .param("to", toMonth == null ? null : toMonth.withDayOfMonth(1)).param("r", reasonCode)
                .param("rel", relationshipCode).param("ev", eventId)
                .update();
    }

    /** A dependant claimed by an employment: months inclusive, {@code toMonth} null while open. */
    public record DependantClaim(UUID dependantId, UUID employmentId, UUID personId, LocalDate fromMonth,
            LocalDate toMonth, String reasonCode, String relationshipCode) {
    }

    /** Claims of the employment overlapping the months {@code [fromMonth, toMonth]}, by start month. */
    public List<DependantClaim> dependantClaims(UUID employmentId, LocalDate fromMonth, LocalDate toMonth) {
        return db.jdbc().sql("""
                        select dependant_id, employment_id, person_id, from_month, to_month, reason_code,
                               relationship_code
                          from pay.ext_hr_dependant_claim
                         where tenant_id = :t and employment_id = :emp and from_month <= :to
                           and (to_month is null or to_month >= :from)
                         order by from_month, dependant_id""")
                .param("t", tenant()).param("emp", employmentId).param("from", fromMonth.withDayOfMonth(1))
                .param("to", toMonth.withDayOfMonth(1))
                .query((rs, n) -> new DependantClaim(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, LocalDate.class),
                        rs.getObject(5, LocalDate.class), rs.getString(6), rs.getString(7)))
                .list();
    }

    /** Ends a claim with the month before {@code firstMonthWithout} (a TRANSFERRED claim's previous row). */
    public void endDependantClaim(UUID dependantId, LocalDate lastMonth) {
        db.jdbc().sql("""
                        update pay.ext_hr_dependant_claim set to_month = :to, synced_at = now()
                         where tenant_id = :t and dependant_id = :d and (to_month is null or to_month > :to)""")
                .param("to", lastMonth.withDayOfMonth(1)).param("t", tenant()).param("d", dependantId).update();
    }

    /** Claims of the employment covering {@code month}. */
    public int dependantCount(UUID employmentId, LocalDate month) {
        return db.jdbc().sql("""
                        select count(*) from pay.ext_hr_dependant_claim
                         where tenant_id = :t and employment_id = :emp and from_month <= :m
                           and (to_month is null or to_month >= :m)""")
                .param("t", tenant()).param("emp", employmentId).param("m", month.withDayOfMonth(1))
                .query(Integer.class).single();
    }

    // ------------------------------------------------------------------------------------------ presence in VN

    /** A stay in Vietnam: {@code exitDate} is the inclusive last day, null while the person is still there. */
    public record Stay(LocalDate entryDate, LocalDate exitDate) {
    }

    public void upsertPresence(UUID presencePeriodId, UUID personId, LocalDate entryDate, LocalDate exitDate,
            UUID eventId) {
        db.jdbc().sql("""
                        insert into pay.ext_hr_presence_period (tenant_id, presence_period_id, person_id, entry_date,
                               exit_date, source_event_id)
                        values (:t, :id, :p, :in, :out, :ev)
                        on conflict (tenant_id, presence_period_id) do update
                           set entry_date = excluded.entry_date, exit_date = excluded.exit_date,
                               source_event_id = excluded.source_event_id, synced_at = now()""")
                .param("t", tenant()).param("id", presencePeriodId).param("p", personId).param("in", entryDate)
                .param("out", exitDate).param("ev", eventId)
                .update();
    }

    /** A contract suspension or temporary transfer (US-PAY-053; {@code validTo} inclusive, null = open). */
    public record Interruption(UUID sourceId, UUID employmentId, String kind, LocalDate validFrom, LocalDate validTo,
            Integer previousWageWorkingDays, BigDecimal wageFloorPct, boolean notBelowRegionalMinimum) {
    }

    public void upsertInterruption(Interruption i, String reasonCode, UUID eventId) {
        db.jdbc().sql("""
                        insert into pay.ext_hr_work_interruption (tenant_id, source_id, employment_id, kind, valid_from,
                               valid_to, reason_code, previous_wage_working_days, wage_floor_pct,
                               not_below_regional_minimum, source_event_id)
                        values (:t, :s, :e, :k, :f, :to, :r, :d, :pct, :min, :ev)
                        on conflict (tenant_id, source_id) do update
                           set valid_from = excluded.valid_from, valid_to = excluded.valid_to,
                               reason_code = coalesce(excluded.reason_code, pay.ext_hr_work_interruption.reason_code),
                               previous_wage_working_days = excluded.previous_wage_working_days,
                               wage_floor_pct = excluded.wage_floor_pct,
                               not_below_regional_minimum = excluded.not_below_regional_minimum,
                               source_event_id = excluded.source_event_id, synced_at = now()""")
                .param("t", tenant()).param("s", i.sourceId()).param("e", i.employmentId()).param("k", i.kind())
                .param("f", i.validFrom()).param("to", i.validTo()).param("r", reasonCode)
                .param("d", i.previousWageWorkingDays()).param("pct", i.wageFloorPct())
                .param("min", i.notBelowRegionalMinimum()).param("ev", eventId).update();
    }

    /**
     * Ends an interruption on {@code lastDay}: the one of {@code sourceId}, else the open one of the kind (a RESUMED
     * suspension). Returns the source id ended, null when there was none.
     */
    public UUID endInterruption(UUID sourceId, UUID employmentId, String kind, LocalDate lastDay, UUID eventId) {
        List<UUID> ids = db.jdbc().sql("""
                        update pay.ext_hr_work_interruption
                           set valid_to = greatest(valid_from, cast(:to as date)), source_event_id = :ev, synced_at = now()
                         where tenant_id = :t and employment_id = :e and kind = :k
                           and (source_id = cast(:s as uuid) or (cast(:s as uuid) is null and valid_to is null))
                        returning source_id""")
                .param("to", lastDay).param("ev", eventId).param("t", tenant()).param("e", employmentId)
                .param("k", kind).param("s", sourceId).query(UUID.class).list();
        return ids.isEmpty() ? null : ids.getFirst();
    }

    public boolean deleteInterruption(UUID sourceId) {
        return db.jdbc().sql("delete from pay.ext_hr_work_interruption where tenant_id = :t and source_id = :s")
                .param("t", tenant()).param("s", sourceId).update() > 0;
    }

    /** The interruptions overlapping {@code [from, to]}, oldest first. */
    public List<Interruption> interruptions(UUID employmentId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select source_id, employment_id, kind, valid_from, valid_to, previous_wage_working_days,
                               wage_floor_pct, not_below_regional_minimum
                          from pay.ext_hr_work_interruption
                         where tenant_id = :t and employment_id = :e and valid_from <= :to
                           and (valid_to is null or valid_to >= :from)
                         order by valid_from, source_id""")
                .param("t", tenant()).param("e", employmentId).param("from", from).param("to", to)
                .query((rs, n) -> new Interruption(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getObject(4, LocalDate.class), rs.getObject(5, LocalDate.class),
                        (Integer) rs.getObject(6), rs.getBigDecimal(7), rs.getBoolean(8)))
                .list();
    }

    /** The person's stays in Vietnam, oldest first. */
    public List<Stay> stays(UUID personId) {
        return db.jdbc().sql("""
                        select entry_date, exit_date from pay.ext_hr_presence_period
                         where tenant_id = :t and person_id = :p order by entry_date""")
                .param("t", tenant()).param("p", personId)
                .query((rs, n) -> new Stay(rs.getObject("entry_date", LocalDate.class),
                        rs.getObject("exit_date", LocalDate.class)))
                .list();
    }

    /** Persons with at least one recorded stay in Vietnam. */
    public java.util.Set<UUID> personsWithStays(java.util.Collection<UUID> personIds) {
        if (personIds.isEmpty()) {
            return java.util.Set.of();
        }
        return new java.util.HashSet<>(db.jdbc().sql("""
                        select distinct person_id from pay.ext_hr_presence_period
                         where tenant_id = :t and person_id in (:ps)""")
                .param("t", tenant()).param("ps", personIds).query(UUID.class).list());
    }

    // ------------------------------------------------------------------------------------------ insurance

    /**
     * @param basisRule People's multi-contract rule (US-PAY-062, {@code insurance.multi_contract_rule}):
     *                  FIRST_CONTRACT, HIGHEST_SALARY or EACH_EMPLOYER; null when exempt or unknown. It is the
     *                  {@code si_contribution.rule_applied} of the month ({@link #ruleApplied()}).
     */
    public record Participation(UUID sourceRecordId, UUID employmentId, UUID personId, String insuranceType,
            String status, String exemptionReasonCode, LocalDate validFrom, LocalDate validTo, String basisRule) {

        public Participation(UUID sourceRecordId, UUID employmentId, UUID personId, String insuranceType,
                String status, String exemptionReasonCode, LocalDate validFrom, LocalDate validTo) {
            this(sourceRecordId, employmentId, personId, insuranceType, status, exemptionReasonCode, validFrom,
                    validTo, null);
        }

        /** The rule recorded on a contribution: People's basis rule, SINGLE when it gave none. */
        public String ruleApplied() {
            return basisRule == null ? "SINGLE" : basisRule;
        }
    }

    public void upsertParticipation(Participation p, UUID eventId) {
        db.jdbc().sql("""
                        insert into pay.ext_hr_insurance_participation (tenant_id, source_record_id, employment_id,
                               person_id, insurance_type, participation_status, exemption_reason_code, valid_from,
                               valid_to, basis_rule, source_event_id)
                        values (:t, :src, :emp, :p, :type, :st, :ex, :from, :to, :rule, :ev)
                        on conflict (tenant_id, source_record_id) do update
                           set participation_status = excluded.participation_status,
                               exemption_reason_code = excluded.exemption_reason_code,
                               basis_rule = excluded.basis_rule,
                               valid_from = excluded.valid_from, valid_to = excluded.valid_to,
                               source_event_id = excluded.source_event_id, synced_at = now()""")
                .param("t", tenant()).param("src", p.sourceRecordId()).param("emp", p.employmentId())
                .param("p", p.personId()).param("type", p.insuranceType()).param("st", p.status())
                .param("ex", p.exemptionReasonCode()).param("from", p.validFrom()).param("to", p.validTo())
                .param("rule", p.basisRule()).param("ev", eventId)
                .update();
    }

    public void deleteParticipation(UUID sourceRecordId) {
        db.jdbc().sql("delete from pay.ext_hr_insurance_participation where tenant_id = :t and source_record_id = :s")
                .param("t", tenant()).param("s", sourceRecordId).update();
    }

    /** Rows of the employment overlapping {@code [from, to]}. */
    public List<Participation> participations(UUID employmentId, LocalDate from, LocalDate to) {
        return db.jdbc().sql("""
                        select source_record_id, employment_id, person_id, insurance_type, participation_status,
                               exemption_reason_code, valid_from, valid_to, basis_rule
                          from pay.ext_hr_insurance_participation
                         where tenant_id = :t and employment_id = :emp and valid_from <= :to
                           and (valid_to is null or valid_to > :from)
                         order by insurance_type, valid_from""")
                .param("t", tenant()).param("emp", employmentId).param("from", from).param("to", to)
                .query((rs, n) -> new Participation(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getObject(7, LocalDate.class), rs.getObject(8, LocalDate.class), rs.getString(9)))
                .list();
    }

    // ------------------------------------------------------------------------------------------ attendance

    public record AttResult(UUID attPeriodId, UUID attResultId, int resultVersion, String scope, String kind,
            UUID employmentId, UUID legalEntityId, UUID payGroupId, LocalDate periodStart, LocalDate periodEnd,
            String checksum, String resultStatus, String periodStatus, boolean current) {
    }

    /** A newly published version: it becomes current for its period and scope (off-cycle retro results add up). */
    public void publishAttResult(AttResult r, UUID eventId) {
        if (!"OFF_CYCLE_RETRO".equals(r.kind())) {
            db.jdbc().sql("""
                            update pay.ext_att_result set is_current = false, synced_at = now()
                             where tenant_id = :t and att_period_id = :p and is_current
                               and result_kind <> 'OFF_CYCLE_RETRO' and att_result_id <> :r
                               and scope_key = coalesce(cast(:emp as uuid),
                                                        '00000000-0000-0000-0000-000000000000'::uuid)""")
                    .param("t", tenant()).param("p", r.attPeriodId()).param("r", r.attResultId())
                    .param("emp", r.employmentId()).update();
        }
        db.jdbc().sql("""
                        insert into pay.ext_att_result (tenant_id, att_period_id, att_result_id, result_version,
                               result_scope, result_kind, employment_id, legal_entity_id, pay_group_id, period_start,
                               period_end, result_checksum, result_status, att_period_status, is_current, closed_at,
                               source_event_id)
                        values (:t, :p, :r, :v, :scope, :kind, :emp, :le, :pg, :ps, :pe, :sum, 'PUBLISHED', 'CLOSED',
                                true, now(), :ev)
                        on conflict (tenant_id, att_result_id) do nothing""")
                .param("t", tenant()).param("p", r.attPeriodId()).param("r", r.attResultId())
                .param("v", r.resultVersion()).param("scope", r.scope()).param("kind", r.kind())
                .param("emp", r.employmentId()).param("le", r.legalEntityId()).param("pg", r.payGroupId())
                .param("ps", r.periodStart()).param("pe", r.periodEnd()).param("sum", r.checksum())
                .param("ev", eventId)
                .update();
    }

    /** The period was reopened: its current versions are withdrawn and no longer used. */
    public int withdrawAttResults(UUID attPeriodId) {
        return db.jdbc().sql("""
                        update pay.ext_att_result
                           set result_status = 'WITHDRAWN', att_period_status = 'OPEN', is_current = false,
                               synced_at = now()
                         where tenant_id = :t and att_period_id = :p and is_current
                           and result_status = 'PUBLISHED'""")
                .param("t", tenant()).param("p", attPeriodId).update();
    }

    public int lockAttResult(UUID attResultId) {
        return db.jdbc().sql("""
                        update pay.ext_att_result
                           set result_status = 'LOCKED', att_period_status = 'LOCKED', locked_at = now(),
                               synced_at = now()
                         where tenant_id = :t and att_result_id = :r""")
                .param("t", tenant()).param("r", attResultId).update();
    }

    /**
     * The current results that cover an employment in a pay group period: its own EMPLOYMENT-scope result (early
     * close) first, else the PERIOD result.
     */
    public List<AttResult> currentAttResults(UUID payGroupId, LocalDate periodStart, UUID employmentId) {
        return db.jdbc().sql("""
                        select att_period_id, att_result_id, result_version, result_scope, result_kind,
                               employment_id, legal_entity_id, pay_group_id, period_start, period_end,
                               result_checksum, result_status, att_period_status, is_current
                          from pay.ext_att_result
                         where tenant_id = :t and pay_group_id = :pg and period_start = :ps and is_current
                           and result_status <> 'WITHDRAWN'
                           and (employment_id is null or employment_id = :emp)
                         order by (employment_id is null), result_version desc""")
                .param("t", tenant()).param("pg", payGroupId).param("ps", periodStart).param("emp", employmentId)
                .query((rs, n) -> new AttResult(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getInt(3), rs.getString(4), rs.getString(5), rs.getObject(6, UUID.class),
                        rs.getObject(7, UUID.class), rs.getObject(8, UUID.class), rs.getObject(9, LocalDate.class),
                        rs.getObject(10, LocalDate.class), rs.getString(11), rs.getString(12), rs.getString(13),
                        rs.getBoolean(14)))
                .list();
    }
}
