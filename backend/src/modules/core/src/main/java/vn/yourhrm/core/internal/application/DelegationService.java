package vn.yourhrm.core.internal.application;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.internal.application.WorkflowEngine.ClientInfo;
import vn.yourhrm.core.internal.application.WorkflowEngine.Instance;
import vn.yourhrm.core.internal.application.WorkflowEngine.Task;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.StepAssigned;

/**
 * Approval delegation (BR-CORE-055, table {@code core.approval_delegation}): a user hands their pending and new
 * approval tasks to another user for a period, optionally only for some process types. The delegate acts "on behalf
 * of" the delegator (trail {@code on_behalf_of_user_id}); the delegator keeps the right to act.
 * <ul>
 *   <li>one level only: a delegated task is never delegated again (the engine does not follow the delegate's own
 *       delegation);</li>
 *   <li>the delegate must be an active user other than the delegator, and must satisfy the data-scope rule of each
 *       request (a task whose request the delegate cannot see stays with the delegator);</li>
 *   <li>at most one active delegation of a user per process type and day (overlaps are refused);</li>
 *   <li>{@code includePending}: the delegator's pending tasks move to the delegate when the period starts (now, or by
 *       the scheduled job for a later start);</li>
 *   <li>revoking, or the end of the period, gives the still-pending delegated tasks back to the delegator.</li>
 * </ul>
 * Users manage their own delegations; holders of {@code core.workflow.reassign} (tenant-wide) manage anyone's
 * (source ADMIN). The T&amp;A leave suggestion (source LEAVE_SUGGESTION) waits for the C-15 leave event.
 */
// CORE-INTEGRATE: T&A C-15 - on an approved leave of an approver, suggest a delegation (source LEAVE_SUGGESTION)
@Service
public class DelegationService {

    private final JdbcClient jdbc;
    private final WorkflowEngine engine;
    private final BusinessClock clock;
    private final org.springframework.context.ApplicationEventPublisher events;
    private final ObjectProvider<Notifications> notifications;

    public DelegationService(JdbcClient jdbc, WorkflowEngine engine, BusinessClock clock,
            org.springframework.context.ApplicationEventPublisher events, ObjectProvider<Notifications> notifications) {
        this.notifications = notifications;
        this.jdbc = jdbc;
        this.engine = engine;
        this.clock = clock;
        this.events = events;
    }

    public record DelegationView(UUID id, UUID delegatorUserId, String delegatorName, UUID delegateUserId,
            String delegateName, List<String> processTypeCodes, boolean includePending, LocalDate validFrom,
            LocalDate validTo, String reason, String source, String status, Instant createdAt,
            Instant pendingAppliedAt, boolean current) {
    }

    public record CreateCommand(UUID delegateUserId, List<String> processTypeCodes, boolean includePending,
            LocalDate validFrom, LocalDate validTo, String reason) {
    }

    // ------------------------------------------------------------------------------------ commands

    /** The caller delegates their own approvals. */
    @Transactional
    public DelegationView createMine(CreateCommand c) {
        return create(requireUser(), c, "USER");
    }

    /** An administrator records a delegation for {@code delegator} (e.g. an approver who is suddenly absent). */
    @Transactional
    public DelegationView createFor(UUID delegator, CreateCommand c) {
        return create(delegator, c, "ADMIN");
    }

