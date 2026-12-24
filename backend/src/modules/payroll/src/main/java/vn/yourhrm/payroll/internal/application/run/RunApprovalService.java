package vn.yourhrm.payroll.internal.application.run;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.core.api.LegalEntityProfiles;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.PayrollProcessTypes;
import vn.yourhrm.payroll.internal.application.loan.RecoveryLedger;
import vn.yourhrm.payroll.internal.application.run.RunService.ExceptionReport;
import vn.yourhrm.payroll.internal.application.run.RunService.RunView;
import vn.yourhrm.payroll.internal.application.si.SiLedgerService;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult;
import vn.yourhrm.payroll.internal.domain.run.RunLifecycle;
import vn.yourhrm.payroll.internal.domain.run.RunTypes;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.AttVersion;
import vn.yourhrm.payroll.internal.infra.run.RunStore.EmployeeRow;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.payroll.internal.infra.run.RunStore.UnlockRequest;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.HistoryEntry;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;

/**
 * Submission, approval and unlock of payroll runs (US-PAY-034..039, BR-PAY-070/071/082..084):
 * <ul>
 *   <li><b>Submit</b> (CALCULATED, FINAL, nothing blocking): the T&amp;A close holds are acquired, mirrored ACTIVE, the
 *       run is SUBMITTED (results frozen, D2) and Core's workflow {@code pay.RUN_APPROVAL} started.</li>
 *   <li><b>Outcome</b> of the workflow: APPROVED posts the run (SI history, year-to-date balances, variable inputs
 *       CONSUMED, PIT finalisation lines INCLUDED, decision P11-03) and T&amp;A locks the attendance; REJECTED releases
 *       the holds (REJECTED); WITHDRAWN / CANCELLED returns the run to CALCULATED and releases them (WITHDRAWN).</li>
 *   <li><b>Withdraw</b> by Payroll and <b>release on T&amp;A's reopen request</b> return a SUBMITTED run to CALCULATED
 *       (the latter marks it stale); the pending approval is cancelled in Core (decision P11-04).</li>
 *   <li><b>Unlock</b> of an APPROVED run: a privileged request applied only when another person approves it in
 *       {@code pay.RUN_UNLOCK} (decision P11-05); the approved results go to {@code run_result_history} first.</li>
 * </ul>
 */
@Service
public class RunApprovalService {

    private static final Logger log = LoggerFactory.getLogger(RunApprovalService.class);
    static final String SUBJECT_RUN = "payroll_run";
    static final String SUBJECT_UNLOCK = "payroll_run_unlock";

    public record UnlockView(UUID id, UUID runId, String reason, UUID requestedBy, java.time.Instant requestedAt,
            UUID workflowInstanceId, String status, UUID decidedBy, java.time.Instant decidedAt, Integer unlockSeq,
            String failure) {
    }

    private final RunStore store;
    private final RunService runs;
    private final RunHolds holds;
    private final RunSupport support;
    private final PayGroupStore groups;
    private final ProjectionStore projections;
    private final SiLedgerService si;
    private final AuthorizationService authz;
    private final ObjectProvider<WorkflowService> workflow;
    private final ObjectProvider<LegalEntityProfiles> profiles;
    private final TransactionTemplate tx;
    private final RecoveryLedger recoveries;
    private final BusinessClock clock;
    private final vn.yourhrm.payroll.internal.infra.retro.RetroStore retro;

    private final ObjectProvider<vn.yourhrm.shared.common.onboarding.GoLiveReadiness> goLive;
    // Dev2 pay-p2: a simulation is never submitted (BR-PAY-073)
    private final vn.yourhrm.payroll.internal.application.runscope.RunScopePolicy scopes;
    // Dev3 pay-p2: PIT retro supplementary 05/KK on approval (PAY-P2-18)
    private final vn.yourhrm.payroll.internal.application.pitretro.PitRetroService pitRetro;

