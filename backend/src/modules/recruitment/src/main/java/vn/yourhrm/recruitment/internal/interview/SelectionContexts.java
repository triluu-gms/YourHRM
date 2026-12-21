package vn.yourhrm.recruitment.internal.interview;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The application an interview, assessment or offer belongs to, with what the selection slice needs from the rows of
 * the other slices (candidate, opening, requisition: read only). Access follows the requisition's org unit
 * (BR-REC-011/032): outside the caller's scope the application looks unknown (404), never forbidden.
 */
@Component
public class SelectionContexts {

    /**
     * @param workLocationId the opening's work location, else the requisition's
     * @param jobLevelCode   the opening's job level (probation category, C-04)
     */
    public record SelectionContext(UUID applicationId, String applicationStatus, UUID candidateId, String candidateName,
            LocalDate candidateBirthDate, String nationalityCode, UUID openingId, String openingTitle,
            String jobLevelCode, UUID requisitionId, String requisitionCode, String requisitionStatus,
            String classification, UUID legalEntityId, UUID orgUnitId, UUID positionId, UUID jobTitleId, UUID gradeId,
            UUID workLocationId, String contractTypeCode, int vacancies, int filledCount, int reservedCount) {

        public AuthorizationTarget target() {
            return new AuthorizationTarget.OrgUnit(orgUnitId);
        }
    }

    private final RecDb db;
    private final AuthorizationService authz;

    public SelectionContexts(RecDb db, AuthorizationService authz) {
        this.db = db;
        this.authz = authz;
    }

    public static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    /** The application, unscoped (jobs, workflow callbacks, panelists' own views). Runs in the caller's transaction. */
    public Optional<SelectionContext> find(UUID applicationId) {
        return db.jdbc().sql("""
                        select a.id, a.status, a.candidate_id, c.full_name, c.birth_date, c.nationality_code,
                               o.id, o.title_vi, o.job_level_code, r.id, r.code, r.status, r.classification,
                               r.legal_entity_id, r.org_unit_id, r.position_id, r.job_title_id, r.grade_id,
                               coalesce(o.work_location_id, r.work_location_id), r.contract_type_code,
                               r.vacancies, r.filled_count, r.reserved_count
                          from rec.application a
                          join rec.candidate c on c.tenant_id = a.tenant_id and c.id = a.candidate_id
                          join rec.job_opening o on o.tenant_id = a.tenant_id and o.id = a.job_opening_id
                          join rec.requisition r on r.tenant_id = o.tenant_id and r.id = o.requisition_id
                         where a.tenant_id = :t and a.id = :id""")
                .param("t", tenant()).param("id", applicationId)
                .query((rs, n) -> new SelectionContext(rs.getObject(1, UUID.class), rs.getString(2),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getObject(5, LocalDate.class),
                        rs.getString(6), rs.getObject(7, UUID.class), rs.getString(8), rs.getString(9),
                        rs.getObject(10, UUID.class), rs.getString(11), rs.getString(12), rs.getString(13),
                        rs.getObject(14, UUID.class), rs.getObject(15, UUID.class), rs.getObject(16, UUID.class),
                        rs.getObject(17, UUID.class), rs.getObject(18, UUID.class), rs.getObject(19, UUID.class),
                        rs.getString(20), rs.getInt(21), rs.getInt(22), rs.getInt(23)))
                .optional();
    }

    /** The application when {@code permission} covers its requisition's org unit; else 404. */
    public SelectionContext require(UUID applicationId, String permission) {
        return find(applicationId).filter(c -> can(permission, c))
                .orElseThrow(() -> ApiException.notFound("application", applicationId));
    }

    public boolean can(String permission, SelectionContext c) {
        return authz.can(permission, c.target());
    }

    /** The current user (null for jobs). */
    public static UUID currentUser() {
        return TenantContext.current().userAccountId();
    }
}
