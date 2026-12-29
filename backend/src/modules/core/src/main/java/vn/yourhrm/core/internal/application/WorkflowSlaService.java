package vn.yourhrm.core.internal.application;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.internal.application.ApproverChainResolver.ResolvedStep;
import vn.yourhrm.core.internal.application.WorkflowEngine.ClientInfo;
import vn.yourhrm.core.internal.application.WorkflowEngine.Instance;
import vn.yourhrm.core.internal.application.WorkflowEngine.Task;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.SlaBreached;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.StepAssigned;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.StepCompleted;

/**
 * Reminders and SLA escalation of open approval tasks (BR-CORE-057), run per tenant by the scheduled job
 * ({@code WorkflowSlaScheduling}, every 15 minutes) in the tenant's context. Each task is handled in its own
 * transaction with the instance row locked, so one failure never blocks the others and a re-run does not repeat work:
 * <ul>
 *   <li>a task whose {@code next_reminder_at} has passed gets a reminder (notification + trail REMIND) and its next
 *       reminder time (working time from assignment);</li>
 *   <li>a task past {@code due_at} is breached: the step's {@code onBreach} applies — NONE (overdue notice), ESCALATE
 *       (next manager above the assignee, else HR Admin; at most {@value #MAX_ESCALATIONS} times), REASSIGN (HR Admin
 *       covering the request), AUTO_APPROVE (only for process types that allow it, else NONE) or AUTO_REJECT;
 *       {@code workflow_instance.sla_breached_at} is set and {@link SlaBreached} published;</li>
 *   <li>delegations that start or end today are applied ({@link DelegationService#housekeeping}).</li>
 * </ul>
 */
@Service
public class WorkflowSlaService {

    private static final Logger log = LoggerFactory.getLogger(WorkflowSlaService.class);
    static final int MAX_ESCALATIONS = 3;
    private static final String REQUEST_LINK = "/core/workflow/requests/";

    private final JdbcClient jdbc;
    private final WorkflowEngine engine;
    private final ApproverChainResolver resolver;
    private final WorkflowSlaClock slaClock;
    private final DelegationService delegations;
    private final NotificationService notifications;
    private final ApplicationEventPublisher events;
    private final BusinessClock clock;
    private final TransactionTemplate tx;

