package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.CoreEvents;
import vn.yourhrm.core.api.OrgRestructured;
import vn.yourhrm.core.internal.application.ApproverChainResolver.ResolvedBranch;
import vn.yourhrm.core.internal.application.ApproverChainResolver.ResolvedStep;
import vn.yourhrm.core.internal.application.WorkflowEngine.ClientInfo;
import vn.yourhrm.core.internal.application.WorkflowEngine.Instance;
import vn.yourhrm.core.internal.infra.CoreJson;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.StepTemplate;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * Approver re-resolution when the organisation changes (BR-CORE-058). The chain snapshotted at submit stays the
 * record; when a definition version says {@code reresolve_on_org_change} (the tenant's choice per definition), open
 * instances whose org unit lies in a changed subtree are resolved again with today's organisation:
 * <ul>
 *   <li>steps already passed keep their snapshot;</li>
 *   <li>the open slots of the current step whose resolved approvers changed get new tasks (the old pending ones are
 *       cancelled); tasks moved by hand (REASSIGN / ESCALATION) are left alone;</li>
 *   <li>later steps take the new resolution; the snapshot is rewritten and the trail gets RERESOLVE.</li>
 * </ul>
 * A re-resolution that cannot find approvers (fallback FAIL) leaves the instance unchanged and says so in the trail.
 * Triggered once after the commit of a transaction that published {@link CoreEvents.OrgUnitChanged} (P1 org edits)
 * or {@link OrgRestructured} ({@code core.ReorgActivated}, reorg package activation of Phase 2).
 */
@Service
public class WorkflowReresolutionService {

    private static final Logger log = LoggerFactory.getLogger(WorkflowReresolutionService.class);

    private final JdbcClient jdbc;
    private final CoreJson json;
    private final WorkflowEngine engine;
    private final ApproverChainResolver resolver;
    private final BusinessClock clock;
    private final TransactionTemplate tx;

    public WorkflowReresolutionService(JdbcClient jdbc, CoreJson json, WorkflowEngine engine,
            ApproverChainResolver resolver, BusinessClock clock,
            PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.json = json;
        this.engine = engine;
        this.resolver = resolver;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Result of one instance: CHANGED, UNCHANGED or FAILED (with the reason). */
    public record Outcome(UUID instanceId, String result, String detail) {
    }

    /**
     * Org units changed in one transaction, re-resolved once after its commit. Kept as the transaction's
     * synchronization (suspended with it by REQUIRES_NEW, unlike a bound resource).
     */
    private final class Batch implements TransactionSynchronization {
        final UUID tenantId;
        final UUID userId;
        final Set<UUID> units = new LinkedHashSet<>();
        final List<String> reasons = new ArrayList<>();

        Batch(UUID tenantId, UUID userId) {
            this.tenantId = tenantId;
            this.userId = userId;
        }

        @Override
        public void afterCompletion(int status) {
            if (status == STATUS_COMMITTED) {
                run(this);
            }
        }
    }

    /**
     * A P1 org edit or one unit of a reorg package activation. The units are collected per transaction and
     * re-resolved once after commit, so a package that changes many units does one pass (with the package as the
     * reason, see {@link #on(OrgRestructured)}). Nothing happens when the transaction rolls back (simulation).
     */
    @EventListener
    void on(CoreEvents.OrgUnitChanged e) {
        if (e.effectiveFrom() != null && e.effectiveFrom().isAfter(clock.today())) {
            return; // a future change is applied by the daily effective-date event
        }
        Batch b = batch(e.tenantId());
        if (b == null) {
            return;
        }
        b.units.add(e.orgUnitId());
        if (e.movedUnits() != null) {
            b.units.addAll(e.movedUnits());
        }
        if (b.reasons.isEmpty()) {
            b.reasons.add("Org unit " + e.orgUnitId() + " " + e.change());
        }
    }

    /**
     * {@code core.ReorgActivated} (BR-CORE-014/015/058): every unit the package created, moved, changed the manager
     * of or mapped closed units to is re-resolved after the activation commits, in the same single pass as the
     * package's own {@link CoreEvents.OrgUnitChanged} events. Closed units have no version today, so requests still
     * filed on them are not found here (People moves the people, the requester resubmits).
     */
    @EventListener
    void on(OrgRestructured e) {
        if (e.effectiveDate().isAfter(clock.today())) {
            return;
        }
        Batch b = batch(e.tenantId());
        if (b == null) {
            return;
        }
        b.units.addAll(e.affectedOrgUnitIds());
        b.units.addAll(e.createdOrgUnitIds());
        b.units.addAll(e.movedOrgUnitIds());
        b.units.addAll(e.managerChangedOrgUnitIds());
        e.unitMappings().stream().map(OrgRestructured.UnitMapping::toOrgUnitId).filter(Objects::nonNull)
                .forEach(b.units::add);
        b.reasons.clear();
        b.reasons.add("Reorg package " + e.packageCode() + " activated");
    }

    /** The batch of the current transaction (registered for after commit on first use), or null without one. */
    private Batch batch(UUID tenantId) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return null; // like an after-commit listener: no transaction, no trigger
        }
        for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
            if (sync instanceof Batch b) {
                return b;
            }
        }
        Batch created = new Batch(tenantId, TenantContext.optional().map(TenantContext::userAccountId).orElse(null));
        TransactionSynchronizationManager.registerSynchronization(created);
        return created;
    }

    private void run(Batch b) {
        try {
            TenantContext.runWith(new TenantContext(b.tenantId, b.userId, "workflow-reresolution", null, null),
                    () -> onOrgRestructured(b.units, String.join("; ", b.reasons)));
        } catch (RuntimeException ex) {
            log.warn("Approver re-resolution after org change of {} failed: {}", b.units, ex.toString());
        }
    }

    /**
     * Re-resolves the open instances of the bound tenant whose org unit is one of {@code orgUnitIds} or below them
     * and whose definition version asks for it. Each instance in its own transaction.
     */
    public List<Outcome> onOrgRestructured(Collection<UUID> orgUnitIds, String reason) {
        if (orgUnitIds.isEmpty()) {
            return List.of();
        }
        UUID tenant = TenantContext.current().tenantId();
        LocalDate today = clock.today();
        List<UUID> instances = tx.execute(s -> jdbc.sql("""
                        select distinct i.id from core.workflow_instance i
                          join core.workflow_definition_version v
                            on v.tenant_id = i.tenant_id and v.id = i.definition_version_id
                          join core.org_unit_version u
                            on u.tenant_id = i.tenant_id and u.org_unit_id = i.org_unit_id
                           and u.valid_during @> cast(:d as date)
                         where i.tenant_id = :t and i.status in ('IN_PROGRESS', 'INFO_REQUESTED')
                           and v.reresolve_on_org_change
                           and exists (select 1 from core.org_unit_version a
                                        where a.tenant_id = u.tenant_id and a.org_unit_id in (:units)
                                          and a.valid_during @> cast(:d as date) and u.path <@ a.path)""")
                .param("t", tenant).param("d", today).param("units", List.copyOf(orgUnitIds))
                .query(UUID.class).list());
        List<Outcome> out = new ArrayList<>();
        for (UUID id : instances == null ? List.<UUID>of() : instances) {
            try {
                out.add(tx.execute(s -> reresolve(id, reason)));
            } catch (RuntimeException e) {
                log.warn("Approver re-resolution of instance {} failed: {}", id, e.toString());
                out.add(new Outcome(id, "FAILED", e.getMessage()));
            }
        }
        return out;
    }

    /** Re-resolves one open instance now (workflow console, or the org-change trigger). */
    @Transactional
    public Outcome reresolve(UUID instanceId, String reason) {
        UUID tenant = TenantContext.current().tenantId();
        Instance inst = engine.load(instanceId, true);
        if (!WorkflowEngine.OPEN.contains(inst.status()) || inst.currentStep() == null) {
            return new Outcome(instanceId, "UNCHANGED", "the request is " + inst.status());
        }
        record Def(String steps, String fallback) {
        }
        Def def = jdbc.sql("""
                        select v.steps::text, v.on_resolver_failure from core.workflow_instance i
                          join core.workflow_definition_version v on v.tenant_id = i.tenant_id and v.id = i.definition_version_id
                         where i.tenant_id = :t and i.id = :i""")
                .param("t", tenant).param("i", instanceId)
                .query((rs, n) -> new Def(rs.getString(1), rs.getString(2))).single();
        List<StepTemplate> steps = json.steps(def.steps());
        List<ResolvedStep> fresh;
        try {
            fresh = resolver.resolve(steps, def.fallback(), request(inst), inst.requester(), clock.today());
        } catch (ApiException e) {
            engine.log(tenant, inst.id(), null, "RERESOLVE", null, null, inst.status(), inst.status(),
                    "Re-resolution failed (" + reason + "): " + e.getMessage(), List.of(), ClientInfo.api());
            return new Outcome(instanceId, "FAILED", e.getMessage());
        }
        int current = inst.currentStep();
        List<ResolvedStep> merged = new ArrayList<>();
        for (int i = 0; i < inst.chain().size(); i++) {
            merged.add(i + 1 < current ? inst.chain().get(i) : fresh.get(i));
        }
        List<String> changes = new ArrayList<>();
        ResolvedStep oldStep = inst.step(current);
        ResolvedStep newStep = merged.get(current - 1);
        // the open slots of the current step
        record Open(String branchKey, Integer branchStepNo) {
        }
        List<Open> open = jdbc.sql("""
                        select distinct branch_key, branch_step_no from core.workflow_task
                         where tenant_id = :t and workflow_instance_id = :i and step_no = :n and status = 'PENDING'
                           and step_type <> 'FYI'""")
                .param("t", tenant).param("i", instanceId).param("n", current)
                .query((rs, n) -> new Open(rs.getString(1), (Integer) rs.getObject(2))).list();
        Instance updated = withChain(inst, merged);
        for (Open o : open) {
            ResolvedStep oldSlot = slot(oldStep, o.branchKey(), o.branchStepNo());
            ResolvedStep newSlot = slot(newStep, o.branchKey(), o.branchStepNo());
            if (newSlot == null || Objects.equals(oldSlot == null ? null : oldSlot.approvers(), newSlot.approvers())) {
                continue;
            }
            List<UUID> manual = jdbc.sql("""
                            select assignee_user_id from core.workflow_task
                             where tenant_id = :t and workflow_instance_id = :i and step_no = :n and status = 'PENDING'
                               and branch_key is not distinct from :b and branch_step_no is not distinct from :bn
                               and assigned_via in ('REASSIGN', 'ESCALATION')""")
                    .param("t", tenant).param("i", instanceId).param("n", current).param("b", o.branchKey())
                    .param("bn", o.branchStepNo()).query(UUID.class).list();
            if (!manual.isEmpty()) {
                changes.add(label(newStep, o.branchKey(), o.branchStepNo()) + " kept (moved by hand)");
                continue;
            }
            jdbc.sql("""
                            update core.workflow_task set status = 'CANCELLED', version = version + 1
                             where tenant_id = :t and workflow_instance_id = :i and step_no = :n and status = 'PENDING'
                               and branch_key is not distinct from :b and branch_step_no is not distinct from :bn""")
                    .param("t", tenant).param("i", instanceId).param("n", current).param("b", o.branchKey())
                    .param("bn", o.branchStepNo()).update();
            if (newSlot.skipped()) {
                changes.add(label(newStep, o.branchKey(), o.branchStepNo()) + " now skipped");
                continue;
            }
            engine.openSlot(updated, current, newStep.stepKey(), newSlot, o.branchKey(), o.branchStepNo());
            changes.add(label(newStep, o.branchKey(), o.branchStepNo()) + ": " + (oldSlot == null ? List.of() : oldSlot.approvers()) + " -> "
                    + newSlot.approvers());
        }
        boolean later = !sameApprovers(inst.chain().subList(current, inst.chain().size()),
                merged.subList(current, merged.size()));
        if (changes.isEmpty() && !later) {
            return new Outcome(instanceId, "UNCHANGED", "same approvers");
        }
        jdbc.sql("""
                        update core.workflow_instance set approver_chain_snapshot = cast(:c as jsonb), version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("c", json.write(merged.stream().map(ResolvedStep::toMap).toList())).param("t", tenant)
                .param("id", instanceId).update();
        if (later) {
            changes.add("later steps re-resolved");
        }
        engine.log(tenant, inst.id(), null, "RERESOLVE", TenantContext.current().userAccountId(), null, inst.status(),
                inst.status(), "Approvers re-resolved (" + reason + "): " + String.join("; ", changes), List.of(),
                ClientInfo.api());
        // a current step that lost every blocking task (now skipped) moves on
        if (pendingBlocking(instanceId, current) == 0) {
            engine.startStepFrom(engine.load(instanceId, false), current + 1);
        }
        return new Outcome(instanceId, "CHANGED", String.join("; ", changes));
    }

    private int pendingBlocking(UUID instanceId, int stepNo) {
        return jdbc.sql("""
                        select count(*) from core.workflow_task where tenant_id = :t and workflow_instance_id = :i
                           and step_no = :n and status = 'PENDING' and step_type <> 'FYI'""")
                .param("t", TenantContext.current().tenantId()).param("i", instanceId).param("n", stepNo)
                .query(Integer.class).single();
    }

    private static ResolvedStep slot(ResolvedStep step, String branchKey, Integer branchStepNo) {
        if (branchKey == null) {
            return step;
        }
        return step.branch(branchKey).filter(b -> branchStepNo != null && branchStepNo <= b.steps().size())
                .map(b -> b.steps().get(branchStepNo - 1)).orElse(null);
    }

    private static String label(ResolvedStep step, String branchKey, Integer branchStepNo) {
        return "step " + step.stepKey() + (branchKey == null ? "" : " branch " + branchKey + "/" + branchStepNo);
    }

    private static boolean sameApprovers(List<ResolvedStep> a, List<ResolvedStep> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!flatten(a.get(i)).equals(flatten(b.get(i)))) {
                return false;
            }
        }
        return true;
    }

    private static Map<String, Object> flatten(ResolvedStep s) {
        Map<String, Object> m = new HashMap<>();
        m.put("a", s.approvers());
        m.put("v", s.skipped());
        for (ResolvedBranch b : s.branches()) {
            m.put(b.branchKey(), b.steps().stream().map(x -> x.approvers() + ":" + x.skipped()).toList());
        }
        return m;
    }

    private static Instance withChain(Instance i, List<ResolvedStep> chain) {
        return new Instance(i.id(), i.processTypeCode(), i.ownerModule(), i.subjectType(), i.subjectId(),
                i.subjectVersion(), i.requester(), i.onBehalfOf(), i.legalEntityId(), i.orgUnitId(), i.status(),
                i.currentStep(), chain, i.startContext());
    }

    /** The start request rebuilt from the instance and its start context. */
    @SuppressWarnings("unchecked")
    private static StartRequest request(Instance i) {
        Map<String, Object> ctx = i.startContext();
        Map<String, Object> values = ctx.get("conditionValues") instanceof Map<?, ?> m ? (Map<String, Object>) m
                : Map.of();
        Map<String, UUID> picks = new HashMap<>();
        if (ctx.get("pickedApprovers") instanceof Map<?, ?> m) {
            m.forEach((k, v) -> picks.put(String.valueOf(k), UUID.fromString(String.valueOf(v))));
        }
        return new StartRequest(i.processTypeCode(), i.subjectType(), i.subjectId(), i.subjectVersion(),
                "reresolve", i.onBehalfOf(), null, i.legalEntityId(), i.orgUnitId(), uuid(ctx.get("locationId")),
                uuid(ctx.get("employeeCategoryId")), Map.of(), values, picks);
    }

    private static UUID uuid(Object o) {
        return o == null ? null : UUID.fromString(String.valueOf(o));
    }
}