    RunApprovalService(RunStore store, RunService runs, RunHolds holds, RunSupport support, PayGroupStore groups,
            ProjectionStore projections, SiLedgerService si, AuthorizationService authz,
            ObjectProvider<WorkflowService> workflow, ObjectProvider<LegalEntityProfiles> profiles,
            RecoveryLedger recoveries, BusinessClock clock, vn.yourhrm.payroll.internal.infra.retro.RetroStore retro,
            @Qualifier(PayDb.TX) PlatformTransactionManager payTransactionManager,
            ObjectProvider<vn.yourhrm.shared.common.onboarding.GoLiveReadiness> goLive,
            vn.yourhrm.payroll.internal.application.runscope.RunScopePolicy scopes,
            vn.yourhrm.payroll.internal.application.pitretro.PitRetroService pitRetro) {
        this.scopes = scopes;
        this.goLive = goLive;
        this.pitRetro = pitRetro;
        this.retro = retro;
        this.store = store;
        this.runs = runs;
        this.holds = holds;
        this.support = support;
        this.groups = groups;
        this.projections = projections;
        this.si = si;
        this.authz = authz;
        this.workflow = workflow;
        this.profiles = profiles;
        this.recoveries = recoveries;
        this.clock = clock;
        this.tx = new TransactionTemplate(payTransactionManager);
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    // ============================================================================================ US-PAY-034/035

    public RunView submit(UUID runId) {
        RunRow run = tx.execute(s -> runs.visible(runId, PayrollPermissions.RUN_SUBMIT, false));
        if (!RunLifecycle.CALCULATED.equals(run.status())) {
            throw ApiException.conflict("run-not-calculated", "Only a CALCULATED run can be submitted (it is "
                    + run.status() + ")");
        }
        List<String> changed = tx.execute(s -> store.changedSince(run.id(), run.payPeriodId(),
                RunTypes.inputRunType(run.runType()), run.changeCut()));
        if (changed != null && !changed.isEmpty()) {
            tx.executeWithoutResult(s -> store.inputsChanged(runId, true));
            throw ApiException.conflict("inputs-changed", changed.size() + " People or input change(s) after the"
                    + " calculation: recalculate, or defer them to retro");
        }
        tx.executeWithoutResult(s -> {
            gate(run);
            store.renewReleased(runId);
        });
        goLiveGate(run);
        List<AttVersion> versions = tx.execute(s -> store.attVersions(runId, true));
        // PAY-P2-33: re-paying a reversed month takes no new hold on the LOCKED versions the reversed run consumed
        // (the mirror inherits the hold of the reversed run that locked it)
        Map<UUID, UUID> locked = tx.execute(s -> store.versionsLockedByReversedRun(runId, run.payPeriodId()));
        Map<UUID, UUID> inherited = locked == null ? Map.of() : locked;
        List<AttVersion> toHold = versions == null ? List.of()
                : versions.stream().filter(v -> !inherited.containsKey(v.id())).toList();
        List<RunHolds.Granted> granted = holds.acquire(runId, toHold);
        RunRow submitted;
        try {
            submitted = tx.execute(s -> {
                RunRow r = runs.visible(runId, PayrollPermissions.RUN_SUBMIT, true);
                if (!RunLifecycle.CALCULATED.equals(r.status()) || r.calcSeq() != run.calcSeq()) {
                    throw ApiException.conflict("run-changed", "The run changed while it was being submitted");
                }
                for (RunHolds.Granted g : granted) {
                    store.holdAcquired(g.version().id(), g.holdId());
                }
                inherited.forEach(store::holdAcquired);
                store.submitted(runId);
                RunRow after = store.run(runId, false).orElseThrow();
                support.published(after, RunLifecycle.SUBMITTED, RunLifecycle.CALCULATED, null);
                return after;
            });
        } catch (RuntimeException e) {
            holds.undo(runId, granted);
            throw e;
        }
        StartResult started;
        try {
            started = startApproval(submitted);
        } catch (RuntimeException e) {
            log.warn("Starting the approval of run {} failed: {}", runId, e.getMessage());
            tx.executeWithoutResult(s -> {
                store.withdrawn(runId, null);
                support.published(submitted, RunLifecycle.CALCULATED, RunLifecycle.SUBMITTED, null);
            });
            holds.release(submitted, "WITHDRAWN");
            throw e instanceof ApiException a ? a
                    : ApiException.conflict("approval-not-started", "The approval could not be started: "
                            + e.getMessage());
        }
        if (started != null && started.instanceId() != null) {
            tx.executeWithoutResult(s -> store.run(runId, true).filter(r -> RunLifecycle.SUBMITTED.equals(r.status())
                    && r.approvalVersion() == submitted.approvalVersion() && r.workflowInstanceId() == null)
                    .ifPresent(r -> store.workflowInstance(runId, started.instanceId())));
        }
        return tx.execute(s -> runs.view(store.run(runId, false).orElseThrow()));
    }

    /** What must hold before a run can be submitted (409 with the first reason otherwise). */
    private void gate(RunRow r) {
        if (!RunLifecycle.CALCULATED.equals(r.status())) {
            throw ApiException.conflict("run-not-calculated", "Only a CALCULATED run can be submitted (it is "
                    + r.status() + ")");
        }
        if (!RunTypes.approvable(r.runType())) {
            throw ApiException.conflict("run-not-approvable", "A " + r.runType() + " run is never approved");
        }
        if (scopes.simulation(r.id())) {
            throw ApiException.conflict("run-simulation", "A simulation is never submitted; create a live run");
        }
        if (!"FINAL".equals(r.calcMode())) {
            throw ApiException.conflict("run-provisional", "The run was calculated before the attendance was closed;"
                    + " recalculate it");
        }
        if (r.stale()) {
            throw ApiException.conflict("run-stale", "The attendance changed (" + r.staleReason() + "); recalculate"
                    + " the run");
        }
        ExceptionReport report = runs.report(r);
        if (report.blocking()) {
            String first = report.run().stream().filter(f -> "BLOCK".equals(f.severity())).map(f -> f.code())
                    .findFirst().orElse(report.employees().stream().filter(x -> "BLOCK".equals(x.severity()))
                            .map(x -> x.code()).findFirst().orElse("employee-error"));
            throw ApiException.conflict("run-has-blocking-exceptions", "The exception report blocks the submit ("
                    + first + ")");
        }
    }

    /** SaaS go-live gate (BR-SAAS-072/089, US-SAAS-063/066): a planned legal entity pays regularly once signed off. */
    private void goLiveGate(RunRow r) {
        var g = goLive.getIfAvailable();
        if (g != null && RunTypes.REGULAR.equals(r.runType())) {
            g.regularRunBlocker(r.legalEntityId(), r.periodMonth()).ifPresent(reason -> {
                throw ApiException.conflict("go-live-blocked", reason);
            });
        }
    }

    private StartResult startApproval(RunRow r) {
        WorkflowService wf = workflow.getIfAvailable();
        if (wf == null) {
            throw ApiException.conflict("workflow-unavailable", "The approval workflow is not available");
        }
        var group = tx.execute(s -> groups.group(r.payGroupId()).orElseThrow());
        Map<String, Object> summary = new LinkedHashMap<>();
        // FE-BUG-037: the approver must see which pay group / legal entity / month the run is for
        String period = r.periodMonth().toString().substring(0, 7);
        String periodLabel = period.substring(5, 7) + "/" + period.substring(0, 4);
        summary.put("payGroupCode", group.spec().code());
        summary.put("payGroupName", group.spec().nameVi());
        LegalEntityProfiles le = profiles.getIfAvailable();
        String leCode = null;
        if (le != null) {
            try {
                leCode = le.asOf(r.legalEntityId(), r.periodMonth()).map(LegalEntityProfiles.Profile::code)
                        .orElse(null);
            } catch (RuntimeException ignored) {
                // the label is best-effort; the approval itself never depends on it
            }
        }
        if (leCode != null) {
            summary.put("legalEntityCode", leCode);
        }
        summary.put("period", period);
        summary.put("periodLabel", periodLabel);
        summary.put("runType", r.runType());
        summary.put("runNo", r.runNo());
        summary.put("subjectLabel", group.spec().code() + " – " + group.spec().nameVi() + " · " + periodLabel);
        summary.put("headcount", r.headcount() == null ? 0 : r.headcount());
        summary.put("totalNet", r.netTotal() == null ? BigDecimal.ZERO : r.netTotal());
        Map<String, Object> conditions = new LinkedHashMap<>();
        conditions.put("payGroupCode", group.spec().code());
        conditions.put("runType", r.runType());
        if (group.spec().approvalFlowCode() != null) {
            conditions.put("approvalFlowCode", group.spec().approvalFlowCode());
        }
        return wf.start(new StartRequest(PayrollProcessTypes.RUN_APPROVAL, SUBJECT_RUN, r.id(), r.approvalVersion(),
                "pay-run:" + r.id() + ":" + r.approvalVersion(), null, null, r.legalEntityId(), null, null, null,
                summary, conditions, Map.of()));
    }

    // ============================================================================================ workflow outcome

    /** The outcome of {@code pay.RUN_APPROVAL}; returns the module result for the callback. */
    Map<String, Object> runOutcome(WorkflowCompleted e) {
        RunRow run = tx.execute(s -> store.run(e.subjectId(), false).orElse(null));
        if (run == null || !RunLifecycle.SUBMITTED.equals(run.status())
                || e.subjectVersion() == null || e.subjectVersion() != run.approvalVersion()) {
            return Map.of("ignored", "the run is no longer waiting for this approval");
        }
        UUID actor = lastActor(e, "APPROVE");
        return switch (e.outcome()) {
            case "APPROVED" -> approve(run, actor == null ? user() : actor, e.instanceId());
            case "REJECTED" -> reject(run, lastActor(e, "REJECT"));
            case "WITHDRAWN", "CANCELLED" -> {
                withdraw(run, "WITHDRAWN", null);
                yield Map.of("status", RunLifecycle.CALCULATED);
            }
            default -> Map.of("ignored", "outcome " + e.outcome());
        };
    }

    private Map<String, Object> approve(RunRow submitted, UUID approver, UUID instanceId) {
        record Done(UUID eventId, List<AttVersion> held) {
        }
        Done done = tx.execute(s -> {
            RunRow run = store.run(submitted.id(), true).orElseThrow();
            if (!RunLifecycle.SUBMITTED.equals(run.status())) {
                throw new IllegalStateException("Run " + run.id() + " is " + run.status());
            }
            if (run.workflowInstanceId() == null && instanceId != null) {
                store.workflowInstance(run.id(), instanceId);
            }
            store.approved(run.id(), approver);
            post(run);
            List<AttVersion> held = store.attVersions(run.id(), true);
            UUID eventId = support.published(store.run(run.id(), false).orElseThrow(), RunLifecycle.APPROVED,
                    RunLifecycle.SUBMITTED, held);
            return new Done(eventId, held);
        });
        holds.deliver(done.eventId(), submitted.id(), RunLifecycle.APPROVED, done.held());
        return Map.of("status", RunLifecycle.APPROVED);
    }

    /** The postings of an approved run (decision P11-03). */
    @SuppressWarnings("unchecked")
    private void post(RunRow run) {
        List<EmployeeRow> employees = store.employees(run.id(), null);
        Map<UUID, RunStore.Snapshot> snapshots = store.snapshots(run.id(), run.periodMonth(), run.calcSeq(),
                employees.stream().map(EmployeeRow::employmentId).toList());
        Set<UUID> inputs = new LinkedHashSet<>();
        Set<UUID> finalisationLines = new LinkedHashSet<>();
        for (RunStore.Snapshot s : snapshots.values()) {
            Map<String, Object> header = RunSupport.header(support.payload(s.payload()));
            inputs.addAll(RunSupport.uuids(header.get("variableInputIds")));
            if (header.get("pitFinalisation") instanceof Map<?, ?> f) {
                finalisationLines.addAll(RunSupport.uuids(f.get("lineIds")));
            }
        }
        store.consumeInputs(run.id(), inputs);
        // US-PAY-086: retro items and cases paid; the origin months' SI history restated
        Map<UUID, List<Map<String, Object>>> retroByEmployment = new java.util.HashMap<>();
        for (RunStore.Snapshot s : snapshots.values()) {
            if (RunSupport.header(support.payload(s.payload())).get("retro") instanceof List<?> l) {
                retroByEmployment.put(s.employmentId(), (List<Map<String, Object>>) l);
            }
        }
        retro.paid(run.id());
        if (store.includeFinalisationLines(run.id(), finalisationLines) != finalisationLines.size()) {
            throw new IllegalStateException("A PIT finalisation adjustment of run " + run.runNo()
                    + " was settled by another run; recalculate");
        }
        store.postYtd(run.id(), run.taxMonth(), RunCalculator.YTD_LINE_CODES);
        // Dev3 pay-p2 (BR-PAY-064, PAY-P2-18): retro taxed in its origin month: supplementary 05/KK of filed periods
        pitRetro.supplements(run.id());
        // SI contribution history (US-PAY-064); the multi-contract rule is People's (US-PAY-062, decision P13-08)
        String unit = profiles.getIfAvailable() == null ? null : profiles.getIfAvailable()
                .asOf(run.legalEntityId(), run.periodMonth()).map(LegalEntityProfiles.Profile::siUnitCode)
                .orElse(null);
        for (EmployeeRow e : employees) {
            if (e.contributionsJson() == null || "ERROR".equals(e.status())) {
                continue;
            }
            CalcResult.Contribution[] cs = support.read(e.contributionsJson(), CalcResult.Contribution[].class);
            if (cs.length == 0) {
                continue;
            }
            String rule = siRule(e.employmentId(), run.periodMonth());
            si.post(new SiLedgerService.Posting(run.id(), e.id(), e.employmentId(), e.personId(), run.legalEntityId(),
                    unit, run.periodMonth(), List.of(cs), rule, run.legalPackVersion()));
        }
        for (EmployeeRow e : employees) {
            for (Map<String, Object> c : retroByEmployment.getOrDefault(e.employmentId(), List.of())) {
                if (c.get("contributions") == null || "ERROR".equals(e.status())) {
                    continue;
                }
                CalcResult.Contribution[] cs = support.read(support.json(c.get("contributions")),
                        CalcResult.Contribution[].class);
                LocalDate month = LocalDate.parse(c.get("originMonth").toString());
                si.post(new SiLedgerService.Posting(run.id(), e.id(), e.employmentId(), e.personId(),
                        run.legalEntityId(), unit, month, List.of(cs), siRule(e.employmentId(), month),
                        run.legalPackVersion()));
            }
        }
        // loans, advances and deduction orders recovered by the run (US-PAY-089..092, decision P12-05)
        LocalDate today = clock.today();
        for (EmployeeRow e : employees) {
            if (e.recoveriesJson() == null || "ERROR".equals(e.status())) {
                continue;
            }
            CalcResult.Recovery[] rs = support.read(e.recoveriesJson(), CalcResult.Recovery[].class);
            if (rs.length > 0) {
                recoveries.recordApproved(run.id(), e.employmentId(), run.periodMonth(), today, List.of(rs));
            }
        }
    }

    private Map<String, Object> reject(RunRow run, UUID actor) {
        tx.executeWithoutResult(s -> {
            store.rejected(run.id(), actor == null ? user() : actor);
            support.published(store.run(run.id(), false).orElseThrow(), RunLifecycle.REJECTED,
                    RunLifecycle.SUBMITTED, null);
        });
        holds.release(run, "REJECTED");
        return Map.of("status", RunLifecycle.REJECTED);
    }

    /** SUBMITTED back to CALCULATED and the holds released; {@code staleReason} marks the run stale. */
    private void withdraw(RunRow run, String reason, String staleReason) {
        tx.executeWithoutResult(s -> {
            RunRow locked = store.run(run.id(), true).orElseThrow();
            if (!RunLifecycle.SUBMITTED.equals(locked.status())) {
                throw ApiException.conflict("run-not-submitted", "The run is " + locked.status());
            }
            store.withdrawn(run.id(), staleReason);
            support.published(store.run(run.id(), false).orElseThrow(), RunLifecycle.CALCULATED,
                    RunLifecycle.SUBMITTED, null);
        });
        holds.release(run, reason);
    }

    /** US-PAY-036: Payroll takes a SUBMITTED run back; its pending approval is cancelled in Core. */
    public RunView withdraw(UUID runId) {
        RunRow run = tx.execute(s -> runs.visible(runId, PayrollPermissions.RUN_SUBMIT, false));
        withdraw(run, "WITHDRAWN", null);
        cancelApproval(run, "Withdrawn in Payroll");
        return tx.execute(s -> runs.view(store.run(runId, false).orElseThrow()));
    }

    /** Closes the pending approval of a run Payroll took back (Core refuses a second open instance). */
    private void cancelApproval(RunRow run, String reason) {
        WorkflowService wf = workflow.getIfAvailable();
        if (wf != null && run.workflowInstanceId() != null) {
            try {
                wf.cancelByOwner(run.workflowInstanceId(), reason);
            } catch (RuntimeException e) {
                log.warn("Cancelling the approval {} of run {} failed: {}", run.workflowInstanceId(), run.id(),
                        e.getMessage());
            }
        }
    }

    /**
     * US-PAY-037 / BR-PAY-083: T&amp;A asked to reopen a held period; Payroll agrees, releases the holds
     * (REOPEN_REQUESTED) and the run goes back to CALCULATED, stale until recalculated on the new version.
     */
    public RunView releaseForReopen(UUID runId, String note) {
        RunRow run = tx.execute(s -> runs.visible(runId, PayrollPermissions.RUN_SUBMIT, false));
        withdraw(run, "REOPEN_REQUESTED", "ATTENDANCE_REOPEN_REQUESTED" + (note == null || note.isBlank() ? ""
                : ": " + note.strip()));
        cancelApproval(run, "Attendance reopen requested");
        return tx.execute(s -> runs.view(store.run(runId, false).orElseThrow()));
    }

    // ============================================================================================ US-PAY-039 unlock

    public UnlockView requestUnlock(UUID runId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("unlock-reason-required", "A reason is required to unlock a run");
        }
        record Requested(RunRow run, UUID requestId) {
        }
        Requested req = tx.execute(s -> {
            RunRow run = runs.visible(runId, PayrollPermissions.RUN_UNLOCK, true);
            if (!RunLifecycle.APPROVED.equals(run.status())) {
                throw ApiException.conflict("run-not-unlockable", "Only an APPROVED run can be unlocked (a "
                        + run.status() + " run is reversed, P2)");
            }
            try {
                return new Requested(run, store.insertUnlockRequest(runId, reason.strip()));
            } catch (DuplicateKeyException e) {
                throw ApiException.conflict("unlock-pending", "An unlock of this run is already waiting for"
                        + " approval");
            }
        });
        WorkflowService wf = workflow.getIfAvailable();
        try {
            if (wf == null) {
                throw ApiException.conflict("workflow-unavailable", "The approval workflow is not available");
            }
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("runNo", req.run().runNo());
            summary.put("period", req.run().periodMonth().toString().substring(0, 7));
            summary.put("runType", req.run().runType());
            summary.put("reason", reason.strip());
            StartResult started = wf.start(new StartRequest(PayrollProcessTypes.RUN_UNLOCK, SUBJECT_UNLOCK,
                    req.requestId(), 1, "pay-run-unlock:" + req.requestId(), null, null, req.run().legalEntityId(),
                    null, null, null, summary, Map.of("runType", req.run().runType()), Map.of()));
            if (started != null && started.instanceId() != null) {
                tx.executeWithoutResult(s -> store.unlockRequest(req.requestId(), true)
                        .filter(u -> u.workflowInstanceId() == null)
                        .ifPresent(u -> store.unlockRequestWorkflow(u.id(), started.instanceId())));
            }
        } catch (RuntimeException e) {
            tx.executeWithoutResult(s -> store.unlockRequestDecided(req.requestId(), "FAILED", null, null,
                    String.valueOf(e.getMessage())));
            throw e instanceof ApiException a ? a
                    : ApiException.conflict("approval-not-started", "The approval could not be started: "
                            + e.getMessage());
        }
        return tx.execute(s -> unlockView(store.unlockRequest(req.requestId(), false).orElseThrow()));
    }

