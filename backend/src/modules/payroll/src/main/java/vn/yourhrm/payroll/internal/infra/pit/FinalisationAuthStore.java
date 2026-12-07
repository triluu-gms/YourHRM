package vn.yourhrm.payroll.internal.infra.pit;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the PIT finalisation authorisations (BR-PAY-058, US-PAY-079): {@code pay.pit_finalisation_auth} and the facts
 * of the employments it covers ({@code pay.employee_pay_profile}, People's cached contract and residency). Runs inside
 * the caller's Payroll transaction.
 */
@Component
public class FinalisationAuthStore {

    /**
     * An employment of the legal entity in the tax year with the cached People facts.
     *
     * @param otherEmployerInYear the person had an employment with another legal entity of the tenant in the year
     */
    public record Subject(UUID employmentId, UUID personId, UUID legalEntityId, UUID orgUnitId, String employeeNo,
            String fullName, String status, LocalDate hireDate, LocalDate endDate, String taxResidency,
            String contractTypeCode, LocalDate contractStart, LocalDate contractEnd, boolean otherEmployerInYear) {
    }

    public record Auth(UUID id, UUID employmentId, UUID personId, UUID legalEntityId, int taxYear, boolean eligible,
            String reasons, LocalDate asOf, Instant evaluatedAt, String otherIncomeDeclaration, boolean override,
            String overrideNote, String status, Instant signedAt, String signedVia, String stepUpRef,
            String employeeNo, String fullName, int version) {

        public Auth with(boolean eligible, String reasons, LocalDate asOf, String status) {
            return new Auth(id, employmentId, personId, legalEntityId, taxYear, eligible, reasons, asOf, evaluatedAt,
                    otherIncomeDeclaration, override, overrideNote, status, signedAt, signedVia, stepUpRef, employeeNo,
                    fullName, version);
        }
    }

    private final PayDb db;

    public FinalisationAuthStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    private static final String SUBJECT = """
            select p.employment_id, p.person_id, p.legal_entity_id, p.org_unit_id, p.employee_no, p.full_name,
                   p.employment_status, p.hire_date, p.end_date, p.tax_residency, p.contract_type_code,
                   p.contract_start_date, p.contract_end_date,
                   exists (select 1 from pay.employee_pay_profile o
                            where o.tenant_id = p.tenant_id and o.person_id = p.person_id
                              and o.legal_entity_id <> p.legal_entity_id
                              and o.employment_status not in ('CANCELLED', 'PRE_HIRE')
                              and o.hire_date <= :ye and (o.end_date is null or o.end_date >= :ys)) as other_le
              from pay.employee_pay_profile p
            """;

    /** Employments of the legal entity whose employment overlaps the tax year. */
    public List<Subject> subjects(UUID legalEntityId, int taxYear) {
        return db.jdbc().sql(SUBJECT + """
                         where p.tenant_id = :t and p.legal_entity_id = :le
                           and p.employment_status not in ('CANCELLED', 'PRE_HIRE')
                           and p.hire_date <= :ye and (p.end_date is null or p.end_date >= :ys)
                         order by p.employee_no""")
                .param("t", tenant()).param("le", legalEntityId).param("ys", LocalDate.of(taxYear, 1, 1))
                .param("ye", LocalDate.of(taxYear, 12, 31))
                .query(FinalisationAuthStore::subject).list();
    }

    public Optional<Subject> subject(UUID employmentId, int taxYear) {
        return db.jdbc().sql(SUBJECT + " where p.tenant_id = :t and p.employment_id = :emp")
                .param("t", tenant()).param("emp", employmentId).param("ys", LocalDate.of(taxYear, 1, 1))
                .param("ye", LocalDate.of(taxYear, 12, 31))
                .query(FinalisationAuthStore::subject).optional();
    }

    /** True when a 05/QTT-TNCN of the legal entity and year is approved or later: authorisations are then frozen. */
    public boolean frozen(UUID legalEntityId, int taxYear) {
        return db.jdbc().sql("""
                        select exists (select 1 from pay.pit_finalisation
                                        where tenant_id = :t and legal_entity_id = :le and tax_year = :y
                                          and status in ('APPROVED', 'EXPORTED', 'SUBMITTED'))""")
                .param("t", tenant()).param("le", legalEntityId).param("y", (short) taxYear)
                .query(Boolean.class).single();
    }

    public Optional<Auth> find(UUID id, boolean lock) {
        return db.jdbc().sql(SELECT + " where a.tenant_id = :t and a.id = :id" + (lock ? " for update of a" : ""))
                .param("t", tenant()).param("id", id).query(FinalisationAuthStore::auth).optional();
    }

    public Optional<Auth> find(UUID employmentId, int taxYear, boolean lock) {
        return db.jdbc().sql(SELECT + " where a.tenant_id = :t and a.employment_id = :emp and a.tax_year = :y"
                        + (lock ? " for update of a" : ""))
                .param("t", tenant()).param("emp", employmentId).param("y", (short) taxYear)
                .query(FinalisationAuthStore::auth).optional();
    }

    /** The authorisations of the legal entity and year, optionally of one status, by employee number. */
    public List<Auth> list(UUID legalEntityId, int taxYear, String status) {
        return db.jdbc().sql(SELECT + """
                         where a.tenant_id = :t and a.legal_entity_id = :le and a.tax_year = :y
                           and (cast(:st as text) is null or a.status = :st)
                         order by p.employee_no, a.id""")
                .param("t", tenant()).param("le", legalEntityId).param("y", (short) taxYear).param("st", status)
                .query(FinalisationAuthStore::auth).list();
    }

    public UUID insert(Subject s, int taxYear, boolean eligible, String reasons, LocalDate asOf, String status) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.pit_finalisation_auth (tenant_id, id, employment_id, person_id, legal_entity_id,
                               tax_year, is_eligible, ineligibility_reason, as_of_date, evaluated_at, status,
                               created_by, updated_by)
                        values (:t, :id, :emp, :p, :le, :y, :ok, :why, :asOf, clock_timestamp(), :st, :a, :a)""")
                .param("t", tenant()).param("id", id).param("emp", s.employmentId()).param("p", s.personId())
                .param("le", s.legalEntityId()).param("y", (short) taxYear).param("ok", eligible).param("why", reasons)
                .param("asOf", asOf).param("st", status).param("a", actor())
                .update();
        return id;
    }

    /** Writes every mutable column of the row from {@code a} (the signature columns as given). */
    public void update(Auth a) {
        db.jdbc().sql("""
                        update pay.pit_finalisation_auth
                           set is_eligible = :ok, ineligibility_reason = :why, as_of_date = :asOf,
                               evaluated_at = clock_timestamp(), other_income_declaration = :decl,
                               eligibility_override = :ovr, override_note = :note,
                               override_by = case when :ovr and not eligibility_override then :a
                                                  when :ovr then override_by end,
                               status = :st, signed_at = :signed, signed_via = :via, step_up_ref = :step,
                               updated_at = now(), updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("ok", a.eligible()).param("why", a.reasons()).param("asOf", a.asOf())
                .param("decl", a.otherIncomeDeclaration()).param("ovr", a.override()).param("note", a.overrideNote())
                .param("st", a.status())
                .param("signed", a.signedAt() == null ? null : OffsetDateTime.ofInstant(a.signedAt(),
                        java.time.ZoneOffset.UTC))
                .param("via", a.signedVia()).param("step", a.stepUpRef()).param("a", actor())
                .param("t", tenant()).param("id", a.id())
                .update();
    }

    private static final String SELECT = """
            select a.*, p.employee_no, p.full_name
              from pay.pit_finalisation_auth a
              left join pay.employee_pay_profile p on p.tenant_id = a.tenant_id and p.employment_id = a.employment_id
            """;

    private static Subject subject(ResultSet rs, int n) throws SQLException {
        return new Subject(rs.getObject("employment_id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("org_unit_id", UUID.class),
                rs.getString("employee_no"), rs.getString("full_name"), rs.getString("employment_status"),
                rs.getObject("hire_date", LocalDate.class), rs.getObject("end_date", LocalDate.class),
                rs.getString("tax_residency"), rs.getString("contract_type_code"),
                rs.getObject("contract_start_date", LocalDate.class), rs.getObject("contract_end_date", LocalDate.class),
                rs.getBoolean("other_le"));
    }

    private static Auth auth(ResultSet rs, int n) throws SQLException {
        return new Auth(rs.getObject("id", UUID.class), rs.getObject("employment_id", UUID.class),
                rs.getObject("person_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getInt("tax_year"), rs.getBoolean("is_eligible"), rs.getString("ineligibility_reason"),
                rs.getObject("as_of_date", LocalDate.class), instant(rs, "evaluated_at"),
                rs.getString("other_income_declaration"), rs.getBoolean("eligibility_override"),
                rs.getString("override_note"), rs.getString("status"), instant(rs, "signed_at"),
                rs.getString("signed_via"), rs.getString("step_up_ref"), rs.getString("employee_no"),
                rs.getString("full_name"), rs.getInt("version"));
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
