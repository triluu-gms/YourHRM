package vn.yourhrm.people.internal.application.expense;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** Shared lookups and helpers of the expense stream. */
@Component
class ExpenseSupport {

    /** What an expense needs to know about the employee on a date (primary assignment). */
    record Employee(UUID employmentId, UUID personId, UUID legalEntityId, UUID orgUnitId, UUID locationId,
            UUID gradeId, UUID costCentreId, String status) {
    }

    private final HrDb db;

    ExpenseSupport(HrDb db) {
        this.db = db;
    }

    Employee employee(UUID employmentId, LocalDate asOf) {
        return db.jdbc().sql("select e.id, e.person_id, e.legal_entity_id, pa.org_unit_id, pa.location_id, "
                        + "a.grade_id, a.cost_centre_id, e.status from " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + " "
                        + """
                         left join lateral (select x.grade_id, x.cost_centre_id from hr.assignment x
                                where x.tenant_id = e.tenant_id and x.employment_id = e.id
                                  and x.assignment_type = 'PRIMARY' and x.superseded_at is null
                                order by (x.valid_during @> cast(:asOf as date)) desc, x.valid_from desc
                                limit 1) a on true
                         where e.tenant_id = :t and e.id = :e""")
                .param("t", tenant()).param("e", employmentId).param("asOf", asOf)
                .query((rs, n) -> new Employee(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getObject(5, UUID.class),
                        rs.getObject(6, UUID.class), rs.getObject(7, UUID.class), rs.getString(8)))
                .optional().orElseThrow(() -> ApiException.notFound("Employment", employmentId));
    }

    /** Next document number {@code <prefix><yyyy>-<00001>} per tenant. */
    String nextNo(String table, String column, String prefix, LocalDate date) {
        String p = prefix + date.getYear() + "-";
        int next = db.jdbc().sql("select coalesce(max(cast(substring(" + column + " from :len) as int)), 0) + 1 from "
                        + table + " where tenant_id = :t and " + column + " like :p")
                .param("len", p.length() + 1).param("t", tenant()).param("p", p + "%").query(Integer.class).single();
        return p + String.format(Locale.ROOT, "%05d", next);
    }

    static String currency(String c) {
        String cur = c == null ? "VND" : c.toUpperCase(Locale.ROOT);
        if (!cur.matches("^[A-Z]{3}$")) {
            throw ApiException.unprocessable("invalid-currency", "A currency is an ISO 4217 code");
        }
        return cur;
    }

    static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    static String trim(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    static ApiException stale() {
        return ApiException.conflict("stale-version", "The record was changed by someone else; reload it");
    }

    static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static LocalDate date(ResultSet rs, String col) throws SQLException {
        return rs.getObject(col, LocalDate.class);
    }

    static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    static UUID actor() {
        return TenantContext.current().userAccountId();
    }
}
