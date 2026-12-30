package vn.yourhrm.core.internal.application;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.internal.application.RoleAssignmentService.AssignmentView;
import vn.yourhrm.core.internal.application.RoleAssignmentService.GrantCommand;
import vn.yourhrm.core.internal.domain.authz.ScopeRule;
import vn.yourhrm.core.internal.infra.ScopeRuleJson;
import vn.yourhrm.core.internal.application.RoleAssignmentService.Validated;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.auth.api.ScopeType;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * Time-bound grants of privileged roles with approval (BR-CORE-036). A grant request keeps the full grant (role,
 * scope, period, reason); it is approved through the workflow engine (process type {@code core.ROLE_GRANT}, tenant
 * owners approve; a Tenant Owner requester self-approves in the engine, CORE-P2-01/02) and becomes a
 * {@code core.role_assignment} when the workflow is APPROVED. SoD BLOCK rules are checked at request and again at
 * approval (BR-CORE-037). The end of a time-bound assignment is handled by {@link RoleGrantExpiryJob}.
 */
@Service
public class RoleGrantService {

    private static final Logger log = LoggerFactory.getLogger(RoleGrantService.class);
    private static final DateTimeFormatter VN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private final JdbcClient jdbc;
    private final RoleAssignmentService assignments;
    private final RoleGrantPolicy policy;
    private final SodService sod;
    private final WorkflowService workflow;
    private final Notifications notifications;
    private final CoreJson json;
    private final BusinessClock clock;

    public RoleGrantService(JdbcClient jdbc, RoleAssignmentService assignments, RoleGrantPolicy policy, SodService sod,
            WorkflowService workflow, Notifications notifications, CoreJson json, BusinessClock clock) {
        this.jdbc = jdbc;
        this.assignments = assignments;
        this.policy = policy;
        this.sod = sod;
        this.workflow = workflow;
        this.notifications = notifications;
        this.json = json;
        this.clock = clock;
    }

    public record RequestView(UUID id, UUID userId, String userLogin, UUID roleId, String roleCode, String roleName,
            ScopeType scopeType, Set<UUID> scopeIds, boolean includeSubtree, LocalDate validFrom, LocalDate validTo,
            String reason, String status, UUID workflowInstanceId, UUID assignmentId, Object sodWarnings,
            UUID requestedBy, Instant createdAt, Instant decidedAt, String decisionNote, ScopeRule scopeRule) {
    }

    /** What a grant attempt produced: an assignment at once, or a request waiting for approval. */
    public record GrantOutcome(AssignmentView assignment, RequestView request) {
    }

    /**
     * Grants at once, or, for a privileged role while approval is on, files a grant request (reason required) and
     * starts its approval.
     */
    @Transactional
    public GrantOutcome grantOrRequest(UUID userId, GrantCommand cmd, String reason) {
        UUID tenant = tenant();
        Validated v = assignments.validate(tenant, userId, cmd);
        if (!policy.requiresApproval(v.role().getId())) {
            return new GrantOutcome(assignments.grant(userId, cmd), null);
        }
        return new GrantOutcome(null, request(tenant, userId, v, reason));
    }

    /** Files a grant request explicitly (also for a non-privileged role, e.g. an auditor's temporary access). */
    @Transactional
    public RequestView submit(UUID userId, GrantCommand cmd, String reason) {
        UUID tenant = tenant();
        return request(tenant, userId, assignments.validate(tenant, userId, cmd), reason);
    }