    public WorkflowSlaService(JdbcClient jdbc, WorkflowEngine engine, ApproverChainResolver resolver,
            WorkflowSlaClock slaClock, DelegationService delegations, NotificationService notifications,
            ApplicationEventPublisher events, BusinessClock clock, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.engine = engine;
        this.resolver = resolver;
        this.slaClock = slaClock;
        this.delegations = delegations;
        this.notifications = notifications;
        this.events = events;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** What one run did. */
    public record RunResult(int reminders, int breaches, int delegations, int failures) {
    }

    /** One run for the bound tenant at {@code now}. */
    public RunResult run(Instant now) {
        UUID tenant = TenantContext.current().tenantId();
        Timestamp at = Timestamp.from(now);
        List<UUID> remind = tx.execute(s -> jdbc.sql("""
                        select id from core.workflow_task
                         where tenant_id = :t and status = 'PENDING' and next_reminder_at <= :now
                         order by next_reminder_at limit 1000""")
                .param("t", tenant).param("now", at).query(UUID.class).list());
        int reminders = 0;
        int failures = 0;
        for (UUID id : remind) {
            try {
                if (Boolean.TRUE.equals(tx.execute(s -> remind(id, now)))) {
                    reminders++;
                }
            } catch (RuntimeException e) {
                failures++;
                log.warn("Workflow reminder of task {} failed: {}", id, e.toString());
            }
        }
        List<UUID> due = tx.execute(s -> jdbc.sql("""
                        select id from core.workflow_task
                         where tenant_id = :t and status = 'PENDING' and step_type <> 'FYI' and due_at <= :now
                           and (escalated_at is null or escalated_at < due_at)
                         order by due_at limit 1000""")
                .param("t", tenant).param("now", at).query(UUID.class).list());
        int breaches = 0;
        for (UUID id : due) {
            try {
                if (Boolean.TRUE.equals(tx.execute(s -> breach(id, now)))) {
                    breaches++;
                }
            } catch (RuntimeException e) {
                failures++;
                log.warn("Workflow SLA breach of task {} failed: {}", id, e.toString());
            }
        }
        int changed = 0;
        try {
            Integer n = tx.execute(s -> delegations.housekeeping());
            changed = n == null ? 0 : n;
        } catch (RuntimeException e) {
            failures++;
            log.warn("Delegation housekeeping failed: {}", e.toString());
        }
        return new RunResult(reminders, breaches, changed, failures);
    }

    private record Due(Instant createdAt, Instant dueAt, Instant nextReminderAt, int reminderCount) {
    }

    private Due due(UUID taskId) {
        return jdbc.sql("""
                        select created_at, due_at, next_reminder_at, reminder_count from core.workflow_task
                         where tenant_id = :t and id = :id""")
                .param("t", TenantContext.current().tenantId()).param("id", taskId)
                .query((rs, n) -> new Due(rs.getTimestamp(1).toInstant(), instant(rs.getTimestamp(2)),
                        instant(rs.getTimestamp(3)), rs.getInt(4)))
                .single();
    }

    boolean remind(UUID taskId, Instant now) {
        UUID tenant = TenantContext.current().tenantId();
        Task task = engine.task(taskId);
        Instance inst = engine.load(task.instanceId(), true);
        task = engine.task(taskId);
        Due d = due(taskId);
        if (!"PENDING".equals(task.status()) || d.nextReminderAt() == null || d.nextReminderAt().isAfter(now)) {
            return false;
        }
        ResolvedStep slot = inst.slot(task.stepNo(), task.branchKey(), task.branchStepNo());
        int sent = d.reminderCount() + 1;
        Instant next = slaClock.nextReminder(d.createdAt(), slot.reminderHours(), sent, inst.legalEntityId(),
                inst.locationId()).orElse(null);
        jdbc.sql("""
                        update core.workflow_task set reminder_count = :c, reminded_at = :now, next_reminder_at = :next,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("c", sent).param("now", Timestamp.from(now))
                .param("next", next == null ? null : Timestamp.from(next)).param("t", tenant).param("id", taskId)
                .update();
        engine.log(tenant, inst.id(), taskId, "REMIND", null, null, inst.status(), inst.status(),
                "Reminder " + sent + " to " + task.assignee(), List.of(), ClientInfo.api());
        notify(CoreNotificationTemplates.TASK_REMINDER, inst, task, "wf-remind:" + taskId + ":" + sent);
        return true;
    }

    boolean breach(UUID taskId, Instant now) {
        UUID tenant = TenantContext.current().tenantId();
        Task task = engine.task(taskId);
        Instance inst = engine.load(task.instanceId(), true);
        task = engine.task(taskId);
        Due d = due(taskId);
        if (!"PENDING".equals(task.status()) || task.fyi() || d.dueAt() == null || d.dueAt().isAfter(now)) {
            return false;
        }
        ResolvedStep slot = inst.slot(task.stepNo(), task.branchKey(), task.branchStepNo());
        String action = slot.onBreach();
        if ("AUTO_APPROVE".equals(action) && !allowsAutoApprove(inst.processTypeCode())) {
            action = "NONE";
        }
        jdbc.sql("""
                        update core.workflow_instance set sla_breached_at = coalesce(sla_breached_at, :now)
                         where tenant_id = :t and id = :id""")
                .param("now", Timestamp.from(now)).param("t", tenant).param("id", inst.id()).update();
        String done = switch (action) {
            case "ESCALATE" -> escalate(inst, task, slot, now) ? "ESCALATE" : overdue(inst, task, now);
            case "REASSIGN" -> reassignToHr(inst, task, slot, now) ? "REASSIGN" : overdue(inst, task, now);
            case "AUTO_APPROVE" -> {
                engine.completeTask(task, "AUTO_APPROVED", null, "SLA breached: approved automatically");
                engine.log(tenant, inst.id(), taskId, "AUTO_APPROVE", null, null, inst.status(), inst.status(),
                        "SLA breached: approved automatically", List.of(), ClientInfo.api());
                events.publishEvent(new StepCompleted(tenant, inst.id(), task.stepNo(), task.stepKey(),
                        "AUTO_APPROVED", null));
                engine.advanceAfter(inst, task);
                yield "AUTO_APPROVE";
            }
            case "AUTO_REJECT" -> {
                engine.completeTask(task, "AUTO_REJECTED", null, "SLA breached: rejected automatically");
                engine.cancelBlockingTasks(inst.id());
                engine.log(tenant, inst.id(), taskId, "AUTO_REJECT", null, null, inst.status(), "REJECTED",
                        "SLA breached: rejected automatically", List.of(), ClientInfo.api());
                events.publishEvent(new StepCompleted(tenant, inst.id(), task.stepNo(), task.stepKey(),
                        "AUTO_REJECTED", null));
                engine.complete(inst, "REJECTED");
                yield "AUTO_REJECT";
            }
            default -> overdue(inst, task, now);
        };
        events.publishEvent(new SlaBreached(tenant, inst.id(), taskId, task.stepNo(), task.stepKey(), task.assignee(),
                done));
        return true;
    }

    /**
     * Owner-triggered escalation of an open instance (BR-ATT-084, {@code WorkflowService#escalateByOwner}): each
     * pending approval task moves up like an SLA ESCALATE; a task that cannot move (top of the chain, level cap) gets
     * the overdue notice. Runs in the caller's transaction.
     */
    public int escalateByOwner(UUID instanceId, String reason, Instant now) {
        Instance inst = engine.load(instanceId, true);
        if (!WorkflowEngine.OPEN.contains(inst.status())) {
            return 0;
        }
        List<UUID> tasks = jdbc.sql("""
                        select id from core.workflow_task where tenant_id = :t and workflow_instance_id = :i
                           and status = 'PENDING' and step_type <> 'FYI' order by id""")
                .param("t", TenantContext.current().tenantId()).param("i", instanceId).query(UUID.class).list();
        int moved = 0;
        for (UUID id : tasks) {
            Task task = engine.task(id);
            ResolvedStep slot = inst.slot(task.stepNo(), task.branchKey(), task.branchStepNo());
            if (escalate(inst, task, slot, now, reason == null ? "Escalated by owner" : reason)) {
                moved++;
            } else {
                overdue(inst, task, now);
            }
        }
        return moved;
    }

    /** No automatic action: the breach is recorded and the assignee told. */
    private String overdue(Instance inst, Task task, Instant now) {
        UUID tenant = TenantContext.current().tenantId();
        jdbc.sql("update core.workflow_task set escalated_at = :now, version = version + 1 where tenant_id = :t and id = :id")
                .param("now", Timestamp.from(now)).param("t", tenant).param("id", task.id()).update();
        engine.log(tenant, inst.id(), task.id(), "REMIND", null, null, inst.status(), inst.status(),
                "SLA breached: task of " + task.assignee() + " is overdue", List.of(), ClientInfo.api());
        notify(CoreNotificationTemplates.TASK_OVERDUE, inst, task, "wf-overdue:" + task.id());
        return "NONE";
    }

    private boolean escalate(Instance inst, Task task, ResolvedStep slot, Instant now) {
        return escalate(inst, task, slot, now, "SLA breached");
    }

    private boolean escalate(Instance inst, Task task, ResolvedStep slot, Instant now, String why) {
        int level = task.escalationLevel() == null ? 0 : task.escalationLevel();
        if (level >= MAX_ESCALATIONS) {
            return false;
        }
        Set<UUID> excluded = excluded(inst);
        LocalDate today = clock.today();
        Set<UUID> taken = assigneesOfSlot(inst.id(), task);
        Optional<UUID> to = resolver.managersAbove(inst.orgUnitId(), task.assignee(), excluded, today).stream()
                .filter(u -> !taken.contains(u)).findFirst();
        if (to.isEmpty()) {
            to = resolver.hrAdminsCovering(WorkflowEngine.target(inst), today).stream()
                    .filter(u -> !excluded.contains(u) && !taken.contains(u)).sorted().findFirst();
        }
        if (to.isEmpty()) {
            return false;
        }
        move(inst, task, slot, to.get(), "ESCALATION", level + 1, now);
        engine.log(TenantContext.current().tenantId(), inst.id(), task.id(), "ESCALATE", null, null, inst.status(),
                inst.status(), why + ": escalated from " + task.assignee() + " to " + to.get() + " (level "
                        + (level + 1) + ")", List.of(), ClientInfo.api());
        return true;
    }

    private boolean reassignToHr(Instance inst, Task task, ResolvedStep slot, Instant now) {
        Set<UUID> excluded = excluded(inst);
        Set<UUID> taken = assigneesOfSlot(inst.id(), task);
        Optional<UUID> to = resolver.hrAdminsCovering(WorkflowEngine.target(inst), clock.today()).stream()
                .filter(u -> !excluded.contains(u) && !taken.contains(u)).sorted().findFirst();
        if (to.isEmpty()) {
            return false;
        }
        int level = task.escalationLevel() == null ? 0 : task.escalationLevel();
        move(inst, task, slot, to.get(), "REASSIGN", level + 1, now);
        engine.log(TenantContext.current().tenantId(), inst.id(), task.id(), "REASSIGN", null, null, inst.status(),
                inst.status(), "SLA breached: reassigned from " + task.assignee() + " to " + to.get(), List.of(),
                ClientInfo.api());
        return true;
    }

    /** Moves a breached task and gives it a fresh SLA from now. */
    private void move(Instance inst, Task task, ResolvedStep slot, UUID to, String via, int level, Instant now) {
        UUID tenant = TenantContext.current().tenantId();
        engine.reassignTask(task, to, via);
        Instant due = slaClock.due(now, slot.slaHours(), inst.legalEntityId(), inst.locationId());
        jdbc.sql("""
                        update core.workflow_task set escalated_at = :now, escalation_level = :lvl, due_at = :due,
                               next_reminder_at = null, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("now", Timestamp.from(now)).param("lvl", level)
                .param("due", due == null ? null : Timestamp.from(due)).param("t", tenant).param("id", task.id())
                .update();
        events.publishEvent(new StepAssigned(tenant, inst.id(), task.id(), task.stepNo(), task.stepKey(), to, via));
    }

    private Set<UUID> excluded(Instance inst) {
        Set<UUID> s = new HashSet<>();
        if (inst.requester() != null) {
            s.add(inst.requester());
        }
        if (inst.onBehalfOf() != null) {
            s.add(inst.onBehalfOf());
        }
        return s;
    }

    private Set<UUID> assigneesOfSlot(UUID instanceId, Task task) {
        return new HashSet<>(jdbc.sql("""
                        select assignee_user_id from core.workflow_task
                         where tenant_id = :t and workflow_instance_id = :i and step_no = :n and status = 'PENDING'
                           and branch_key is not distinct from :b and branch_step_no is not distinct from :bn""")
                .param("t", TenantContext.current().tenantId()).param("i", instanceId).param("n", task.stepNo())
                .param("b", task.branchKey()).param("bn", task.branchStepNo()).query(UUID.class).list());
    }

    private boolean allowsAutoApprove(String processTypeCode) {
        return jdbc.sql("select allows_auto_approve from core.process_type where process_type_code = :p")
                .param("p", processTypeCode).query(Boolean.class).optional().orElse(false);
    }

    private void notify(String event, Instance inst, Task task, String dedupeKey) {
        UUID tenant = TenantContext.current().tenantId();
        record Info(String processVi, String processEn, String stepVi, String stepEn, String locale) {
        }
        Info info = jdbc.sql("""
                        select pt.name_vi, pt.name_en, i.approver_chain_snapshot -> (:n - 1) ->> 'nameVi',
                               coalesce(i.approver_chain_snapshot -> (:n - 1) ->> 'nameEn',
                                        i.approver_chain_snapshot -> (:n - 1) ->> 'nameVi'),
                               (select locale from core.user_account u where u.tenant_id = i.tenant_id and u.id = :u)
                          from core.workflow_instance i
                          join core.process_type pt on pt.process_type_code = i.process_type_code
                         where i.tenant_id = :t and i.id = :i""")
                .param("t", tenant).param("i", inst.id()).param("n", task.stepNo()).param("u", task.assignee())
                .query((rs, n) -> new Info(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5)))
                .single();
        boolean en = "en-US".equals(info.locale());
        try {
            notifications.send(new SendRequest(event, "core", Recipients.users(task.assignee()), Map.of(
                    "processName", en ? info.processEn() : info.processVi(),
                    "stepName", en ? info.stepEn() : info.stepVi()),
                    "core.workflow_task", task.id(), REQUEST_LINK + inst.id(), dedupeKey, null));
        } catch (RuntimeException ex) {
            log.warn("Workflow SLA notification {} to {} not sent", event, task.assignee(), ex);
        }
    }

    private static Instant instant(Timestamp t) {
        return t == null ? null : t.toInstant();
    }
}
