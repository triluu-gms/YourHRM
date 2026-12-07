package vn.yourhrm.people.internal.application;

import java.util.Map;
import java.util.UUID;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Who an approval request is about, for its summary (FE-BUG-009, US-CORE-059: the approver must see whose bank
 * account, dependant or hire it is). Adds {@code employeeNo} and {@code employeeName} (P1 display data, never a P3
 * value) to the summary map, the same keys the assignment requests already carry.
 */
public final class ApprovalSubjects {

    public static final String EMPLOYEE_NO = "employeeNo";
    public static final String EMPLOYEE_NAME = "employeeName";

    private ApprovalSubjects() {
    }

    /** The employee number and name of an employment. */
    public static void ofEmployment(HrDb db, Map<String, Object> summary, UUID employmentId) {
        db.jdbc().sql("""
                        select e.employee_no, p.full_name from hr.employment e
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                         where e.tenant_id = :t and e.id = :id""")
                .param("t", tenant()).param("id", employmentId)
                .query((rs, n) -> put(summary, rs.getString(1), rs.getString(2))).optional();
    }

    /**
     * The name of a person with the employee number of their most relevant employment (active first, latest hire):
     * person-level requests such as a salary bank account.
     */
    public static void ofPerson(HrDb db, Map<String, Object> summary, UUID personId) {
        db.jdbc().sql("""
                        select (select e.employee_no from hr.employment e
                                 where e.tenant_id = p.tenant_id and e.person_id = p.id
                                 order by (e.status in ('PRE_HIRE','ACTIVE','SUSPENDED')) desc, e.hire_date desc
                                 limit 1), p.full_name
                          from hr.person p where p.tenant_id = :t and p.id = :p""")
                .param("t", tenant()).param("p", personId)
                .query((rs, n) -> put(summary, rs.getString(1), rs.getString(2))).optional();
    }

    private static boolean put(Map<String, Object> summary, String employeeNo, String fullName) {
        if (employeeNo != null) {
            summary.put(EMPLOYEE_NO, employeeNo);
        }
        if (fullName != null) {
            summary.put(EMPLOYEE_NAME, fullName);
        }
        return true;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