    private RequestView request(UUID tenant, UUID userId, Validated v, String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required",
                    "A reason is required to request role " + v.role().getCode());
        }
        boolean open = jdbc.sql("""
                        select exists (select 1 from core.role_grant_request where tenant_id = :t and user_id = :u
                                          and role_id = :r and status = 'PENDING')""")
                .param("t", tenant).param("u", userId).param("r", v.role().getId()).query(Boolean.class).single();
        if (open) {
            throw ApiException.conflict("grant-request-pending",
                    "A request for role " + v.role().getCode() + " is already waiting for approval for this user");
        }
        List<SodService.Conflict> warnings = sod.enforceGrant(userId, v.role().getId(), v.validFrom(), v.validTo());
        UUID id = Ids.newId();
        UUID requester = TenantContext.current().userAccountId();
        jdbc.sql("""
                        insert into core.role_grant_request (tenant_id, id, user_id, role_id, scope_type, scope_ids,
                               include_subtree, valid_from, valid_to, reason, status, sod_warnings, requested_by,
                               scope_rule)
                        values (:t, :id, :u, :r, :st, cast(:ids as uuid[]), :sub, :from, :to, :reason, 'PENDING',
                                cast(:warn as jsonb), :by, cast(:rule as jsonb))""")
                .param("t", tenant).param("id", id).param("u", userId).param("r", v.role().getId())
                .param("st", v.scopeType().name()).param("ids", uuidArray(v.scopeIds()))
                .param("sub", v.includeSubtree()).param("from", v.validFrom()).param("to", v.validTo())
                .param("reason", reason.trim()).param("warn", json.write(warnings)).param("by", requester)
                .param("rule", ScopeRuleJson.write(v.rule())).update();

        String login = jdbc.sql("select login from core.user_account where tenant_id = :t and id = :u")
                .param("t", tenant).param("u", userId).query(String.class).single();
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("userLogin", login);
        summary.put("roleCode", v.role().getCode());
        summary.put("roleName", v.role().getNameVi());
        summary.put("scopeType", v.scopeType().name());
        summary.put("validFrom", v.validFrom().toString());
        summary.put("validTo", v.validTo() == null ? "" : v.validTo().toString());
        summary.put("reason", reason.trim());
        summary.put("privilegedPermissions", policy.privilegedPermissions(v.role().getId()));
        if (!warnings.isEmpty()) {
            summary.put("sodWarnings", warnings.stream().map(SodService.Conflict::ruleCode).toList());
        }
        UUID le = v.scopeType() == ScopeType.LEGAL_ENTITY && v.scopeIds().size() == 1 ? v.scopeIds().iterator().next()
                : null;
        WorkflowService.StartResult started = workflow.start(new StartRequest(AccessConfigCatalogues.PROCESS_ROLE_GRANT,
                AccessConfigCatalogues.SUBJECT_ROLE_GRANT, id, 0, id.toString(), null, null, le, null, null, null,
                summary, Map.of("roleCode", v.role().getCode(), "scopeType", v.scopeType().name()), null));
        jdbc.sql("""
                        update core.role_grant_request set workflow_instance_id = :w
                         where tenant_id = :t and id = :id""")
                .param("w", started.instanceId()).param("t", tenant).param("id", id).update();
        if ("APPROVED".equals(started.status())) {
            // CORE-P2-01/02: a Tenant Owner requester approved its step(s) themself (SELF_APPROVE in the trail and
            // WORKFLOW_SELF_APPROVE in the audit, written by the engine). The engine already published
            // WorkflowCompleted inside start(); applyOutcome is idempotent, so this only makes sure the grant is
            // applied before the response even if no listener ran.
            applyOutcome(id, "APPROVED");
        }
        return get(id);
    }

    @Transactional(readOnly = true)
    public List<RequestView> list(UUID userId, String status) {
        return jdbc.sql(SELECT + """
                         where g.tenant_id = :t and (cast(:u as uuid) is null or g.user_id = :u)
                           and (cast(:s as text) is null or g.status = :s)
                         order by g.created_at desc limit 500""")
                .param("t", tenant()).param("u", userId).param("s", status).query(this::map).list();
    }

    @Transactional(readOnly = true)
    public RequestView get(UUID id) {
        return find(id).orElseThrow(() -> ApiException.notFound("Role grant request", id));
    }

    /** The requester (or an admin) withdraws a pending request: its workflow is cancelled. */
    @Transactional
    public RequestView withdraw(UUID id) {
        RequestView r = get(id);
        if (!"PENDING".equals(r.status())) {
            throw ApiException.conflict("not-pending", "Only a pending request can be withdrawn");
        }
        // Close the request first: cancelByOwner publishes CANCELLED synchronously and applyOutcome leaves a request
        // that is no longer PENDING alone.
        jdbc.sql("""
                        update core.role_grant_request set status = 'WITHDRAWN', decided_at = now()
                         where tenant_id = :t and id = :id and status = 'PENDING'""")
                .param("t", tenant()).param("id", id).update();
        if (r.workflowInstanceId() != null) {
            workflow.cancelByOwner(r.workflowInstanceId(), "Withdrawn by " + TenantContext.current().userAccountId());
        }
        return get(id);
    }

    /**
     * Applies the workflow outcome (called by {@link RoleGrantWorkflowListener}). Idempotent: a request that is no
     * longer PENDING is left as it is. APPROVED creates the assignment (SoD re-checked); a grant that can no longer be
     * applied (user gone, BLOCK conflict meanwhile) ends FAILED with the reason.
     */
    @Transactional
    public Map<String, Object> applyOutcome(UUID requestId, String outcome) {
        Optional<RequestView> found = jdbc.sql(SELECT + " where g.tenant_id = :t and g.id = :id for update of g")
                .param("t", tenant()).param("id", requestId).query(this::map).optional();
        if (found.isEmpty() || !"PENDING".equals(found.get().status())) {
            return Map.of("grantRequestStatus", found.map(RequestView::status).orElse("GONE"));
        }
        RequestView r = found.get();
        if (!"APPROVED".equals(outcome)) {
            String status = switch (outcome) {
                case "REJECTED" -> "REJECTED";
                case "WITHDRAWN" -> "WITHDRAWN";
                default -> "CANCELLED";
            };
            jdbc.sql("""
                            update core.role_grant_request set status = :s, decided_at = now()
                             where tenant_id = :t and id = :id""")
                    .param("s", status).param("t", tenant()).param("id", requestId).update();
            notify(AccessConfigCatalogues.EVENT_GRANT_REJECTED, r, r.requestedBy());
            return Map.of("grantRequestStatus", status);
        }
        LocalDate from = r.validFrom().isBefore(clock.today()) ? clock.today() : r.validFrom();
        if (r.validTo() != null && !r.validTo().isAfter(from)) {
            return fail(r, "The requested period ended before the approval");
        }
        GrantCommand cmd = new GrantCommand(r.roleId(), r.scopeType(), r.scopeIds(), r.includeSubtree(), from,
                r.validTo(), r.scopeRule());
        // Pre-check without going through a transactional proxy: an exception thrown by a @Transactional method would
        // mark the approver's whole transaction rollback-only.
        String userStatus = jdbc.sql("select status from core.user_account where tenant_id = :t and id = :u")
                .param("t", tenant()).param("u", r.userId()).query(String.class).optional().orElse("GONE");
        if (!Set.of("ACTIVE", "INVITED").contains(userStatus)) {
            return fail(r, "The user is " + userStatus);
        }
        try {
            assignments.validate(tenant(), r.userId(), cmd);
        } catch (ApiException e) {
            return fail(r, e.getMessage());
        }
        SodService.GrantCheck check = sod.checkGrant(r.userId(), r.roleId(), from, r.validTo());
        if (check.blocked()) {
            return fail(r, "Segregation-of-duties conflict: "
                    + check.blocking().stream().map(SodService.Conflict::ruleCode).toList());
        }
        AssignmentView a = assignments.applyApproved(r.userId(), cmd, requestId);
        jdbc.sql("""
                        update core.role_grant_request set status = 'APPROVED', assignment_id = :a, decided_at = now()
                         where tenant_id = :t and id = :id""")
                .param("a", a.id()).param("t", tenant()).param("id", requestId).update();
        notify(AccessConfigCatalogues.EVENT_GRANT_APPROVED, r, r.userId());
        return Map.of("grantRequestStatus", "APPROVED", "assignmentId", a.id().toString());
    }

    private Map<String, Object> fail(RequestView r, String why) {
        jdbc.sql("""
                        update core.role_grant_request set status = 'FAILED', decided_at = now(), decision_note = :n
                         where tenant_id = :t and id = :id""")
                .param("n", why).param("t", tenant()).param("id", r.id()).update();
        notify(AccessConfigCatalogues.EVENT_GRANT_REJECTED, r, r.requestedBy());
        log.info("Approved role grant request {} could not be applied: {}", r.id(), why);
        return Map.of("grantRequestStatus", "FAILED", "reason", why);
    }

    private void notify(String event, RequestView r, UUID to) {
        if (to == null) {
            return;
        }
        Map<String, Object> payload = Map.of("roleName", r.roleName() == null ? r.roleCode() : r.roleName(),
                "validTo", r.validTo() == null ? "-" : VN_DATE.format(r.validTo()));
        try {
            notifications.send(new SendRequest(event, "core", Recipients.users(to), payload,
                    AccessConfigCatalogues.SUBJECT_ROLE_GRANT, r.id(), "/core/access/grant-requests", null, null));
        } catch (RuntimeException e) {
            log.warn("Notification {} of grant request {} not sent: {}", event, r.id(), e.toString());
        }
    }

    // ------------------------------------------------------------------------------------ helpers

    private Optional<RequestView> find(UUID id) {
        return jdbc.sql(SELECT + " where g.tenant_id = :t and g.id = :id").param("t", tenant()).param("id", id)
                .query(this::map).optional();
    }

    private static final String SELECT = """
            select g.id, g.user_id, u.login, g.role_id, r.code, r.name_vi, g.scope_type, g.scope_ids, g.include_subtree,
                   g.valid_from, g.valid_to, g.reason, g.status, g.workflow_instance_id, g.assignment_id,
                   g.sod_warnings::text, g.requested_by, g.created_at, g.decided_at, g.decision_note,
                   g.scope_rule::text
              from core.role_grant_request g
              join core.user_account u on u.tenant_id = g.tenant_id and u.id = g.user_id
              join core.role r on r.tenant_id = g.tenant_id and r.id = g.role_id
            """;

    private RequestView map(ResultSet rs, int n) throws SQLException {
        UUID[] ids = (UUID[]) rs.getArray(8).getArray();
        java.sql.Date to = rs.getDate(11);
        java.sql.Timestamp decided = rs.getTimestamp(19);
        return new RequestView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6), ScopeType.valueOf(rs.getString(7)),
                new LinkedHashSet<>(Arrays.asList(ids)), rs.getBoolean(9), rs.getDate(10).toLocalDate(),
                to == null ? null : to.toLocalDate(), rs.getString(12), rs.getString(13),
                rs.getObject(14, UUID.class), rs.getObject(15, UUID.class), json.value(rs.getString(16)),
                rs.getObject(17, UUID.class), rs.getTimestamp(18).toInstant(),
                decided == null ? null : decided.toInstant(), rs.getString(20), ScopeRuleJson.read(rs.getString(21)));
    }

    private static String uuidArray(Set<UUID> ids) {
        return "{" + String.join(",", ids.stream().map(UUID::toString).toList()) + "}";
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
