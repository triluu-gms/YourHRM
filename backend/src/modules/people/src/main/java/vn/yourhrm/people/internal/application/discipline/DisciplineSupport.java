package vn.yourhrm.people.internal.application.discipline;

import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.application.ApprovalSubjects;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.PeopleLegalParameters;
import vn.yourhrm.people.internal.domain.discipline.DisciplineRules;
import vn.yourhrm.people.internal.domain.discipline.DisciplineRules.Params;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/** Shared plumbing of the discipline, suspension, liability and reward services (Dev3 ppl-p2). */
@Component
public class DisciplineSupport {

    /** The employment facts the services need. */
    public record Emp(UUID id, UUID personId, UUID legalEntityId, String employeeNo, String status) {
    }

    private final HrDb db;
    private final PeopleLegalParameters legal;
    private final WorkflowService workflow;

    public DisciplineSupport(HrDb db, PeopleLegalParameters legal, WorkflowService workflow) {
        this.db = db;
        this.legal = legal;
        this.workflow = workflow;
    }

    public Emp employment(UUID employmentId) {
        return db.jdbc().sql("""
                        select id, person_id, legal_entity_id, employee_no, status from hr.employment
                         where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", employmentId)
                .query((rs, n) -> new Emp(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5)))
                .optional().orElseThrow(() -> ApiException.notFound("Employment", employmentId));
    }

    /** The discipline legal parameter; 422 {@code legal-parameter-missing} when the pack lacks it. */
    public Params params(UUID legalEntityId, LocalDate on) {
        try {
            return legal.find(DisciplineRules.LEGAL_KEY, new Scope(legalEntityId, null), on)
                    .map(v -> DisciplineRules.parse(v.asMap()))
                    .orElseThrow(() -> new IllegalStateException("not published"));
        } catch (RuntimeException e) {
            throw ApiException.unprocessable("legal-parameter-missing", "Legal parameter "
                    + DisciplineRules.LEGAL_KEY + " is unusable: " + e.getMessage(),
                    Map.of("key", DisciplineRules.LEGAL_KEY));
        }
    }

    /** Optional legal parameter (e.g. the damage deduction cap); empty when not published. */
    public Optional<Object> optionalParam(String key, UUID legalEntityId, LocalDate on) {
        try {
            return legal.find(key, new Scope(legalEntityId, null), on).map(v -> v.value());
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    /** Starts the Core approval of a record about an employee. */
    public void startApproval(String process, String subjectType, UUID subjectId, int version, Emp e,
            Map<String, Object> summary, Map<String, Object> conditions, LocalDate asOf) {
        Optional<UUID[]> org = db.jdbc().sql("select pa.org_unit_id, pa.location_id from"
                        + " " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + " where e.tenant_id = :t and e.id = :e")
                .param("t", tenant()).param("e", e.id()).param("asOf", asOf)
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class)}).optional();
        ApprovalSubjects.ofEmployment(db, summary, e.id());
        workflow.start(new StartRequest(process, subjectType, subjectId, version, process + ":" + subjectId + ":"
                + version, null, e.personId(), e.legalEntityId(), org.map(o -> o[0]).orElse(null),
                org.map(o -> o[1]).orElse(null), null, summary, conditions, Map.of()));
    }

    public static void checkVersion(int actual, Integer expected) {
        if (expected == null || actual != expected) {
            throw ApiException.conflict("stale-version", "The record was changed by someone else; reload it");
        }
    }

    public static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    public static UUID actor() {
        return TenantContext.current().userAccountId();
    }
}
