package vn.yourhrm.people.internal.application.mss;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.ApprovalDelegations;
import vn.yourhrm.people.api.ApprovalDelegations.Create;
import vn.yourhrm.people.api.ApprovalDelegations.Delegation;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.assignment.AssignmentService;
import vn.yourhrm.people.internal.application.assignment.AssignmentService.Attributes;
import vn.yourhrm.people.internal.application.assignment.AssignmentService.ChangeRequest;
import vn.yourhrm.people.internal.application.assignment.AssignmentService.ChangeResult;
import vn.yourhrm.people.internal.application.family.SelfServiceScope;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.people.internal.infra.assignment.AssignmentRow;
import vn.yourhrm.people.internal.infra.assignment.AssignmentStore;
import vn.yourhrm.people.internal.infra.assignment.PeopleReportingLines;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Dev1 ppl-p2, BR-PPL-121 / 122: manager self-service. The manager is the caller's own employment(s) (ESS SELF link,
 * never a request parameter); the team is their direct or all reports through the reporting line on the date. A
 * manager may start a transfer, promotion, job-title or line-manager change for one of their reports: it goes through
 * the reason's normal approval (Core workflow) and decision, like an HR request. Approvals themselves are in Core's
 * inbox. BR-PPL-122: the manager delegates their approvals for a period ({@link ApprovalDelegations}).
 */
@Service
public class MssService {

    /** Reasons a manager may initiate (others stay HR-only). */
    public static final Set<String> MANAGER_REASONS =
            Set.of("TRANSFER", "PROMOTION", "JOB_TITLE_CHANGE", "MANAGER_CHANGE");

    public record Member(UUID employmentId, String employeeNo, String fullName, UUID orgUnitId, UUID positionId,
            UUID jobTitleId, UUID managerEmploymentId, boolean direct, String status, LocalDate hireDate) {
    }

    public record Team(List<UUID> managerEmploymentIds, LocalDate asOf, List<Member> members) {
    }

    /** Only the attributes that change; the others carry over from the report's current assignment. */
    public record Change(String reasonCode, LocalDate effectiveDate, UUID orgUnitId, UUID positionId,
            UUID jobTitleId, UUID gradeId, UUID managerEmploymentId, UUID locationId, String comment) {
    }

    private final HrDb db;
    private final SelfServiceScope self;
    private final PeopleReportingLines lines;
    private final AssignmentStore assignments;
    private final AssignmentService service;
    private final ApprovalDelegations delegations;
    private final BusinessClock clock;

    public MssService(HrDb db, SelfServiceScope self, PeopleReportingLines lines, AssignmentStore assignments,
            AssignmentService service, ObjectProvider<ApprovalDelegations> delegations, BusinessClock clock) {
        this.db = db;
        this.self = self;
        this.lines = lines;
        this.assignments = assignments;
        this.service = service;
        this.delegations = delegations.getIfAvailable(() -> ApprovalDelegations.NONE);
        this.clock = clock;
    }

    private List<UUID> me() {
        return self.require(PeoplePermissions.ESS_VIEW).employmentIds();
    }