    public List<UnlockView> unlockRequests(UUID runId) {
        return tx.execute(s -> {
            runs.visible(runId, PayrollPermissions.RUN_VIEW, false);
            return store.unlockRequests(runId).stream().map(RunApprovalService::unlockView).toList();
        });
    }

    /** The outcome of {@code pay.RUN_UNLOCK}. */
    Map<String, Object> unlockOutcome(WorkflowCompleted e) {
        UnlockRequest request = tx.execute(s -> store.unlockRequest(e.subjectId(), false).orElse(null));
        if (request == null || !"PENDING".equals(request.status())) {
            return Map.of("ignored", "the unlock request is not pending");
        }
        if (!"APPROVED".equals(e.outcome())) {
            String status = "REJECTED".equals(e.outcome()) ? "REJECTED" : "WITHDRAWN";
            tx.executeWithoutResult(s -> store.unlockRequestDecided(request.id(), status, lastActor(e, "REJECT"), null,
                    null));
            return Map.of("status", status);
        }
        UUID approver = lastActor(e, "APPROVE");
        if (approver == null || approver.equals(request.requestedBy())) {
            tx.executeWithoutResult(s -> store.unlockRequestDecided(request.id(), "FAILED", approver, null,
                    "The unlock needs a second approver other than the requester"));
            return Map.of("status", "FAILED", "reason", "four-eyes");
        }
        record Done(UUID eventId, List<AttVersion> held, int seq) {
        }
        Done done = tx.execute(s -> {
            store.unlockRequest(request.id(), true);
            RunRow run = store.run(request.runId(), true).orElseThrow();
            if (!RunLifecycle.APPROVED.equals(run.status())) {
                store.unlockRequestDecided(request.id(), "FAILED", approver, null, "The run is " + run.status());
                return null;
            }
            List<AttVersion> held = store.attVersions(run.id(), true).stream()
                    .filter(v -> "ACTIVE".equals(v.holdStatus()) || "CONSUMED".equals(v.holdStatus())).toList();
            int seq = store.unlock(run, request.reason(), request.requestedBy(), approver, e.instanceId());
            store.holdsReleased(run.id(), null, "UNLOCKED");
            store.deleteYtd(run.id());
            store.restoreInputs(run.id());
            recoveries.reverseRun(run.id());
            store.restoreFinalisationLines(run.id());
            // US-PAY-085: open retro cases against this run are void (it is recalculated as known now)
            retro.cancelForOrigin(run.id(), "Origin run unlocked");
            retro.unpaid(run.id());
            store.unlockRequestDecided(request.id(), "APPLIED", approver, seq, null);
            UUID eventId = support.published(store.run(run.id(), false).orElseThrow(), RunLifecycle.UNLOCKED,
                    RunLifecycle.APPROVED, held);
            return new Done(eventId, held, seq);
        });
        if (done == null) {
            return Map.of("status", "FAILED");
        }
        holds.deliver(done.eventId(), request.runId(), RunLifecycle.UNLOCKED, done.held());
        return Map.of("status", "APPLIED", "unlockSeq", done.seq());
    }

    static UnlockView unlockView(UnlockRequest u) {
        return new UnlockView(u.id(), u.runId(), u.reason(), u.requestedBy(), u.requestedAt(), u.workflowInstanceId(),
                u.status(), u.decidedBy(), u.decidedAt(), u.unlockSeq(), u.failure());
    }

    private static UUID lastActor(WorkflowCompleted e, String action) {
        UUID actor = null;
        if (e.history() != null) {
            for (HistoryEntry h : e.history()) {
                if (action.equals(h.action()) && h.actorUserId() != null) {
                    actor = h.actorUserId();
                }
            }
        }
        return actor;
    }

    /**
     * The {@code si_contribution.rule_applied} of a month: the basis rule People gave the SI participation that covers
     * the month (US-PAY-062); SINGLE when there is none or People gave no rule (decision P13-08).
     */
    private String siRule(UUID employmentId, LocalDate month) {
        LocalDate end = month.withDayOfMonth(month.lengthOfMonth());
        return projections.participations(employmentId, month, end).stream()
                .filter(p -> "SI".equals(p.insuranceType()) && p.basisRule() != null)
                .reduce((a, b) -> b).map(ProjectionStore.Participation::ruleApplied).orElse("SINGLE");
    }
}
