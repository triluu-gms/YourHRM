package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.SegregationOfDuties;
import vn.yourhrm.core.internal.application.ApproverChainResolver.ResolvedBranch;
import vn.yourhrm.core.internal.application.ApproverChainResolver.ResolvedStep;
import vn.yourhrm.core.internal.application.WorkflowDefinitionService.Selected;
import vn.yourhrm.core.internal.domain.SystemRoleCodes;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowAction;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.HistoryEntry;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.StepAssigned;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.StepCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowSubmitted;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowWithdrawn;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * The table-driven approval engine (ADR-0007; BR-CORE-050/054/056/060/061, US-CORE-052..057). Phase 1 runs
 * sequential steps; a step with several approvers (a role pool or an HR fallback) is decided by the first to act.
 *
 * <p>Phase 2 (BR-CORE-053/055/057): a task belongs to a <i>slot</i> = (step, branch, branch step). ANY_OF / SINGLE
 * slots are decided by the first approval; ALL_OF slots wait for every approver; FYI tasks never block (the reader
 * acknowledges); a PARALLEL step opens the first step of every branch, each branch advances on its own and the step
 * ends (join) when no branch has a blocking task left. A rejection anywhere rejects the request. A new task of an
 * approver with an active delegation goes to the delegate (one level, scope checked), who acts on the delegator's
 * behalf; the delegator may still act. Tasks get a due time and reminder times in working time from the step's SLA.
 *
 * <p>Every command locks the instance row first, so two actions on one instance never interleave (a concurrent
 * second action finds its task no longer pending and gets 409). Every state change appends to the immutable
 * {@code workflow_action_log} (who, on behalf of whom, when, action, comment, attachments, channel, IP, device).
 * The final outcome is recorded as a {@code workflow_callback} and published as {@link WorkflowCompleted}; the
 * owner module acknowledges it through {@link #acknowledgeCallback}.
 */
@Service
public class WorkflowEngine implements WorkflowService {

    static final Set<String> OPEN = Set.of("IN_PROGRESS", "RETURNED", "INFO_REQUESTED");
    private static final int MAX_CALLBACK_ATTEMPTS = 5;
    static final int MAX_ATTACHMENTS = 10;

    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final CoreJson json;
    private final WorkflowDefinitionService definitions;
    private final ApproverChainResolver resolver;
    private final CoreAuthorizationService authz;
    private final ApplicationEventPublisher events;
    private final BusinessClock clock;
    private final DelegationLookup delegations;
    private final WorkflowSlaClock sla;
    private final TransactionTemplate perTaskTx;
    private final SodService sod;
    /** Owner-triggered escalation (BR-ATT-084) reuses the SLA escalation; field-injected (it depends on this). */
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<WorkflowSlaService> slaService;

    public WorkflowEngine(JdbcClient jdbc, CoreJson json, WorkflowDefinitionService definitions,
            ApproverChainResolver resolver, CoreAuthorizationService authz, ApplicationEventPublisher events,
            BusinessClock clock, DelegationLookup delegations, WorkflowSlaClock sla,
            PlatformTransactionManager transactionManager, AuditLog audit, SodService sod) {
        this.sod = sod;
        this.audit = audit;
        this.jdbc = jdbc;
        this.json = json;
        this.definitions = definitions;
        this.resolver = resolver;
        this.authz = authz;
        this.events = events;
        this.clock = clock;
        this.delegations = delegations;
        this.sla = sla;
        this.perTaskTx = new TransactionTemplate(transactionManager);
        this.perTaskTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Request metadata recorded in the trail (BR-CORE-061). */
    public record ClientInfo(String ip, String userAgent, String channel) {

        public static ClientInfo api() {
            return new ClientInfo(null, null, "API");
        }
    }

    /** An approver's command on a task. {@code returnTo}: REQUESTER (default) or PREVIOUS. */
    public record TaskCommand(WorkflowAction action, String comment, List<UUID> attachmentIds, UUID forwardTo,
            String returnTo) {

        public TaskCommand {
            attachmentIds = attachmentIds == null ? List.of() : List.copyOf(attachmentIds);
        }
    }

    public record BulkResult(UUID taskId, boolean approved, String error) {
    }

    /** The instance row as the engine needs it. */
    record Instance(UUID id, String processTypeCode, String ownerModule, String subjectType, UUID subjectId,
            Integer subjectVersion, UUID requester, UUID onBehalfOf, UUID legalEntityId, UUID orgUnitId,
            String status, Integer currentStep, List<ResolvedStep> chain, Map<String, Object> startContext) {

        boolean isRequester(UUID user) {
            return user.equals(requester) || user.equals(onBehalfOf);
        }

        ResolvedStep step(int no) {
            return chain.get(no - 1);
        }

        /** The resolved step a task of (step, branch, branch step) belongs to. */
        ResolvedStep slot(int stepNo, String branchKey, Integer branchStepNo) {
            ResolvedStep s = step(stepNo);
            if (branchKey == null || branchStepNo == null) {
                return s;
            }
            return s.branch(branchKey).map(b -> b.steps().get(branchStepNo - 1)).orElse(s);
        }

        UUID locationId() {
            Object v = startContext.get("locationId");
            return v == null ? null : UUID.fromString(String.valueOf(v));
        }
    }

    record Task(UUID id, UUID instanceId, int stepNo, String stepKey, UUID assignee, String status, String stepType,
            String branchKey, Integer branchStepNo, UUID originalAssignee, UUID delegationId, String assignedVia,
            Integer escalationLevel) {

        boolean fyi() {
            return "FYI".equals(stepType);
        }

        /** The delegator of a delegated task, who may still act on it. */
        boolean delegatedFrom(UUID user) {
            return delegationId != null && "DELEGATION".equals(assignedVia) && user.equals(originalAssignee);
        }
    }

    // ================================================================================================ start

    @Override
    @Transactional
    public StartResult start(StartRequest r) {
        return start(r, requireUser(), null);
    }

    /**
     * A request of someone outside the tenant (a platform operator asking for a support grant, BR-SAAS-033): no
     * tenant user account is bound, the requester is named by {@code requesterName}; the approvers come from the
     * process type's resolvers as usual (never from the requester's line).
     */
    @Override
    @Transactional
    public StartResult startForExternalRequester(StartRequest r, String requesterName) {
        if (requesterName == null || requesterName.isBlank()) {
            throw ApiException.unprocessable("requester-required", "An external request needs the requester's name");
        }
        if (TenantContext.current().userAccountId() != null) {
            throw new IllegalStateException("An external request is started without a tenant user");
        }
        return start(r, null, requesterName.strip());
    }

    private StartResult start(StartRequest r, UUID requester, String externalRequester) {
        UUID tenant = TenantContext.current().tenantId();
        Optional<StartResult> existing = jdbc.sql("""
                        select id, status from core.workflow_instance
                         where tenant_id = :t and process_type_code = :p and idempotency_key = :k""")
                .param("t", tenant).param("p", r.processTypeCode()).param("k", r.idempotencyKey())
                .query((rs, n) -> new StartResult(rs.getObject(1, UUID.class), rs.getString(2), false)).optional();
        if (existing.isPresent()) {
            return existing.get();
        }
        String ownerModule = jdbc.sql("""
                        select owner_module from core.process_type where process_type_code = :p and is_active""")
                .param("p", r.processTypeCode()).query(String.class).optional()
                .orElseThrow(() -> ApiException.unprocessable("unknown-process-type",
                        "Process type " + r.processTypeCode() + " is not registered or inactive"));
        checkReferences(tenant, r);
        if (jdbc.sql("""
                        select exists (select 1 from core.workflow_instance
                                        where tenant_id = :t and process_type_code = :p and subject_id = :s
                                          and status in ('IN_PROGRESS', 'RETURNED', 'INFO_REQUESTED'))""")
                .param("t", tenant).param("p", r.processTypeCode()).param("s", r.subjectId())
                .query(Boolean.class).single()) {
            throw ApiException.conflict("workflow-already-open",
                    "An approval of this " + r.subjectType() + " is already in progress");
        }
        LocalDate today = clock.today();
        definitions.ensureVendorDefinition(r.processTypeCode());
        Selected definition = definitions.match(r, today).orElseThrow(() -> ApiException.unprocessable(
                "no-workflow-definition", "No workflow definition of " + r.processTypeCode() + " applies"));
        List<ResolvedStep> chain = resolver.resolve(definition.steps(), definition.onResolverFailure(), r, requester,
                today);

        UUID id = Ids.newId();
        jdbc.sql("""
                        insert into core.workflow_instance (tenant_id, id, definition_version_id, process_type_code,
                               owner_module, subject_type, subject_id, subject_version, idempotency_key,
                               requester_user_id, external_requester, on_behalf_of_user_id, subject_person_id,
                               legal_entity_id, org_unit_id, request_summary, approver_chain_snapshot, status,
                               start_context, created_by, updated_by)
                        values (:t, :id, :dv, :p, :m, :st, :s, :sv, :k, :req, :ext, :obo, :person, :le, :ou,
                                cast(:summary as jsonb), cast(:chain as jsonb), 'IN_PROGRESS', cast(:ctx as jsonb),
                                :req, :req)""")
                .param("t", tenant).param("id", id).param("dv", definition.versionId()).param("p", r.processTypeCode())
                .param("m", ownerModule).param("st", r.subjectType()).param("s", r.subjectId())
                .param("sv", r.subjectVersion()).param("k", r.idempotencyKey()).param("req", requester)
                .param("ext", externalRequester)
                .param("obo", r.onBehalfOfUserId()).param("person", r.subjectPersonId())
                .param("le", r.legalEntityId()).param("ou", r.orgUnitId())
                .param("summary", json.write(r.requestSummary()))
                .param("chain", json.write(chain.stream().map(ResolvedStep::toMap).toList()))
                .param("ctx", json.write(startContext(r)))
                .update();
        log(tenant, id, null, "SUBMIT", requester, r.onBehalfOfUserId(), null, "IN_PROGRESS",
                "Definition " + definition.code()
                        + (externalRequester == null ? "" : "; requested by " + externalRequester + " (external)"),
                List.of(), ClientInfo.api());
        logSkips(tenant, id, chain);
        events.publishEvent(new WorkflowSubmitted(tenant, id, r.processTypeCode(), r.subjectType(), r.subjectId(),
                requester));
        Instance inst = load(id, false);
        String status = startStepFrom(inst, 1);
        return new StartResult(id, status, true);
    }

    /** What re-resolution needs besides the instance columns (BR-CORE-058). */
    static Map<String, Object> startContext(StartRequest r) {
        Map<String, Object> m = new HashMap<>();
        m.put("conditionValues", r.conditionValues());
        Map<String, String> picks = new HashMap<>();
        r.pickedApprovers().forEach((k, v) -> picks.put(k, v.toString()));
        m.put("pickedApprovers", picks);
        if (r.locationId() != null) {
            m.put("locationId", r.locationId().toString());
        }
        if (r.employeeCategoryId() != null) {
            m.put("employeeCategoryId", r.employeeCategoryId().toString());
        }
        return m;
    }

    /** SKIP lines of the trail for the skipped steps of a (new) chain, branch steps included. */
    void logSkips(UUID tenant, UUID instanceId, List<ResolvedStep> chain) {
        for (ResolvedStep s : chain) {
            if (s.skipped()) {
                log(tenant, instanceId, null, "SKIP", null, null, null, null,
                        "Step " + s.stepKey() + " skipped: " + s.reason(), List.of(), ClientInfo.api());
            } else {
                s.branches().forEach(b -> b.steps().stream().filter(ResolvedStep::skipped).forEach(bs ->
                        log(tenant, instanceId, null, "SKIP", null, null, null, null, "Step " + s.stepKey() + "/"
                                + b.branchKey() + "/" + bs.stepKey() + " skipped: " + bs.reason(), List.of(),
                                ClientInfo.api())));
            }
        }
    }

    private void checkReferences(UUID tenant, StartRequest r) {
        if (r.legalEntityId() != null && !exists("select 1 from core.legal_entity where tenant_id = :t and id = :id",
                tenant, r.legalEntityId())) {
            throw ApiException.unprocessable("unknown-legal-entity", "Legal entity " + r.legalEntityId() + " not found");
        }
        if (r.orgUnitId() != null && !exists("select 1 from core.org_unit where tenant_id = :t and id = :id", tenant,
                r.orgUnitId())) {
            throw ApiException.unprocessable("unknown-org-unit", "Org unit " + r.orgUnitId() + " not found");
        }
        if (r.onBehalfOfUserId() != null && !exists("select 1 from core.user_account where tenant_id = :t and id = :id",
                tenant, r.onBehalfOfUserId())) {
            throw ApiException.unprocessable("unknown-user", "User " + r.onBehalfOfUserId() + " not found");
        }
    }

    // ================================================================================================ approver actions

    @Transactional
    public void act(UUID taskId, TaskCommand cmd, ClientInfo client) {
        UUID tenant = TenantContext.current().tenantId();
        UUID user = requireUser();
        UUID instanceId = jdbc.sql("select workflow_instance_id from core.workflow_task where tenant_id = :t and id = :id")
                .param("t", tenant).param("id", taskId).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Task", taskId));
        Instance inst = load(instanceId, true);
        Task task = task(taskId);
        if (!task.assignee().equals(user) && !task.delegatedFrom(user)) {
            throw ApiException.notFound("Task", taskId);
        }
        if (!"PENDING".equals(task.status())) {
            throw ApiException.conflict("task-not-pending", "This task was already handled (" + task.status() + ")");
        }
        // the delegate acts on behalf of the delegator (BR-CORE-055)
        UUID obo = task.delegationId() != null && user.equals(task.assignee()) ? task.originalAssignee() : null;
        WorkflowAction action = cmd.action();
        if (task.fyi()) {
            if (action == WorkflowAction.APPROVE) {
                action = WorkflowAction.ACKNOWLEDGE; // bulk approval / quick approve acknowledges an FYI task
            } else if (action != WorkflowAction.ACKNOWLEDGE && action != WorkflowAction.COMMENT) {
                throw ApiException.unprocessable("fyi-task", "An information-only task can only be acknowledged");
            }
        } else if (action == WorkflowAction.ACKNOWLEDGE) {
            throw ApiException.unprocessable("action-not-allowed", "Only information-only tasks are acknowledged");
        }
        Set<String> allowed = allowedActions(inst.processTypeCode());
        if (action != WorkflowAction.COMMENT && action != WorkflowAction.ACKNOWLEDGE
                && !allowed.contains(action.name())) {
            throw ApiException.unprocessable("action-not-allowed",
                    action + " is not allowed for " + inst.processTypeCode());
        }
        if (action != WorkflowAction.COMMENT && action != WorkflowAction.ACKNOWLEDGE
                && !"IN_PROGRESS".equals(inst.status())) {
            throw ApiException.conflict("instance-not-in-progress", "The request is " + inst.status()
                    + "; the requester must act first");
        }
        checkAttachments(tenant, inst.id(), cmd.attachmentIds());
        switch (action) {
            case ACKNOWLEDGE -> {
                completeTask(task, "ACKNOWLEDGED", user, cmd.comment());
                log(tenant, inst.id(), taskId, "ACKNOWLEDGE", user, obo, inst.status(), inst.status(), cmd.comment(),
                        cmd.attachmentIds(), client);
            }
            case APPROVE -> {
                completeTask(task, "APPROVED", user, cmd.comment());
                log(tenant, inst.id(), taskId, "APPROVE", user, obo, inst.status(), inst.status(), cmd.comment(),
                        cmd.attachmentIds(), client);
                events.publishEvent(new StepCompleted(tenant, inst.id(), task.stepNo(), task.stepKey(), "APPROVED", user));
                advanceAfter(inst, task);
            }
            case REJECT -> {
                requireComment(cmd, "A reason is required to reject");
                completeTask(task, "REJECTED", user, cmd.comment());
                cancelBlockingTasks(inst.id());
                log(tenant, inst.id(), taskId, "REJECT", user, obo, inst.status(), "REJECTED", cmd.comment(),
                        cmd.attachmentIds(), client);
                events.publishEvent(new StepCompleted(tenant, inst.id(), task.stepNo(), task.stepKey(), "REJECTED", user));
                complete(inst, "REJECTED");
            }
            case RETURN -> {
                if (!inst.slot(task.stepNo(), task.branchKey(), task.branchStepNo()).allowReturn()) {
                    throw ApiException.unprocessable("action-not-allowed", "This step does not allow returning");
                }
                requireComment(cmd, "Say what has to change when returning a request");
                completeTask(task, "RETURNED", user, cmd.comment());
                cancelBlockingTasks(inst.id());
                events.publishEvent(new StepCompleted(tenant, inst.id(), task.stepNo(), task.stepKey(), "RETURNED", user));
                Optional<ResolvedStep> previous = "PREVIOUS".equalsIgnoreCase(cmd.returnTo())
                        ? inst.chain().stream().filter(s -> s.stepNo() < task.stepNo() && !s.skipped() && !s.fyi())
                                .reduce((a, b) -> b)
                        : Optional.empty();
                if (previous.isPresent()) {
                    log(tenant, inst.id(), taskId, "RETURN", user, obo, inst.status(), inst.status(),
                            "To step " + previous.get().stepKey() + ": " + cmd.comment(), cmd.attachmentIds(), client);
                    startStepFrom(inst, previous.get().stepNo());
                } else {
                    setStatus(inst.id(), "RETURNED", null);
                    log(tenant, inst.id(), taskId, "RETURN", user, obo, inst.status(), "RETURNED", cmd.comment(),
                            cmd.attachmentIds(), client);
                }
            }
            case REQUEST_INFO -> {
                requireComment(cmd, "Say which information is needed");
                setStatus(inst.id(), "INFO_REQUESTED", inst.currentStep());
                log(tenant, inst.id(), taskId, "REQUEST_INFO", user, obo, inst.status(), "INFO_REQUESTED",
                        cmd.comment(), cmd.attachmentIds(), client);
            }
            case FORWARD -> {
                UUID to = Objects.requireNonNull(cmd.forwardTo(), "forwardTo");
                checkAssignable(tenant, inst, to);
                reassignTask(task, to, "REASSIGN");
                log(tenant, inst.id(), taskId, "FORWARD", user, obo, inst.status(), inst.status(),
                        "Forwarded to " + to + (cmd.comment() == null ? "" : ": " + cmd.comment()),
                        cmd.attachmentIds(), client);
                events.publishEvent(new StepAssigned(tenant, inst.id(), taskId, task.stepNo(), task.stepKey(), to,
                        "REASSIGN"));
            }
            case COMMENT -> log(tenant, inst.id(), taskId, cmd.attachmentIds().isEmpty() ? "COMMENT" : "ATTACH", user,
                    obo, inst.status(), inst.status(), cmd.comment(), cmd.attachmentIds(), client);
            default -> throw ApiException.unprocessable("action-not-allowed", action + " is not an approver action");
        }
    }

    /**
     * After an approval (by a user or the SLA job) of {@code task}: an ALL_OF slot waits for its other approvers; a
     * decided slot releases the rest of its pool; then the branch or the flow moves on (a PARALLEL step joins when no
     * branch has a blocking task left).
     */
    void advanceAfter(Instance inst, Task task) {
        ResolvedStep slot = inst.slot(task.stepNo(), task.branchKey(), task.branchStepNo());
        if (slot.allOf() && pendingInSlot(inst.id(), task) > 0) {
            return;
        }
        cancelSlot(inst.id(), task);
        if (task.branchKey() == null) {
            startStepFrom(inst, task.stepNo() + 1);
            return;
        }
        ResolvedStep step = inst.step(task.stepNo());
        Optional<ResolvedBranch> branch = step.branch(task.branchKey());
        if (branch.isPresent() && openBranchFrom(inst, step, branch.get(), task.branchStepNo() + 1)) {
            return;
        }
        if (pendingBlockingInStep(inst.id(), task.stepNo()) == 0) {
            startStepFrom(inst, task.stepNo() + 1);
        }
    }

    private int pendingInSlot(UUID instanceId, Task task) {
        return jdbc.sql("""
                        select count(*) from core.workflow_task
                         where tenant_id = :t and workflow_instance_id = :i and step_no = :n and status = 'PENDING'
                           and step_type <> 'FYI' and branch_key is not distinct from :b
                           and branch_step_no is not distinct from :bn""")
                .param("t", TenantContext.current().tenantId()).param("i", instanceId).param("n", task.stepNo())
                .param("b", task.branchKey()).param("bn", task.branchStepNo()).query(Integer.class).single();
    }

    private int pendingBlockingInStep(UUID instanceId, int stepNo) {
        return jdbc.sql("""
                        select count(*) from core.workflow_task
                         where tenant_id = :t and workflow_instance_id = :i and step_no = :n and status = 'PENDING'
                           and step_type <> 'FYI'""")
                .param("t", TenantContext.current().tenantId()).param("i", instanceId).param("n", stepNo)
                .query(Integer.class).single();
    }

    /** The other members of a decided slot are released: the first to act decides the step. */
    private void cancelSlot(UUID instanceId, Task task) {
        jdbc.sql("""
                        update core.workflow_task set status = 'CANCELLED', updated_by = :a, version = version + 1
                         where tenant_id = :t and workflow_instance_id = :i and step_no = :n and status = 'PENDING'
                           and step_type <> 'FYI' and branch_key is not distinct from :b
                           and branch_step_no is not distinct from :bn""")
                .param("a", TenantContext.current().userAccountId()).param("t", TenantContext.current().tenantId())
                .param("i", instanceId).param("n", task.stepNo()).param("b", task.branchKey())
                .param("bn", task.branchStepNo()).update();
    }

    /** A rejection or a return ends every open approval of the request (FYI tasks stay readable). */
    void cancelBlockingTasks(UUID instanceId) {
        jdbc.sql("""
                        update core.workflow_task set status = 'CANCELLED', updated_by = :a, version = version + 1
                         where tenant_id = :t and workflow_instance_id = :i and status = 'PENDING' and step_type <> 'FYI'""")
                .param("a", TenantContext.current().userAccountId()).param("t", TenantContext.current().tenantId())
                .param("i", instanceId).update();
    }

    /** Bulk approve (US-CORE-055): each task in its own transaction, so one failure does not undo the others. */
    public List<BulkResult> bulkApprove(List<UUID> taskIds, String comment, ClientInfo client) {
        List<BulkResult> results = new ArrayList<>();
        for (UUID taskId : taskIds) {
            try {
                perTaskTx.executeWithoutResult(s -> {
                    UUID tenant = TenantContext.current().tenantId();
                    String processType = jdbc.sql("""
                                    select i.process_type_code from core.workflow_task t
                                      join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                                     where t.tenant_id = :t and t.id = :id""")
                            .param("t", tenant).param("id", taskId).query(String.class).optional()
                            .orElseThrow(() -> ApiException.notFound("Task", taskId));
                    if (!allowedActions(processType).contains(WorkflowAction.BULK_APPROVE.name())) {
                        throw ApiException.unprocessable("bulk-not-allowed",
                                processType + " tasks must be approved one by one");
                    }
                    act(taskId, new TaskCommand(WorkflowAction.APPROVE, comment, List.of(), null, null), client);
                });
                results.add(new BulkResult(taskId, true, null));
            } catch (ApiException e) {
                results.add(new BulkResult(taskId, false, e.code() + ": " + e.getMessage()));
            }
        }
        return results;
    }

    // ================================================================================================ requester actions

    /** WITHDRAW, PROVIDE_INFO, RESUBMIT (after a return) and COMMENT by the requester or a participant. */
    @Transactional
    public void instanceAction(UUID instanceId, WorkflowAction action, String comment, List<UUID> attachments,
            ClientInfo client) {
        UUID tenant = TenantContext.current().tenantId();
        UUID user = requireUser();
        Instance inst = load(instanceId, true);
        List<UUID> docs = attachments == null ? List.of() : attachments;
        checkAttachments(tenant, inst.id(), docs);
        if (action == WorkflowAction.COMMENT) {
            if (!inst.isRequester(user) && !isParticipant(tenant, inst.id(), user)) {
                throw ApiException.notFound("Workflow instance", instanceId);
            }
            log(tenant, inst.id(), null, docs.isEmpty() ? "COMMENT" : "ATTACH", user, null, inst.status(), inst.status(),
                    comment, docs, client);
            return;
        }
        if (!inst.isRequester(user)) {
            throw ApiException.notFound("Workflow instance", instanceId);
        }
        switch (action) {
            case WITHDRAW -> {
                if (!OPEN.contains(inst.status())) {
                    throw ApiException.conflict("instance-closed", "The request is already " + inst.status());
                }
                cancelPendingTasks(inst.id());
                log(tenant, inst.id(), null, "WITHDRAW", user, null, inst.status(), "WITHDRAWN", comment, docs, client);
                events.publishEvent(new WorkflowWithdrawn(tenant, inst.id(), inst.processTypeCode(), inst.subjectId()));
                complete(inst, "WITHDRAWN");
            }
            case PROVIDE_INFO -> {
                if (!"INFO_REQUESTED".equals(inst.status())) {
                    throw ApiException.conflict("instance-not-waiting", "No information was requested");
                }
                setStatus(inst.id(), "IN_PROGRESS", inst.currentStep());
                log(tenant, inst.id(), null, "PROVIDE_INFO", user, null, inst.status(), "IN_PROGRESS", comment, docs,
                        client);
            }
            case RESUBMIT -> {
                if (!"RETURNED".equals(inst.status())) {
                    throw ApiException.conflict("instance-not-returned", "Only a returned request can be resubmitted");
                }
                log(tenant, inst.id(), null, "SUBMIT", user, null, inst.status(), "IN_PROGRESS", comment, docs, client);
                setStatus(inst.id(), "IN_PROGRESS", null);
                startStepFrom(load(inst.id(), false), 1);
            }
            default -> throw ApiException.unprocessable("action-not-allowed", action + " is not a requester action");
        }
    }

    // ================================================================================================ administration

    /** Reassigns one open task with a mandatory reason (BR-CORE-056, US-CORE-057). */
    @Transactional
    public void reassign(UUID taskId, UUID toUser, String reason, ClientInfo client) {
        UUID tenant = TenantContext.current().tenantId();
        UUID admin = requireUser();
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required to reassign a task");
        }
        UUID instanceId = jdbc.sql("select workflow_instance_id from core.workflow_task where tenant_id = :t and id = :id")
                .param("t", tenant).param("id", taskId).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Task", taskId));
        Instance inst = load(instanceId, true);
        if (!authz.can(CorePermissions.WORKFLOW_REASSIGN, target(inst))) {
            throw ApiException.notFound("Task", taskId);
        }
        Task task = task(taskId);
        if (!"PENDING".equals(task.status())) {
            throw ApiException.conflict("task-not-pending", "This task was already handled (" + task.status() + ")");
        }
        checkAssignable(tenant, inst, toUser);
        reassignTask(task, toUser, "REASSIGN");
        log(tenant, inst.id(), taskId, "REASSIGN", admin, null, inst.status(), inst.status(),
                "Reassigned from " + task.assignee() + " to " + toUser + ": " + reason, List.of(), client);
        events.publishEvent(new StepAssigned(tenant, inst.id(), taskId, task.stepNo(), task.stepKey(), toUser,
                "REASSIGN"));
    }

    /** Reassigns every open task of {@code fromUser} that the caller may reassign; returns the task ids moved. */
    @Transactional
    public List<UUID> reassignAll(UUID fromUser, UUID toUser, String reason, ClientInfo client) {
        UUID tenant = TenantContext.current().tenantId();
        List<UUID> tasks = jdbc.sql("""
                        select id from core.workflow_task where tenant_id = :t and assignee_user_id = :u and status = 'PENDING'
                         order by created_at""")
                .param("t", tenant).param("u", fromUser).query(UUID.class).list();
        List<UUID> moved = new ArrayList<>();
        for (UUID task : tasks) {
            try {
                reassign(task, toUser, reason, client);
                moved.add(task);
            } catch (ApiException e) {
                if (e.status() != HttpStatus.NOT_FOUND) {
                    throw e;
                }
            }
        }
        return moved;
    }

    /** What happened to one open task of a departing user ({@link #handOverTasksOf}). */
    public record HandOver(UUID taskId, UUID instanceId, UUID to, String outcome) {
    }

    /**
     * System hand-over of every open task of a user whose access ends (P-04 step 5, BR-CORE-056, US-CORE-032): a task
     * of a pool step whose other members are still pending is released (CANCELLED); any other task goes to the first
     * active manager above the request's org unit (as of today), else to the HR Admins covering the request
     * ({@code assigned_via = FALLBACK}, trail action REASSIGN by SYSTEM). A task nobody can take stays with the user
     * and is reported as UNASSIGNED for the workflow console. Runs in the caller's transaction.
     */
    public List<HandOver> handOverTasksOf(UUID leaver, String reason) {
        UUID tenant = TenantContext.current().tenantId();
        LocalDate today = clock.today();
        List<UUID> tasks = jdbc.sql("""
                        select id from core.workflow_task where tenant_id = :t and assignee_user_id = :u
                           and status = 'PENDING' order by created_at""")
                .param("t", tenant).param("u", leaver).query(UUID.class).list();
        List<HandOver> out = new ArrayList<>();
        for (UUID taskId : tasks) {
            Task task = task(taskId);
            Instance inst = load(task.instanceId(), true);
            boolean poolCovered = jdbc.sql("""
                            select exists (select 1 from core.workflow_task t
                                             join core.user_account u on u.tenant_id = t.tenant_id
                                                                     and u.id = t.assignee_user_id
                                            where t.tenant_id = :t and t.workflow_instance_id = :i and t.step_no = :n
                                              and t.branch_key is not distinct from :b
                                              and t.branch_step_no is not distinct from :bn
                                              and t.status = 'PENDING' and t.id <> :task and u.status = 'ACTIVE')""")
                    .param("t", tenant).param("i", inst.id()).param("n", task.stepNo()).param("task", taskId)
                    .param("b", task.branchKey()).param("bn", task.branchStepNo())
                    .query(Boolean.class).single()
                    // every ALL_OF approver must act, and an FYI reader is personal: neither is a pool
                    && !"ALL_OF".equals(task.stepType()) && !task.fyi();
            String note = "Handed over from " + leaver + ": " + reason;
            if (poolCovered) {
                jdbc.sql("""
                                update core.workflow_task set status = 'CANCELLED', version = version + 1
                                 where tenant_id = :t and id = :id""")
                        .param("t", tenant).param("id", taskId).update();
                log(tenant, inst.id(), taskId, "REASSIGN", null, null, inst.status(), inst.status(),
                        note + " (released; other approvers of the step remain)", List.of(), ClientInfo.api());
                out.add(new HandOver(taskId, inst.id(), null, "RELEASED"));
                continue;
            }
            Optional<UUID> to = handOverTarget(tenant, inst, leaver, today);
            if (to.isEmpty()) {
                out.add(new HandOver(taskId, inst.id(), null, "UNASSIGNED"));
                continue;
            }
            reassignTask(task, to.get(), "FALLBACK");
            log(tenant, inst.id(), taskId, "REASSIGN", null, null, inst.status(), inst.status(),
                    note + " -> " + to.get(), List.of(), ClientInfo.api());
            events.publishEvent(new StepAssigned(tenant, inst.id(), taskId, task.stepNo(), task.stepKey(), to.get(),
                    "FALLBACK"));
            out.add(new HandOver(taskId, inst.id(), to.get(), "REASSIGNED"));
        }
        return out;
    }

    /** First active manager walking up from the request's unit, else an HR Admin covering the request. */
    private Optional<UUID> handOverTarget(UUID tenant, Instance inst, UUID leaver, LocalDate today) {
        Set<UUID> excluded = new java.util.HashSet<>();
        excluded.add(leaver);
        excluded.add(inst.requester());
        if (inst.onBehalfOf() != null) {
            excluded.add(inst.onBehalfOf());
        }
        UUID unit = inst.orgUnitId();
        Set<UUID> seen = new java.util.HashSet<>();
        while (unit != null && seen.add(unit)) {
            record Row(UUID manager, UUID parent) {
            }
            Optional<Row> row = jdbc.sql("""
                            select manager_user_id, parent_id from core.org_unit_version
                             where tenant_id = :t and org_unit_id = :u and valid_during @> cast(:d as date)""")
                    .param("t", tenant).param("u", unit).param("d", today)
                    .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class))).optional();
            if (row.isEmpty()) {
                break;
            }
            UUID m = row.get().manager();
            if (m != null && !excluded.contains(m) && activeUser(tenant, m)) {
                return Optional.of(m);
            }
            unit = row.get().parent();
        }
        return authz.usersWithRoleCovering(SystemRoleCodes.HR_ADMIN, target(inst), today).stream()
                .filter(u -> !excluded.contains(u)).filter(u -> activeUser(tenant, u)).sorted().findFirst();
    }

    boolean activeUser(UUID tenant, UUID user) {
        return exists("""
                select 1 from core.user_account where tenant_id = :t and id = :id
                   and status = 'ACTIVE' and (expires_at is null or expires_at > now())""", tenant, user);
    }

    /** Cancels an open instance with a reason (workflow console, US-CORE-061). */
    @Transactional
    public void cancel(UUID instanceId, String reason, ClientInfo client) {
        UUID tenant = TenantContext.current().tenantId();
        UUID admin = requireUser();
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required to cancel a request");
        }
        Instance inst = load(instanceId, true);
        if (!OPEN.contains(inst.status())) {
            throw ApiException.conflict("instance-closed", "The request is already " + inst.status());
        }
        cancelPendingTasks(inst.id());
        log(tenant, inst.id(), null, "CANCEL", admin, null, inst.status(), "CANCELLED", reason, List.of(), client);
        complete(inst, "CANCELLED");
    }

    @Override
    @Transactional
    public int escalateByOwner(UUID instanceId, String reason) {
        return slaService.getObject().escalateByOwner(instanceId, reason, java.time.Instant.now());
    }

    @Override
    @Transactional
    public void cancelByOwner(UUID instanceId, String reason) {
        Instance inst = load(instanceId, true);
        if (OPEN.contains(inst.status())) {
            // the owner module may act without a user (a job, a platform operator): the log entry is then SYSTEM
            UUID actor = TenantContext.current().userAccountId();
            cancelPendingTasks(inst.id());
            log(TenantContext.current().tenantId(), inst.id(), null, "CANCEL", actor, null, inst.status(), "CANCELLED",
                    reason == null || reason.isBlank() ? "Cancelled by the owner module" : reason, List.of(),
                    ClientInfo.api());
            complete(inst, "CANCELLED");
        }
    }

    // ================================================================================================ callbacks

    @Override
    @Transactional
    public void acknowledgeCallback(UUID callbackId, Map<String, Object> moduleResult) {
        UUID tenant = TenantContext.current().tenantId();
        int updated = jdbc.sql("""
                        update core.workflow_callback
                           set status = 'ACKED', acked_at = now(), module_result = cast(:r as jsonb), last_error = null
                         where tenant_id = :t and id = :id and status <> 'ACKED'""")
                .param("r", json.write(moduleResult == null ? Map.of() : moduleResult))
                .param("t", tenant).param("id", callbackId).update();
        if (updated == 0 && !exists("select 1 from core.workflow_callback where tenant_id = :t and id = :id", tenant,
                callbackId)) {
            throw ApiException.notFound("Workflow callback", callbackId);
        }
    }

    @Override
    @Transactional
    public void reportCallbackFailure(UUID callbackId, String error) {
        UUID tenant = TenantContext.current().tenantId();
        int updated = jdbc.sql("""
                        update core.workflow_callback
                           set attempts = attempts + 1, last_error = :e,
                               status = case when attempts + 1 >= :max then 'DEAD' else 'FAILED' end
                         where tenant_id = :t and id = :id and status <> 'ACKED'""")
                .param("e", error).param("max", MAX_CALLBACK_ATTEMPTS).param("t", tenant).param("id", callbackId)
                .update();
        if (updated == 0 && !exists("select 1 from core.workflow_callback where tenant_id = :t and id = :id", tenant,
                callbackId)) {
            throw ApiException.notFound("Workflow callback", callbackId);
        }
    }

    /** Publishes {@link WorkflowCompleted} again for a failed / unacknowledged callback (workflow console). */
    @Transactional
    public void retryCallback(UUID callbackId) {
        UUID tenant = TenantContext.current().tenantId();
        record Callback(UUID instanceId, String outcome, String status) {
        }
        Callback cb = jdbc.sql("""
                        select workflow_instance_id, outcome, status from core.workflow_callback
                         where tenant_id = :t and id = :id for update""")
                .param("t", tenant).param("id", callbackId)
                .query((rs, n) -> new Callback(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)))
                .optional().orElseThrow(() -> ApiException.notFound("Workflow callback", callbackId));
        if ("ACKED".equals(cb.status())) {
            throw ApiException.conflict("callback-acked", "The owner module already applied this outcome");
        }
        jdbc.sql("update core.workflow_callback set status = 'PUBLISHED' where tenant_id = :t and id = :id")
                .param("t", tenant).param("id", callbackId).update();
        publishCompleted(load(cb.instanceId(), false), callbackId, cb.outcome());
    }

    // ================================================================================================ internals

    /**
     * Opens the first blocking step at or after {@code from} (FYI steps on the way get their tasks and are passed); a
     * PARALLEL step opens every branch. Completes APPROVED when nothing blocking is left.
     */
    String startStepFrom(Instance inst, int from) {
        for (ResolvedStep step : inst.chain()) {
            if (step.stepNo() < from || step.skipped()) {
                continue;
            }
            if (step.fyi() || isSelf(step)) {
                openSlot(inst, step, null, null); // FYI tasks are sent, a self-approved step is approved: move on
                continue;
            }
            if (step.parallel()) {
                boolean blocking = false;
                for (ResolvedBranch b : step.branches()) {
                    blocking |= openBranchFrom(inst, step, b, 1);
                }
                if (!blocking) {
                    continue;
                }
            } else if (!openSlot(inst, step, null, null)) {
                continue; // CORE-P2-16: every approver kept out by SoD and the fallback is SKIP
            }
            setStatus(inst.id(), "IN_PROGRESS", step.stepNo());
            return "IN_PROGRESS";
        }
        complete(inst, "APPROVED");
        return "APPROVED";
    }

    /** Opens the next blocking step of a branch from {@code from}; false when the branch has ended. */
    boolean openBranchFrom(Instance inst, ResolvedStep step, ResolvedBranch branch, int from) {
        for (ResolvedStep sub : branch.steps()) {
            if (sub.stepNo() < from || sub.skipped()) {
                continue;
            }
            boolean opened = openSlot(inst, step.stepNo(), step.stepKey(), sub, branch.branchKey(), sub.stepNo());
            if (!sub.fyi() && !isSelf(sub) && opened) {
                return true;
            }
        }
        return false;
    }

    private boolean openSlot(Instance inst, ResolvedStep step, String branchKey, Integer branchStepNo) {
        return openSlot(inst, step.stepNo(), step.stepKey(), step, branchKey, branchStepNo);
    }

    /**
     * Creates the tasks of a slot: one per approver (a delegated approver's task goes to the delegate), with the
     * slot's due time and first reminder time in working time.
     *
     * <p>CORE-P2-16 (BR-CORE-037): when the slot exercises a permission, the approvers who acted on an earlier step
     * of the instance with a permission that an ACTIVE SAME_ACTOR rule (BLOCK) bars from being combined with it are
     * kept out (trail {@code SOD_EXCLUDE}); with nobody left the definition's fallback applies now (SKIP,
     * ESCALATE_UP, LE_HR_ADMIN; FAIL refuses the action that opened the step, 422 {@code sod-approver-unresolved}).
     *
     * @return false when the slot was skipped (SoD with fallback SKIP): no task was created
     */
    boolean openSlot(Instance inst, int stepNo, String stepKey, ResolvedStep slot, String branchKey,
            Integer branchStepNo) {
        if (isSelf(slot)) {
            selfApprove(inst, stepNo, stepKey, slot, branchKey, branchStepNo);
            return true;
        }
        List<UUID> approvers = slot.approvers();
        String via = "FALLBACK".equals(slot.via()) ? "FALLBACK" : "RESOLVER";
        Map<UUID, List<String>> barred = slot.fyi() ? Map.of() : sodBarred(inst, stepNo, branchKey, branchStepNo, slot);
        if (!barred.isEmpty() && approvers.stream().anyMatch(barred::containsKey)) {
            UUID tenant = TenantContext.current().tenantId();
            String key = branchKey == null ? stepKey : slot.stepKey();
            List<UUID> kept = approvers.stream().filter(a -> !barred.containsKey(a)).toList();
            log(tenant, inst.id(), null, "SOD_EXCLUDE", null, null, inst.status(), inst.status(),
                    "Step " + key + " (" + slot.permission() + "): kept out by segregation of duties "
                            + approvers.stream().filter(barred::containsKey).map(a -> a + " " + barred.get(a)).toList(),
                    List.of(), ClientInfo.api());
            if (kept.isEmpty()) {
                String onFailure = onResolverFailure(inst.id());
                Set<UUID> requesterSide = new java.util.HashSet<>();
                requesterSide.add(inst.requester());
                if (inst.onBehalfOf() != null) {
                    requesterSide.add(inst.onBehalfOf());
                }
                requesterSide.remove(null);
                Set<UUID> excluded = new java.util.HashSet<>(requesterSide);
                excluded.addAll(barred.keySet());
                kept = resolver.sodFallback(slot, onFailure, inst.orgUnitId(), target(inst), excluded, requesterSide,
                        clock.today());
                if (kept.isEmpty()) {
                    log(tenant, inst.id(), null, "SKIP", null, null, inst.status(), inst.status(),
                            "Step " + key + " skipped: no approver left after segregation of duties (fallback SKIP)",
                            List.of(), ClientInfo.api());
                    return false;
                }
                via = "FALLBACK";
            }
            approvers = kept;
        }
        openSlot(inst, stepNo, stepKey, slot, approvers, branchKey, branchStepNo, via);
        return true;
    }

    /**
     * CORE-P2-16: users who acted (approved) on an earlier step of the instance with a permission that an ACTIVE
     * SAME_ACTOR rule (BLOCK) of the process type bars from being combined with the slot's permission, with the codes
     * of those rules. Empty when the slot exercises no permission.
     */
    Map<UUID, List<String>> sodBarred(Instance inst, int stepNo, String branchKey, Integer branchStepNo,
            ResolvedStep slot) {
        if (slot.permission() == null) {
            return Map.of();
        }
        record Exercise(UUID actor, String permission) {
        }
        List<Exercise> earlier = jdbc.sql("""
                        select distinct acted_by_user_id, permission_code from core.workflow_task
                         where tenant_id = :t and workflow_instance_id = :i and status = 'COMPLETED'
                           and outcome = 'APPROVED' and acted_by_user_id is not null and permission_code is not null
                           and (step_no < :n or (step_no = :n and cast(:b as text) is not null and branch_key = :b
                                                 and branch_step_no < :bn))""")
                .param("t", TenantContext.current().tenantId()).param("i", inst.id()).param("n", stepNo)
                .param("b", branchKey).param("bn", branchStepNo == null ? 0 : branchStepNo)
                .query((rs, n) -> new Exercise(rs.getObject(1, UUID.class), rs.getString(2))).list();
        if (earlier.isEmpty()) {
            return Map.of();
        }
        List<SegregationOfDuties.Rule> rules = sod.sameActorRules(inst.processTypeCode());
        Map<UUID, List<String>> out = new java.util.LinkedHashMap<>();
        for (Exercise e : earlier) {
            List<String> codes = SodService.blocking(rules, e.permission(), slot.permission());
            if (!codes.isEmpty()) {
                out.computeIfAbsent(e.actor(), k -> new ArrayList<>()).addAll(codes);
            }
        }
        return out;
    }

    private String onResolverFailure(UUID instanceId) {
        return jdbc.sql("""
                        select v.on_resolver_failure from core.workflow_instance i
                          join core.workflow_definition_version v on v.tenant_id = i.tenant_id
                                                                 and v.id = i.definition_version_id
                         where i.tenant_id = :t and i.id = :id""")
                .param("t", TenantContext.current().tenantId()).param("id", instanceId)
                .query(String.class).optional().orElse("FAIL");
    }

    void openSlot(Instance inst, int stepNo, String stepKey, ResolvedStep slot, List<UUID> approvers,
            String branchKey, Integer branchStepNo, String assignedVia) {
        UUID tenant = TenantContext.current().tenantId();
        String type = slot.fyi() ? "FYI" : slot.allOf() ? "ALL_OF" : approvers.size() == 1 ? "SINGLE" : "ANY_OF";
        java.time.Instant now = clock.now();
        LocalDate today = clock.today();
        java.time.Instant due = slot.fyi() ? null : sla.due(now, slot.slaHours(), inst.legalEntityId(),
                inst.locationId());
        java.time.Instant reminder = slot.fyi() ? null : sla.nextReminder(now, slot.reminderHours(), 0,
                inst.legalEntityId(), inst.locationId()).orElse(null);
        Set<UUID> assigned = new java.util.HashSet<>();
        Map<UUID, List<String>> barred = slot.fyi() ? Map.of() : sodBarred(inst, stepNo, branchKey, branchStepNo, slot);
        for (UUID approver : approvers) {
            UUID to = approver;
            String via = assignedVia;
            UUID delegationId = null;
            UUID original = null;
            if (!slot.fyi()) {
                Optional<DelegationLookup.Delegation> d = delegations.activeFor(approver, inst.processTypeCode(), today);
                if (d.isPresent() && delegateUsable(tenant, inst, d.get().delegate(), approvers)
                        && !barred.containsKey(d.get().delegate())) {
                    to = d.get().delegate();
                    via = "DELEGATION";
                    delegationId = d.get().id();
                    original = approver;
                }
            }
            if (!assigned.add(to)) {
                continue;
            }
            UUID taskId = Ids.newId();
            jdbc.sql("""
                            insert into core.workflow_task (tenant_id, id, workflow_instance_id, step_no, step_key, step_type,
                                   branch_key, branch_step_no, assignee_user_id, assigned_via, original_assignee_user_id,
                                   delegation_id, due_at, next_reminder_at, created_at, permission_code)
                            values (:t, :id, :i, :n, :k, :type, :b, :bn, :a, :via, :orig, :del, :due, :rem, :now,
                                    :perm)""")
                    .param("t", tenant).param("id", taskId).param("i", inst.id()).param("n", stepNo)
                    .param("k", branchKey == null ? stepKey : slot.stepKey()).param("type", type)
                    .param("b", branchKey).param("bn", branchStepNo).param("a", to).param("via", via)
                    .param("orig", original).param("del", delegationId)
                    .param("due", due == null ? null : java.sql.Timestamp.from(due))
                    .param("rem", reminder == null ? null : java.sql.Timestamp.from(reminder))
                    .param("now", java.sql.Timestamp.from(now)).param("perm", slot.permission())
                    .update();
            if (delegationId != null) {
                log(tenant, inst.id(), taskId, "DELEGATE", null, original, inst.status(), inst.status(),
                        "Delegated from " + original + " to " + to + " (delegation " + delegationId + ")", List.of(),
                        ClientInfo.api());
            }
            events.publishEvent(new StepAssigned(tenant, inst.id(), taskId, stepNo,
                    branchKey == null ? stepKey : slot.stepKey(), to, via));
        }
    }

    private static boolean isSelf(ResolvedStep slot) {
        return ApproverChainResolver.VIA_SELF.equals(slot.via());
    }

    /**
     * CORE-P2-01/02: the requester is an approver of this slot on a process type with self-approval (e.g. the Tenant
     * Owner's REORG / ROLE_GRANT request). The slot gets a task already approved by the requester, the trail says
     * SELF_APPROVE, the audit log records it, and the caller moves the flow on.
     */
    private void selfApprove(Instance inst, int stepNo, String stepKey, ResolvedStep slot, String branchKey,
            Integer branchStepNo) {
        UUID tenant = TenantContext.current().tenantId();
        UUID requester = inst.requester();
        String key = branchKey == null ? stepKey : slot.stepKey();
        String note = "Self-approved (Tenant Owner): the requester is an approver of step " + key;
        UUID taskId = Ids.newId();
        jdbc.sql("""
                        insert into core.workflow_task (tenant_id, id, workflow_instance_id, step_no, step_key, step_type,
                               branch_key, branch_step_no, assignee_user_id, assigned_via, status, outcome,
                               acted_by_user_id, acted_at, comment, updated_by, created_at, permission_code)
                        values (:t, :id, :i, :n, :k, 'SINGLE', :b, :bn, :a, 'RESOLVER', 'COMPLETED', 'APPROVED',
                                :a, now(), :c, :a, :now, :perm)""")
                .param("t", tenant).param("id", taskId).param("i", inst.id()).param("n", stepNo).param("k", key)
                .param("b", branchKey).param("bn", branchStepNo).param("a", requester).param("c", note)
                .param("now", java.sql.Timestamp.from(clock.now())).param("perm", slot.permission()).update();
        log(tenant, inst.id(), taskId, "SELF_APPROVE", requester, null, inst.status(), inst.status(), note, List.of(),
                ClientInfo.api());
        audit.record(new AuditLog.BusinessAction("WORKFLOW_SELF_APPROVE", "core", "workflow_instance", inst.id(),
                inst.legalEntityId(), Map.of("processType", inst.processTypeCode(), "step", key,
                        "taskId", taskId.toString(), "requester", String.valueOf(requester))));
        events.publishEvent(new StepCompleted(tenant, inst.id(), stepNo, key, "APPROVED", requester));
    }

    /**
     * A delegate takes a task only if they are an active user, not the requester, not already an approver of the
     * slot (an ALL_OF would lose a voice) and their data scope covers the request (BR-CORE-055).
     */
    boolean delegateUsable(UUID tenant, Instance inst, UUID delegate, List<UUID> slotApprovers) {
        return !inst.isRequester(delegate) && !slotApprovers.contains(delegate) && activeUser(tenant, delegate)
                && inScope(inst, delegate);
    }

    /** Final outcome: status, callback record, {@link WorkflowCompleted} (BR-CORE-060, US-CORE-052). */
    void complete(Instance inst, String outcome) {
        UUID tenant = TenantContext.current().tenantId();
        jdbc.sql("""
                        update core.workflow_instance
                           set status = :o, outcome = :o, completed_at = now(), current_step_no = null,
                               updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("o", outcome).param("actor", TenantContext.current().userAccountId())
                .param("t", tenant).param("id", inst.id()).update();
        log(tenant, inst.id(), null, "COMPLETE", null, null, inst.status(), outcome, "Outcome " + outcome, List.of(),
                ClientInfo.api());
        UUID callbackId = Ids.newId();
        jdbc.sql("""
                        insert into core.workflow_callback (tenant_id, id, workflow_instance_id, target_module,
                               callback_event_type, outcome, idempotency_key, status)
                        values (:t, :id, :i, :m, 'core.WorkflowCompleted', :o, :k, 'PUBLISHED')""")
                .param("t", tenant).param("id", callbackId).param("i", inst.id()).param("m", inst.ownerModule())
                .param("o", outcome).param("k", inst.id() + ":COMPLETED").update();
        publishCompleted(inst, callbackId, outcome);
    }

    private void publishCompleted(Instance inst, UUID callbackId, String outcome) {
        UUID tenant = TenantContext.current().tenantId();
        events.publishEvent(new WorkflowCompleted(tenant, inst.id(), callbackId, inst.processTypeCode(),
                inst.ownerModule(), inst.subjectType(), inst.subjectId(), inst.subjectVersion(), outcome,
                history(tenant, inst.id())));
    }

    List<HistoryEntry> history(UUID tenant, UUID instanceId) {
        return jdbc.sql("""
                        select l.occurred_at, l.action, l.actor_user_id, l.on_behalf_of_user_id, t.step_no, l.comment
                          from core.workflow_action_log l
                          left join core.workflow_task t on t.tenant_id = l.tenant_id and t.id = l.workflow_task_id
                         where l.tenant_id = :t and l.workflow_instance_id = :i
                         order by l.occurred_at, l.id""")
                .param("t", tenant).param("i", instanceId)
                .query((rs, n) -> new HistoryEntry(rs.getTimestamp(1).toInstant(), rs.getString(2),
                        rs.getObject(3, UUID.class), rs.getObject(4, UUID.class), (Integer) rs.getObject(5),
                        rs.getString(6)))
                .list();
    }

    void completeTask(Task task, String outcome, UUID actor, String comment) {
        UUID tenant = TenantContext.current().tenantId();
        jdbc.sql("""
                        update core.workflow_task
                           set status = 'COMPLETED', outcome = :o, acted_by_user_id = :a, acted_at = now(), comment = :c,
                               updated_by = :a, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("o", outcome).param("a", actor).param("c", comment).param("t", tenant).param("id", task.id())
                .update();
    }

    void cancelPendingTasks(UUID instanceId) {
        jdbc.sql("""
                        update core.workflow_task set status = 'CANCELLED', updated_by = :a, version = version + 1
                         where tenant_id = :t and workflow_instance_id = :i and status = 'PENDING'""")
                .param("a", TenantContext.current().userAccountId()).param("t", TenantContext.current().tenantId())
                .param("i", instanceId).update();
    }

    void reassignTask(Task task, UUID to, String via) {
        reassignTask(task, to, via, null);
    }

    /** Moves a task; {@code delegationId} only for {@code via = DELEGATION} (any other move ends the delegation). */
    void reassignTask(Task task, UUID to, String via, UUID delegationId) {
        jdbc.sql("""
                        update core.workflow_task
                           set original_assignee_user_id = coalesce(original_assignee_user_id, assignee_user_id),
                               assignee_user_id = :to, assigned_via = :via, delegation_id = :del,
                               updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("to", to).param("via", via).param("del", delegationId)
                .param("actor", TenantContext.current().userAccountId())
                .param("t", TenantContext.current().tenantId()).param("id", task.id()).update();
    }

    void setStatus(UUID instanceId, String status, Integer currentStep) {
        jdbc.sql("""
                        update core.workflow_instance set status = :s, current_step_no = :n, updated_by = :actor,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("n", currentStep).param("actor", TenantContext.current().userAccountId())
                .param("t", TenantContext.current().tenantId()).param("id", instanceId).update();
    }

    /**
     * The new assignee of a forwarded or reassigned task must be an active user other than the requester and must
     * see the request's organisation (data scope of org units / legal entities, US-CORE-057).
     */
    private void checkAssignable(UUID tenant, Instance inst, UUID to) {
        if (inst.isRequester(to)) {
            throw ApiException.unprocessable("invalid-assignee", "The requester cannot approve their own request");
        }
        if (!exists("""
                        select 1 from core.user_account where tenant_id = :t and id = :id
                           and status = 'ACTIVE' and (expires_at is null or expires_at > now())""", tenant, to)) {
            throw ApiException.unprocessable("invalid-assignee", "User " + to + " is not an active user");
        }
        if (!inScope(inst, to)) {
            throw ApiException.unprocessable("assignee-out-of-scope",
                    "User " + to + " has no data scope over this request's organisation");
        }
    }

    /** Does {@code user}'s data scope cover the request's organisation (org unit, else legal entity)? */
    boolean inScope(Instance inst, UUID user) {
        AuthorizationTarget target = target(inst);
        String permission = inst.orgUnitId() != null ? CorePermissions.ORG_UNIT_VIEW : CorePermissions.LEGAL_ENTITY_VIEW;
        return target instanceof AuthorizationTarget.Tenant
                || authz.usersWhoCan(permission, target, clock.today()).contains(user);
    }

    static AuthorizationTarget target(Instance inst) {
        if (inst.orgUnitId() != null) {
            return new AuthorizationTarget.OrgUnit(inst.orgUnitId());
        }
        if (inst.legalEntityId() != null) {
            return new AuthorizationTarget.LegalEntity(inst.legalEntityId());
        }
        return AuthorizationTarget.tenant();
    }

    /**
     * An action may cite only files uploaded to this request (WorkflowAttachmentService), at most
     * {@value #MAX_ATTACHMENTS}; a file still being scanned may be cited (it is downloadable once clean), a quarantined
     * one may not.
     */
    private void checkAttachments(UUID tenant, UUID instanceId, List<UUID> docs) {
        if (docs.size() > MAX_ATTACHMENTS || Set.copyOf(docs).size() != docs.size()) {
            throw ApiException.unprocessable("too-many-attachments",
                    "An action cites at most " + MAX_ATTACHMENTS + " distinct files");
        }
        for (UUID doc : docs) {
            boolean ok = jdbc.sql("""
                            select exists (select 1 from core.document
                                            where tenant_id = :t and id = :id and owner_entity_type = :owner
                                              and owner_entity_id = :i and document_type_code = :type
                                              and status in ('ACTIVE', 'PENDING_SCAN'))""")
                    .param("t", tenant).param("id", doc).param("owner", CoreDocumentTypes.WORKFLOW_INSTANCE)
                    .param("i", instanceId).param("type", CoreDocumentTypes.WORKFLOW_ATTACHMENT)
                    .query(Boolean.class).single();
            if (!ok) {
                throw ApiException.unprocessable("unknown-document", "Attachment " + doc
                        + " is not a file of this request (upload it to the request first)");
            }
        }
    }

    private static void requireComment(TaskCommand cmd, String message) {
        if (cmd.comment() == null || cmd.comment().isBlank()) {
            throw ApiException.unprocessable("comment-required", message);
        }
    }

    Set<String> allowedActions(String processTypeCode) {
        return jdbc.sql("select allowed_actions from core.process_type where process_type_code = :p")
                .param("p", processTypeCode)
                .query((rs, n) -> Set.of((String[]) rs.getArray(1).getArray())).optional().orElse(Set.of());
    }

    boolean isParticipant(UUID tenant, UUID instanceId, UUID user) {
        return jdbc.sql("""
                        select exists (select 1 from core.workflow_task where tenant_id = :t and workflow_instance_id = :i
                                          and (assignee_user_id = :u or original_assignee_user_id = :u
                                               or acted_by_user_id = :u))""")
                .param("t", tenant).param("i", instanceId).param("u", user).query(Boolean.class).single();
    }

    Instance load(UUID instanceId, boolean lock) {
        UUID tenant = TenantContext.current().tenantId();
        return jdbc.sql("""
                        select id, process_type_code, owner_module, subject_type, subject_id, subject_version,
                               requester_user_id, on_behalf_of_user_id, legal_entity_id, org_unit_id, status,
                               current_step_no, approver_chain_snapshot::text, start_context::text
                          from core.workflow_instance where tenant_id = :t and id = :id""" + (lock ? " for update" : ""))
                .param("t", tenant).param("id", instanceId)
                .query((rs, n) -> new Instance(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getObject(5, UUID.class), (Integer) rs.getObject(6),
                        rs.getObject(7, UUID.class), rs.getObject(8, UUID.class), rs.getObject(9, UUID.class),
                        rs.getObject(10, UUID.class), rs.getString(11), (Integer) rs.getObject(12),
                        json.listOfMaps(rs.getString(13)).stream().map(ResolvedStep::fromMap).toList(),
                        json.map(rs.getString(14))))
                .optional().orElseThrow(() -> ApiException.notFound("Workflow instance", instanceId));
    }

    Task task(UUID taskId) {
        return jdbc.sql("""
                        select id, workflow_instance_id, step_no, step_key, assignee_user_id, status, step_type,
                               branch_key, branch_step_no, original_assignee_user_id, delegation_id, assigned_via,
                               escalation_level
                          from core.workflow_task where tenant_id = :t and id = :id""")
                .param("t", TenantContext.current().tenantId()).param("id", taskId)
                .query((rs, n) -> new Task(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                        rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7),
                        rs.getString(8), (Integer) rs.getObject(9), rs.getObject(10, UUID.class),
                        rs.getObject(11, UUID.class), rs.getString(12),
                        rs.getObject(13) == null ? null : ((Number) rs.getObject(13)).intValue()))
                .optional().orElseThrow(() -> ApiException.notFound("Task", taskId));
    }

    /** Appends to the immutable trail (BR-CORE-061). {@code actor} null = SYSTEM. */
    void log(UUID tenant, UUID instanceId, UUID taskId, String action, UUID actor, UUID onBehalfOf,
            String from, String to, String comment, List<UUID> attachments, ClientInfo client) {
        Map<String, Object> p = new HashMap<>();
        p.put("t", tenant);
        p.put("id", Ids.newId());
        p.put("i", instanceId);
        p.put("task", taskId);
        p.put("action", action);
        p.put("type", actor == null ? "SYSTEM" : "USER");
        p.put("actor", actor);
        p.put("obo", onBehalfOf);
        p.put("from", from);
        p.put("to", to);
        p.put("comment", comment);
        p.put("docs", attachments.stream().map(UUID::toString).toArray(String[]::new));
        p.put("channel", actor == null ? "SYSTEM" : client.channel());
        p.put("ip", client.ip());
        p.put("ua", client.userAgent());
        jdbc.sql("""
                        insert into core.workflow_action_log (tenant_id, id, workflow_instance_id, workflow_task_id, action,
                               actor_type, actor_user_id, on_behalf_of_user_id, from_status, to_status, comment,
                               attachment_doc_ids, channel, client_ip, user_agent, occurred_at)
                        values (:t, :id, :i, :task, :action, :type, :actor, :obo, :from, :to, :comment,
                                cast(cast(:docs as text[]) as uuid[]), :channel, cast(:ip as inet), :ua, clock_timestamp())""")
                .params(p).update();
    }

    private boolean exists(String sql, UUID tenant, UUID id) {
        return jdbc.sql("select exists (" + sql + ")").param("t", tenant).param("id", id).query(Boolean.class).single();
    }

    private static UUID requireUser() {
        UUID user = TenantContext.current().userAccountId();
        if (user == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "no-user-account", "Approvals need a tenant user account");
        }
        return user;
    }
}
