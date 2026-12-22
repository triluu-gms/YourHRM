package vn.yourhrm.people.internal.application.offboarding;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** Read-only facts of a separation that the offboarding and post-separation streams build on (BR-PPL-062/076). */
@Component
public class LeaverFacts {

    /**
     * @param live APPROVED, SCHEDULED or COMPLETED: the termination stands (offboarding applies)
     */
    public record Leaver(UUID separationId, UUID employmentId, UUID personId, UUID legalEntityId, String employeeNo,
            String fullName, String separationType, String status, LocalDate lastWorkingDate,
            LocalDate terminationDate, LocalDate accessRevocationDate, Boolean rehireEligible, boolean live,
            int separationVersion) {
    }

    private final HrDb db;

    public LeaverFacts(HrDb db) {
        this.db = db;
    }

    public Leaver of(UUID separationId) {
        return db.jdbc().sql("""
                        select s.id, s.employment_id, e.person_id, e.legal_entity_id, e.employee_no, p.full_name,
                               s.separation_type, s.status, s.last_working_date, s.termination_date,
                               s.access_revocation_date, s.is_rehire_eligible, s.version
                          from hr.separation s
                          join hr.employment e on e.tenant_id = s.tenant_id and e.id = s.employment_id
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                         where s.tenant_id = :t and s.id = :id""")
                .param("t", TenantContext.current().tenantId()).param("id", separationId)
                .query((rs, n) -> new Leaver(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getString(8), rs.getObject(9, LocalDate.class),
                        rs.getObject(10, LocalDate.class), rs.getObject(11, LocalDate.class),
                        (Boolean) rs.getObject(12),
                        java.util.List.of("APPROVED", "SCHEDULED", "COMPLETED").contains(rs.getString(8)),
                        rs.getInt(13)))
                .optional().orElseThrow(() -> ApiException.notFound("Separation", separationId));
    }
}
