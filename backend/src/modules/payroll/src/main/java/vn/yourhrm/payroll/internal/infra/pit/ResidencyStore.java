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
 * SQL of the 183-day residency check (US-PAY-077): {@code pay.residency_check} and the employments it covers
 * ({@code pay.employee_pay_profile}). Runs inside the caller's Payroll transaction.
 */
@Component
public class ResidencyStore {

    /** An employment of the legal entity active in the tax year, with People's current residency. */
    public record Subject(UUID employmentId, UUID personId, UUID legalEntityId, String employeeNo, String fullName,
            String peopleResidency) {
    }

    public record Check(UUID id, UUID personId, UUID employmentId, UUID legalEntityId, int taxYear, LocalDate asOf,
            int daysInCalendarYear, LocalDate windowStart, Integer daysInWindow, String computedResidency,
            String computedBasis, String peopleResidency, String status, UUID peopleProposalId, Instant sentAt,
            Instant computedAt, int version) {
    }

    private final PayDb db;

    public ResidencyStore(PayDb db) {
        this.db = db;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }

    /** Employments of the legal entity whose employment overlaps the tax year. */
    public List<Subject> subjects(UUID legalEntityId, int taxYear) {
        return db.jdbc().sql("""
                        select employment_id, person_id, legal_entity_id, employee_no, full_name, tax_residency
                          from pay.employee_pay_profile
                         where tenant_id = :t and legal_entity_id = :le
                           and employment_status not in ('CANCELLED', 'PRE_HIRE')
                           and hire_date <= :ye and (end_date is null or end_date >= :ys)
                         order by employee_no""")
                .param("t", tenant()).param("le", legalEntityId).param("ys", LocalDate.of(taxYear, 1, 1))
                .param("ye", LocalDate.of(taxYear, 12, 31))
                .query((rs, n) -> new Subject(rs.getObject("employment_id", UUID.class),
                        rs.getObject("person_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                        rs.getString("employee_no"), rs.getString("full_name"), rs.getString("tax_residency")))
                .list();
    }

    /** Legal entities with at least one employment profile (the monthly job's scope). */
    public List<UUID> legalEntities() {
        return db.jdbc().sql("""
                        select distinct legal_entity_id from pay.employee_pay_profile where tenant_id = :t""")
                .param("t", tenant()).query(UUID.class).list();
    }

    /** The latest check of the employment for the tax year, locked. */
    public Optional<Check> latest(UUID employmentId, int taxYear) {
        return db.jdbc().sql(SELECT + """
                         where tenant_id = :t and employment_id = :emp and tax_year = :y
                         order by computed_at desc, id desc limit 1 for update""")
                .param("t", tenant()).param("emp", employmentId).param("y", (short) taxYear)
                .query(ResidencyStore::check).optional();
    }

    public Optional<Check> find(UUID id, boolean lock) {
        return db.jdbc().sql(SELECT + " where tenant_id = :t and id = :id" + (lock ? " for update" : ""))
                .param("t", tenant()).param("id", id).query(ResidencyStore::check).optional();
    }

    /** The latest check per employment of the legal entity and tax year. */
    public List<Check> current(UUID legalEntityId, int taxYear) {
        return db.jdbc().sql("""
                        select distinct on (employment_id) * from pay.residency_check
                         where tenant_id = :t and legal_entity_id = :le and tax_year = :y
                         order by employment_id, computed_at desc, id desc""")
                .param("t", tenant()).param("le", legalEntityId).param("y", (short) taxYear)
                .query(ResidencyStore::check).list();
    }

    public UUID insert(Check c) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into pay.residency_check (tenant_id, id, person_id, employment_id, legal_entity_id,
                               tax_year, as_of_date, days_in_calendar_year, window_start, days_in_window,
                               computed_residency, computed_basis, people_residency, recommendation_status,
                               computed_at, created_by, updated_by)
                        values (:t, :id, :p, :emp, :le, :y, :asOf, :days, :ws, :win, :res, :basis, :people, :st,
                                clock_timestamp(), :a, :a)""")
                .param("t", tenant()).param("id", id).param("p", c.personId()).param("emp", c.employmentId())
                .param("le", c.legalEntityId()).param("y", (short) c.taxYear()).param("asOf", c.asOf())
                .param("days", (short) c.daysInCalendarYear()).param("ws", c.windowStart())
                .param("win", c.daysInWindow() == null ? null : c.daysInWindow().shortValue())
                .param("res", c.computedResidency()).param("basis", c.computedBasis())
                .param("people", c.peopleResidency()).param("st", c.status()).param("a", actor())
                .update();
        return id;
    }

    /** Recomputes a row in place (counts, People's status and the status). */
    public void recompute(UUID id, Check c) {
        db.jdbc().sql("""
                        update pay.residency_check
                           set as_of_date = :asOf, days_in_calendar_year = :days, window_start = :ws,
                               days_in_window = :win, computed_residency = :res, computed_basis = :basis,
                               people_residency = :people, recommendation_status = :st,
                               computed_at = clock_timestamp(), updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("asOf", c.asOf()).param("days", (short) c.daysInCalendarYear()).param("ws", c.windowStart())
                .param("win", c.daysInWindow() == null ? null : c.daysInWindow().shortValue())
                .param("res", c.computedResidency()).param("basis", c.computedBasis())
                .param("people", c.peopleResidency()).param("st", c.status()).param("a", actor())
                .param("t", tenant()).param("id", id)
                .update();
    }

    public void markSent(UUID id, UUID proposalId) {
        db.jdbc().sql("""
                        update pay.residency_check
                           set recommendation_status = 'SENT', people_proposal_id = :pp, sent_at = now(),
                               sent_by = :a, updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("pp", proposalId).param("a", actor()).param("t", tenant()).param("id", id).update();
    }

    public void setStatus(UUID id, String status) {
        db.jdbc().sql("""
                        update pay.residency_check
                           set recommendation_status = :st, updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("st", status).param("a", actor()).param("t", tenant()).param("id", id).update();
    }

    private static final String SELECT = "select * from pay.residency_check\n";

    private static Check check(ResultSet rs, int n) throws SQLException {
        int win = rs.getInt("days_in_window");
        Integer window = rs.wasNull() ? null : win;
        return new Check(rs.getObject("id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getInt("tax_year"), rs.getObject("as_of_date", LocalDate.class), rs.getInt("days_in_calendar_year"),
                rs.getObject("window_start", LocalDate.class), window, rs.getString("computed_residency"),
                rs.getString("computed_basis"), rs.getString("people_residency"),
                rs.getString("recommendation_status"), rs.getObject("people_proposal_id", UUID.class),
                instant(rs, "sent_at"), instant(rs, "computed_at"), rs.getInt("version"));
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