    private DelegationView create(UUID delegator, CreateCommand c, String source) {
        UUID tenant = TenantContext.current().tenantId();
        LocalDate today = clock.today();
        if (c.delegateUserId() == null || c.validFrom() == null) {
            throw ApiException.unprocessable("invalid-delegation", "delegateUserId and validFrom are required");
        }
        if (c.delegateUserId().equals(delegator)) {
            throw ApiException.unprocessable("invalid-delegate", "You cannot delegate to yourself");
        }
        if (c.validFrom().isBefore(today)) {
            throw ApiException.unprocessable("invalid-period", "A delegation cannot start in the past");
        }
        if (c.validTo() != null && !c.validTo().isAfter(c.validFrom())) {
            throw ApiException.unprocessable("invalid-period", "validTo (exclusive) must be after validFrom");
        }
        if (!engine.activeUser(tenant, c.delegateUserId())) {
            throw ApiException.unprocessable("invalid-delegate", "User " + c.delegateUserId() + " is not an active user");
        }
        List<String> types = c.processTypeCodes() == null || c.processTypeCodes().isEmpty() ? null
                : c.processTypeCodes().stream().distinct().sorted().toList();
        if (types != null) {
            List<String> known = jdbc.sql("select process_type_code from core.process_type where process_type_code in (:p)")
                    .param("p", types).query(String.class).list();
            List<String> unknown = types.stream().filter(t -> !known.contains(t)).toList();
            if (!unknown.isEmpty()) {
                throw ApiException.unprocessable("unknown-process-type", "Unknown process types: " + unknown);
            }
        }
        boolean overlap = jdbc.sql("""
                        select exists (select 1 from core.approval_delegation
                                        where tenant_id = :t and delegator_user_id = :u and status = 'ACTIVE'
                                          and valid_during && daterange(cast(:from as date), cast(:to as date), '[)')
                                          and (process_type_codes is null or cast(:types as text[]) is null
                                               or process_type_codes && cast(:types as text[])))""")
                .param("t", tenant).param("u", delegator).param("from", c.validFrom()).param("to", c.validTo())
                .param("types", types == null ? null : types.toArray(String[]::new)).query(Boolean.class).single();
        if (overlap) {
            throw ApiException.conflict("delegation-overlap",
                    "An active delegation already covers part of this period and these process types");
        }
        UUID id = Ids.newId();
        UUID actor = TenantContext.current().userAccountId();
        jdbc.sql("""
                        insert into core.approval_delegation (tenant_id, id, delegator_user_id, delegate_user_id,
                               process_type_codes, include_pending, valid_from, valid_to, reason, source, status,
                               created_by, updated_by)
                        values (:t, :id, :from_user, :to_user, cast(:types as text[]), :pending, :vf, :vt, :reason,
                                :source, 'ACTIVE', :actor, :actor)""")
                .param("t", tenant).param("id", id).param("from_user", delegator).param("to_user", c.delegateUserId())
                .param("types", types == null ? null : types.toArray(String[]::new))
                .param("pending", c.includePending()).param("vf", c.validFrom()).param("vt", c.validTo())
                .param("reason", blankToNull(c.reason())).param("source", source).param("actor", actor).update();
        if (!c.validFrom().isAfter(today)) {
            applyPending(id);
        }
        return get(id);
    }

