package vn.yourhrm.attendance.internal.infra.schedule;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * SQL of the People projections of Q12 (decision-log §16): {@code att.ext_hr_person} (nationality, ATT-005) and
 * {@code att.ext_hr_contract_suspension} (suspended days, ATT-039). Every method runs inside the caller's T&amp;A
 * transaction.
 */
@Component
public class PeopleStatusStore {

    /** A suspension; {@code until} inclusive, null = open-ended. */
    public record Suspension(UUID suspensionId, UUID employmentId, LocalDate from, LocalDate until, String status,
            LocalDate returnDate) {

        public boolean covers(LocalDate d) {
            return !d.isBefore(from) && (until == null || !d.isAfter(until));
        }
    }

    /** The stored nationality of a person; {@code nationalityCode} null = known to be unrecorded / cleared. */
    public record Nationality(UUID personId, String nationalityCode, String source) {
    }

    private final AttDb db;

    public PeopleStatusStore(AttDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    // ------------------------------------------------------------------------------------------------ nationality

    public Optional<Nationality> nationality(UUID personId) {
        return db.jdbc().sql("""
                        select person_id, nationality_code, source from att.ext_hr_person
                         where tenant_id = :t and person_id = :p""")
                .param("t", tenant()).param("p", personId)
                .query((rs, n) -> new Nationality(rs.getObject(1, UUID.class), trim(rs.getString(2)),
                        rs.getString(3)))
                .optional();
    }

    /** The nationality of the employment's person (null when the person or the nationality is not known). */
    public String nationalityOfEmployment(UUID employmentId) {
        return db.jdbc().sql("""
                        select p.nationality_code from att.ext_hr_employment e
                          join att.ext_hr_person p on p.tenant_id = e.tenant_id and p.person_id = e.person_id
                         where e.tenant_id = :t and e.employment_id = :e""")
                .param("t", tenant()).param("e", employmentId).query(String.class).optional()
                .map(PeopleStatusStore::trim).orElse(null);
    }

    /** Writes the nationality; returns whether the stored value changed (a new row counts as a change). */
    public boolean upsertNationality(UUID personId, String nationalityCode, String source) {
        Optional<Nationality> before = nationality(personId);
        db.jdbc().sql("""
                        insert into att.ext_hr_person (tenant_id, person_id, nationality_code, source)
                        values (:t, :p, :n, :s)
                        on conflict (tenant_id, person_id) do update
                           set nationality_code = excluded.nationality_code, source = excluded.source,
                               synced_at = now(), updated_at = now()""")
                .param("t", tenant()).param("p", personId).param("n", nationalityCode).param("s", source).update();
        return before.isEmpty() || !java.util.Objects.equals(before.get().nationalityCode(), nationalityCode);
    }

    /** Employments of the person known to T&amp;A (not cancelled). */
    public List<EmploymentPerson> employmentsOfPerson(UUID personId) {
        return db.jdbc().sql("""
                        select employment_id, person_id, hire_date, termination_date from att.ext_hr_employment
                         where tenant_id = :t and person_id = :p and status <> 'CANCELLED'
                         order by hire_date, employment_id""")
                .param("t", tenant()).param("p", personId)
                .query((rs, n) -> new EmploymentPerson(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, LocalDate.class), rs.getObject(4, LocalDate.class)))
                .list();
    }

    /** Employments with their person and hire date, for the backfill (all, or only persons without a row). */
    public record EmploymentPerson(UUID employmentId, UUID personId, LocalDate hireDate, LocalDate terminationDate) {
    }

    public List<EmploymentPerson> employmentsForBackfill(boolean onlyMissing) {
        return db.jdbc().sql("""
                        select e.employment_id, e.person_id, e.hire_date, e.termination_date
                          from att.ext_hr_employment e
                         where e.tenant_id = :t and e.status <> 'CANCELLED'
                           and (not :only or not exists (select 1 from att.ext_hr_person p
                                                          where p.tenant_id = e.tenant_id
                                                            and p.person_id = e.person_id))
                         order by e.person_id, e.hire_date desc""")
                .param("t", tenant()).param("only", onlyMissing)
                .query((rs, n) -> new EmploymentPerson(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, LocalDate.class), rs.getObject(4, LocalDate.class)))
                .list();
    }

    // ------------------------------------------------------------------------------------------------ suspensions

    public Optional<Suspension> suspension(UUID suspensionId) {
        return db.jdbc().sql(SELECT_SUSPENSION + " where tenant_id = :t and suspension_id = :id")
                .param("t", tenant()).param("id", suspensionId).query((rs, n) -> new Suspension(
                        rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getObject(3, LocalDate.class),
                        rs.getObject(4, LocalDate.class), rs.getString(5), rs.getObject(6, LocalDate.class)))
                .optional();
    }

    /** Suspensions of the employment overlapping {@code [from, to]} (inclusive), ordered by start. */
    public List<Suspension> suspensions(UUID employmentId, LocalDate from, LocalDate to) {
        return db.jdbc().sql(SELECT_SUSPENSION + """
                         where tenant_id = :t and employment_id = :e
                           and suspended_period && daterange(:f, :to, '[]')
                         order by suspended_from""")
                .param("t", tenant()).param("e", employmentId).param("f", from).param("to", to)
                .query((rs, n) -> new Suspension(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, LocalDate.class), rs.getObject(4, LocalDate.class), rs.getString(5),
                        rs.getObject(6, LocalDate.class)))
                .list();
    }

    public void upsertSuspension(Suspension s, UUID personId, String reasonCode) {
        db.jdbc().sql("""
                        insert into att.ext_hr_contract_suspension (tenant_id, suspension_id, employment_id, person_id,
                               suspended_from, suspended_until, status, reason_code, return_date)
                        values (:t, :id, :e, :p, :f, :u, :st, :r, :ret)
                        on conflict (tenant_id, suspension_id) do update
                           set employment_id = excluded.employment_id, person_id = excluded.person_id,
                               suspended_from = excluded.suspended_from, suspended_until = excluded.suspended_until,
                               status = excluded.status, reason_code = excluded.reason_code,
                               return_date = excluded.return_date, synced_at = now(), updated_at = now()""")
                .param("t", tenant()).param("id", s.suspensionId()).param("e", s.employmentId()).param("p", personId)
                .param("f", s.from()).param("u", s.until()).param("st", s.status()).param("r", reasonCode)
                .param("ret", s.returnDate()).update();
    }

    private static final String SELECT_SUSPENSION = """
            select suspension_id, employment_id, suspended_from, suspended_until, status, return_date
              from att.ext_hr_contract_suspension
            """;

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }
}