    /** {@code all=false}: direct reports only. Also the org chart: each member names its manager. */
    @HrTransactional(readOnly = true)
    public Team team(boolean all, LocalDate asOf) {
        LocalDate d = asOf == null ? clock.today() : asOf;
        UUID tenant = TenantContext.current().tenantId();
        List<UUID> managers = me();
        Set<UUID> direct = new LinkedHashSet<>();
        Set<UUID> ids = new LinkedHashSet<>();
        for (UUID m : managers) {
            direct.addAll(lines.directReports(tenant, m, d));
            ids.addAll(all ? lines.allReports(tenant, m, d) : lines.directReports(tenant, m, d));
        }
        ids.removeAll(managers);
        if (ids.isEmpty()) {
            return new Team(managers, d, List.of());
        }
        List<Member> members = db.jdbc().sql("""
                        select e.id, e.employee_no, p.full_name, a.org_unit_id, a.position_id, a.job_title_id,
                               a.manager_employment_id, e.status, e.hire_date
                          from hr.employment e
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                          left join hr.assignment a on a.tenant_id = e.tenant_id and a.employment_id = e.id
                               and a.assignment_type = 'PRIMARY' and a.superseded_at is null
                               and a.valid_during @> cast(:d as date)
                         where e.tenant_id = :t and e.id in (:ids)
                         order by p.full_name, e.employee_no""")
                .param("t", tenant).param("d", d).param("ids", List.copyOf(ids))
                .query((rs, n) -> new Member(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class),
                        rs.getObject(7, UUID.class), direct.contains(rs.getObject(1, UUID.class)), rs.getString(8),
                        rs.getObject(9, LocalDate.class)))
                .list();
        return new Team(managers, d, members);
    }

    /** A job change of one of the caller's reports, sent for approval. */
    @HrTransactional
    public ChangeResult initiate(UUID employmentId, Change c) {
        if (c.reasonCode() == null || !MANAGER_REASONS.contains(c.reasonCode())) {
            throw ApiException.unprocessable("reason-not-for-managers", "A manager may initiate " + MANAGER_REASONS);
        }
        if (c.effectiveDate() == null) {
            throw ApiException.unprocessable("invalid-change", "effectiveDate is required");
        }
        UUID tenant = TenantContext.current().tenantId();
        LocalDate today = clock.today();
        boolean mine = false;
        for (UUID m : me()) {
            mine |= lines.allReports(tenant, m, today).contains(employmentId);
        }
        if (!mine) {
            throw ApiException.notFound("Employment", employmentId);
        }
        AssignmentRow p = assignments.primaryOn(employmentId, c.effectiveDate()).orElseThrow(() ->
                ApiException.unprocessable("no-assignment-at-date", "No primary assignment on " + c.effectiveDate()));
        UUID position = c.positionId() != null ? c.positionId() : p.positionId();
        UUID manager = c.managerEmploymentId() != null ? c.managerEmploymentId()
                : c.positionId() != null && !c.positionId().equals(p.positionId()) ? null : p.managerEmploymentId();
        Attributes a = new Attributes(c.orgUnitId() != null ? c.orgUnitId() : p.orgUnitId(), position,
                c.jobTitleId() != null ? c.jobTitleId() : p.jobTitleId(),
                c.gradeId() != null ? c.gradeId() : p.gradeId(), manager,
                c.locationId() != null ? c.locationId() : p.locationId(), p.costCentreId(), p.costSplit(),
                p.fte() == null ? BigDecimal.ONE : p.fte());
        return service.requestChangeAsManager(employmentId, new ChangeRequest(c.reasonCode(), c.effectiveDate(), null,
                a, null, null, null, null, null, c.comment()));
    }

    // ------------------------------------------------------------------------------------------------ BR-PPL-122

    public boolean delegationAvailable() {
        return delegations.available();
    }

    public List<Delegation> delegations() {
        return delegations.available() ? new ArrayList<>(delegations.mine()) : List.of();
    }

    public Delegation delegate(Create c) {
        requireDelegation();
        UUID user = TenantContext.current().userAccountId();
        if (c.delegateUserId() == null || c.delegateUserId().equals(user)) {
            throw ApiException.unprocessable("invalid-delegate", "Choose another user to delegate to");
        }
        if (c.validFrom() == null || c.validTo() == null || !c.validTo().isAfter(c.validFrom())
                || c.validFrom().isBefore(clock.today())) {
            throw ApiException.unprocessable("invalid-delegation-period",
                    "The period starts today or later and ends after it starts (end exclusive)");
        }
        if (c.reason() == null || c.reason().isBlank()) {
            throw ApiException.unprocessable("invalid-delegation", "A reason is required");
        }
        return delegations.create(new Create(c.delegateUserId(),
                c.processTypeCodes() == null ? Set.of() : Set.copyOf(c.processTypeCodes()), c.includePending(),
                c.validFrom(), c.validTo(), c.reason().strip()));
    }

    public void revoke(UUID delegationId) {
        requireDelegation();
        if (delegations.mine().stream().noneMatch(d -> d.id().equals(delegationId))) {
            throw ApiException.notFound("Delegation", delegationId);
        }
        delegations.revoke(delegationId);
    }

    private void requireDelegation() {
        if (!delegations.available()) {
            throw ApiException.unprocessable("delegation-unavailable",
                    "Approval delegation is not available yet (Core workflow delegation)");
        }
    }
}