    /** Ends a delegation now; its still-pending tasks go back to the delegator. */
    @Transactional
    public DelegationView revoke(UUID id, boolean asAdmin) {
        UUID tenant = TenantContext.current().tenantId();
        DelegationView d = get(id);
        if (!asAdmin && !d.delegatorUserId().equals(requireUser())) {
            throw ApiException.notFound("Delegation", id);
        }
        if (!"ACTIVE".equals(d.status())) {
            throw ApiException.conflict("delegation-not-active", "The delegation is already " + d.status());
        }
        LocalDate today = clock.today();
        // a delegation that has not started yet ends without a period; a running one ends today (exclusive end)
        jdbc.sql("""
                        update core.approval_delegation
                           set status = 'REVOKED', valid_to = case when valid_from >= :today then valid_to
                                                                   else least(coalesce(valid_to, :today), :today) end,
                               updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("today", today).param("a", TenantContext.current().userAccountId()).param("t", tenant)
                .param("id", id).update();
        giveBack(id, "Delegation revoked");
        return get(id);
    }

    /**
     * Scheduled housekeeping (runs with the SLA job): applies delegations whose period started (pending tasks move)
     * and expires ended ones (pending delegated tasks go back). Returns the number of delegations changed.
     */
    @Transactional
    public int housekeeping() {
        UUID tenant = TenantContext.current().tenantId();
        LocalDate today = clock.today();
        List<UUID> starting = jdbc.sql("""
                        select id from core.approval_delegation
                         where tenant_id = :t and status = 'ACTIVE' and include_pending and pending_applied_at is null
                           and valid_during @> cast(:d as date)""")
                .param("t", tenant).param("d", today).query(UUID.class).list();
        starting.forEach(this::applyPending);
        List<UUID> ended = jdbc.sql("""
                        select id from core.approval_delegation
                         where tenant_id = :t and status = 'ACTIVE' and valid_to is not null and valid_to <= :d""")
                .param("t", tenant).param("d", today).query(UUID.class).list();
        for (UUID id : ended) {
            jdbc.sql("update core.approval_delegation set status = 'EXPIRED', version = version + 1 "
                            + "where tenant_id = :t and id = :id")
                    .param("t", tenant).param("id", id).update();
            giveBack(id, "Delegation period ended");
        }
        return starting.size() + ended.size();
    }

    /** Moves the delegator's pending tasks covered by the delegation to the delegate (scope checked per request). */
    private void applyPending(UUID delegationId) {
        UUID tenant = TenantContext.current().tenantId();
        record Row(UUID delegator, UUID delegate, String[] types, boolean includePending) {
        }
        Row d = jdbc.sql("""
                        select delegator_user_id, delegate_user_id, process_type_codes, include_pending
                          from core.approval_delegation where tenant_id = :t and id = :id""")
                .param("t", tenant).param("id", delegationId)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getArray(3) == null ? null : (String[]) rs.getArray(3).getArray(), rs.getBoolean(4)))
                .single();
        if (d.includePending()) {
            List<UUID> tasks = jdbc.sql("""
                            select t.id from core.workflow_task t
                              join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                             where t.tenant_id = :t and t.assignee_user_id = :u and t.status = 'PENDING'
                               and t.step_type <> 'FYI' and t.delegation_id is null
                               and (cast(:types as text[]) is null or i.process_type_code = any(cast(:types as text[])))
                             order by t.created_at""")
                    .param("t", tenant).param("u", d.delegator()).param("types", d.types())
                    .query(UUID.class).list();
            for (UUID taskId : tasks) {
                Task task = engine.task(taskId);
                Instance inst = engine.load(task.instanceId(), true);
                List<UUID> slotApprovers = jdbc.sql("""
                                select assignee_user_id from core.workflow_task
                                 where tenant_id = :t and workflow_instance_id = :i and step_no = :n and status = 'PENDING'
                                   and branch_key is not distinct from :b and branch_step_no is not distinct from :bn""")
                        .param("t", tenant).param("i", inst.id()).param("n", task.stepNo()).param("b", task.branchKey())
                        .param("bn", task.branchStepNo()).query(UUID.class).list();
                if (!engine.delegateUsable(tenant, inst, d.delegate(), slotApprovers)) {
                    continue;
                }
                engine.reassignTask(task, d.delegate(), "DELEGATION", delegationId);
                engine.log(tenant, inst.id(), taskId, "DELEGATE", TenantContext.current().userAccountId(),
                        d.delegator(), inst.status(), inst.status(), "Pending task delegated from " + d.delegator()
                                + " to " + d.delegate() + " (delegation " + delegationId + ")",
                        List.of(), ClientInfo.api());
                events.publishEvent(new StepAssigned(tenant, inst.id(), taskId, task.stepNo(), task.stepKey(),
                        d.delegate(), "DELEGATION"));
            }
        }
        jdbc.sql("update core.approval_delegation set pending_applied_at = now() where tenant_id = :t and id = :id")
                .param("t", tenant).param("id", delegationId).update();
    }

    /** Pending tasks of an ended delegation go back to their original assignee. */
    private void giveBack(UUID delegationId, String why) {
        UUID tenant = TenantContext.current().tenantId();
        List<UUID> tasks = jdbc.sql("""
                        select id from core.workflow_task where tenant_id = :t and delegation_id = :d and status = 'PENDING'
                           and assigned_via = 'DELEGATION'""")
                .param("t", tenant).param("d", delegationId).query(UUID.class).list();
        for (UUID taskId : tasks) {
            Task task = engine.task(taskId);
            Instance inst = engine.load(task.instanceId(), true);
            UUID back = task.originalAssignee();
            jdbc.sql("""
                            update core.workflow_task set assignee_user_id = :u, assigned_via = 'RESOLVER',
                                   delegation_id = null, original_assignee_user_id = null,
                                   updated_by = :a, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("u", back).param("a", TenantContext.current().userAccountId()).param("t", tenant)
                    .param("id", taskId).update();
            engine.log(tenant, inst.id(), taskId, "DELEGATE", TenantContext.current().userAccountId(), null,
                    inst.status(), inst.status(), why + ": task returned from " + task.assignee() + " to " + back,
                    List.of(), ClientInfo.api());
            events.publishEvent(new StepAssigned(tenant, inst.id(), taskId, task.stepNo(), task.stepKey(), back,
                    "RESOLVER"));
        }
        if (!tasks.isEmpty()) {
            notifyDelegator(tenant, delegationId, tasks.size());
        }
    }

    /**
     * CORE-P2-10 (D-core-08): the delegator hears that the still-pending tasks are back with them (one summary per
     * delegation; the per-task "assigned" notification may be deduplicated against the original assignment).
     */
    private void notifyDelegator(UUID tenant, UUID delegationId, int count) {
        Notifications n = notifications.getIfAvailable();
        if (n == null) {
            return;
        }
        record Row(UUID delegator, String delegateName) {
        }
        Row r = jdbc.sql("""
                        select d.delegator_user_id, coalesce(u.display_name, u.login)
                          from core.approval_delegation d
                          left join core.user_account u on u.tenant_id = d.tenant_id and u.id = d.delegate_user_id
                         where d.tenant_id = :t and d.id = :id""")
                .param("t", tenant).param("id", delegationId)
                .query((rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getString(2))).single();
        try {
            n.send(new SendRequest(CoreNotificationTemplates.DELEGATION_TASKS_RETURNED, "core",
                    Recipients.users(r.delegator()), java.util.Map.of("delegateName", r.delegateName() == null ? ""
                            : r.delegateName(), "taskCount", count),
                    "core.approval_delegation", delegationId, "/core/workflow/tasks",
                    "delegation-returned:" + delegationId, null));
        } catch (RuntimeException ex) {
            org.slf4j.LoggerFactory.getLogger(DelegationService.class)
                    .warn("Delegation {} return notification not sent", delegationId, ex);
        }
    }

    // ------------------------------------------------------------------------------------ reads

    /** Delegations the caller gave and received (newest first). */
    @Transactional(readOnly = true)
    public List<DelegationView> mine() {
        return list("(d.delegator_user_id = :u or d.delegate_user_id = :u)", requireUser(), null);
    }

    /** Every delegation of the tenant, optionally only ACTIVE ones (administration). */
    @Transactional(readOnly = true)
    public List<DelegationView> all(String status) {
        return list("true", null, status);
    }

    @Transactional(readOnly = true)
    public DelegationView get(UUID id) {
        List<DelegationView> found = list("d.id = :id", null, null, id);
        if (found.isEmpty()) {
            throw ApiException.notFound("Delegation", id);
        }
        return found.getFirst();
    }

    private List<DelegationView> list(String where, UUID user, String status) {
        return list(where, user, status, null);
    }

    private List<DelegationView> list(String where, UUID user, String status, UUID id) {
        LocalDate today = clock.today();
        return jdbc.sql("""
                        select d.id, d.delegator_user_id, coalesce(a.display_name, a.login), d.delegate_user_id,
                               coalesce(b.display_name, b.login), d.process_type_codes, d.include_pending, d.valid_from,
                               d.valid_to, d.reason, d.source, d.status, d.created_at, d.pending_applied_at,
                               d.status = 'ACTIVE' and d.valid_during @> cast(:today as date)
                          from core.approval_delegation d
                          join core.user_account a on a.tenant_id = d.tenant_id and a.id = d.delegator_user_id
                          join core.user_account b on b.tenant_id = d.tenant_id and b.id = d.delegate_user_id
                         where d.tenant_id = :t and (cast(:s as text) is null or d.status = :s) and """ + " " + where + """

                         order by d.valid_from desc, d.created_at desc limit 500""")
                .param("t", TenantContext.current().tenantId()).param("u", user).param("s", status).param("id", id)
                .param("today", today)
                .query((rs, n) -> new DelegationView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getObject(4, UUID.class), rs.getString(5),
                        rs.getArray(6) == null ? List.of() : Arrays.asList((String[]) rs.getArray(6).getArray()),
                        rs.getBoolean(7), rs.getObject(8, LocalDate.class), rs.getObject(9, LocalDate.class),
                        rs.getString(10), rs.getString(11), rs.getString(12), rs.getTimestamp(13).toInstant(),
                        rs.getTimestamp(14) == null ? null : rs.getTimestamp(14).toInstant(), rs.getBoolean(15)))
                .list();
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static UUID requireUser() {
        UUID user = TenantContext.current().userAccountId();
        if (user == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "no-user-account", "Delegations need a tenant user account");
        }
        return user;
    }
}
