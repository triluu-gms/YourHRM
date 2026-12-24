package vn.yourhrm.payroll.internal.application.reversal;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.PayrollRunStatusChanged;
import vn.yourhrm.payroll.internal.application.loan.RecoveryLedger;
import vn.yourhrm.payroll.internal.application.run.RunAccess;
import vn.yourhrm.payroll.internal.application.runscope.RunScopePolicy;
import vn.yourhrm.payroll.internal.application.si.SiLedgerService;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.domain.reversal.Reversals;
import vn.yourhrm.payroll.internal.domain.run.RunLifecycle;
import vn.yourhrm.payroll.internal.domain.run.RunResults;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.PayOutbox;
import vn.yourhrm.payroll.internal.infra.retro.RetroStore;
import vn.yourhrm.payroll.internal.infra.reversal.ReversalStore;
import vn.yourhrm.payroll.internal.infra.reversal.ReversalStore.Request;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.HistoryEntry;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;

/**
 * The reversal of a PAID or CLOSED run (BR-PAY-079, Payroll P2 Dev2; rules in {@link Reversals}): the request with a
 * reason, its second approval in Core's workflow {@code pay.RUN_REVERSAL} (the requester never decides) and, once
 * approved, the reversal run created, approved and posted and the original REVERSED, in one Payroll transaction.
 * Nothing is deleted. The shared run code is not changed: the reversal reuses {@link RunStore}'s lifecycle updates and
 * year-to-date posting, the SI ledger, the recovery ledger and the retro store.
 */
@Service
public class ReversalService {

    private static final Logger log = LoggerFactory.getLogger(ReversalService.class);
    static final String SUBJECT = "payroll_run_reversal";

    /** Line codes kept as year-to-date balances besides the run totals (as {@code RunCalculator.YTD_LINE_CODES}). */
    static final List<String> YTD_LINE_CODES = List.of(KernelCodes.SI_EE, KernelCodes.HI_EE, KernelCodes.UI_EE,
            KernelCodes.TU_EE, RunResults.PIT_FINALISATION);

    public record ReversalView(UUID id, UUID originalRunId, String originalRunNo, UUID reversalRunId, String reason,
            UUID requestedBy, Instant requestedAt, UUID workflowInstanceId, String status, UUID decidedBy,
            Instant decidedAt, String failure) {
    }

    private final ReversalStore store;
    private final RunStore runs;
    private final RunAccess access;
    private final RunScopePolicy scopes;
    private final SiLedgerService si;
    private final RecoveryLedger recoveries;
    private final RetroStore retro;
    private final PayOutbox outbox;
    private final ObjectProvider<WorkflowService> workflow;
    private final TransactionTemplate tx;
    private final BusinessClock clock;

    ReversalService(ReversalStore store, RunStore runs, RunAccess access, RunScopePolicy scopes, SiLedgerService si,
            RecoveryLedger recoveries, RetroStore retro, PayOutbox outbox, ObjectProvider<WorkflowService> workflow,
            @Qualifier(PayDb.TX) PlatformTransactionManager payTransactionManager, BusinessClock clock) {
        this.clock = clock;
        this.store = store;
        this.runs = runs;
        this.access = access;
        this.scopes = scopes;
        this.si = si;
        this.recoveries = recoveries;
        this.retro = retro;
        this.outbox = outbox;
        this.workflow = workflow;
        this.tx = new TransactionTemplate(payTransactionManager);
    }

    /** Asks for the reversal of a PAID / CLOSED run; the approval is started in Core. */
    public ReversalView request(UUID runId, String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reversal-reason-required", "A reason is required to reverse a run");
        }
        record Requested(RunRow run, UUID id) {
        }
        Requested req = tx.execute(s -> {
            RunRow run = access.visible(runId, PayrollPermissions.RUN_REVERSE, true);
            String refusal = Reversals.refusal(run.runType(), run.subtypeCode(), run.status(),
                    scopes.simulation(run.id()));
            if (refusal != null) {
                throw ApiException.conflict(refusal, "A " + run.status() + " " + run.runType()
                        + " run cannot be reversed; only a PAID or CLOSED run is");
            }
            try {
                return new Requested(run, store.insert(run.id(), run.legalEntityId(), reason.strip()));
            } catch (DuplicateKeyException e) {
                throw ApiException.conflict("reversal-pending", "The run already has a pending or applied reversal");
            }
        });
        try {
            WorkflowService wf = workflow.getIfAvailable();
            if (wf == null) {
                throw ApiException.conflict("workflow-unavailable", "The approval workflow is not available");
            }
            Map<String, Object> summary = new LinkedHashMap<>();
            summary.put("runNo", req.run().runNo());
            summary.put("period", req.run().periodMonth().toString().substring(0, 7));
            summary.put("runType", req.run().runType());
            summary.put("status", req.run().status());
            summary.put("reason", reason.strip());
            StartResult started = wf.start(new StartRequest(ReversalCatalogue.RUN_REVERSAL, SUBJECT, req.id(), 1,
                    "pay-run-reversal:" + req.id(), null, null, req.run().legalEntityId(), null, null, null, summary,
                    Map.of("runType", req.run().runType()), Map.of()));
            if (started != null && started.instanceId() != null) {
                tx.executeWithoutResult(s -> store.workflow(req.id(), started.instanceId()));
            }
        } catch (RuntimeException e) {
            tx.executeWithoutResult(s -> store.decided(req.id(), Reversals.FAILED, null, null,
                    String.valueOf(e.getMessage())));
            throw e instanceof ApiException a ? a
                    : ApiException.conflict("approval-not-started", "The approval could not be started: "
                            + e.getMessage());
        }
        return tx.execute(s -> view(store.find(req.id(), false).orElseThrow()));
    }

    public List<ReversalView> list(UUID runId) {
        return tx.execute(s -> {
            access.visible(runId, PayrollPermissions.RUN_VIEW, false);
            return store.ofRun(runId).stream().map(this::view).toList();
        });
    }

    /** The requester (or anyone allowed to request) takes a PENDING request back; its approval is cancelled. */
    public ReversalView withdraw(UUID runId, UUID requestId) {
        Request r = tx.execute(s -> {
            access.visible(runId, PayrollPermissions.RUN_REVERSE, false);
            Request found = store.find(requestId, true).filter(x -> x.originalRunId().equals(runId))
                    .orElseThrow(() -> ApiException.notFound("run reversal", requestId));
            if (store.decided(found.id(), Reversals.WITHDRAWN, null, null, null) != 1) {
                throw ApiException.conflict("reversal-not-pending", "The reversal is " + found.status());
            }
            return found;
        });
        WorkflowService wf = workflow.getIfAvailable();
        if (wf != null && r.workflowInstanceId() != null) {
            try {
                wf.cancelByOwner(r.workflowInstanceId(), "Reversal withdrawn in Payroll");
            } catch (RuntimeException e) {
                log.warn("Cancelling the approval {} of reversal {} failed: {}", r.workflowInstanceId(), r.id(),
                        e.getMessage());
            }
        }
        return tx.execute(s -> view(store.find(requestId, false).orElseThrow()));
    }

    /** The outcome of {@code pay.RUN_REVERSAL}; returns the module result for the callback. */
    Map<String, Object> outcome(WorkflowCompleted e) {
        Request request = tx.execute(s -> store.find(e.subjectId(), false).orElse(null));
        if (request == null || !Reversals.PENDING.equals(request.status())) {
            return Map.of("ignored", "the reversal request is not pending");
        }
        if (!"APPROVED".equals(e.outcome())) {
            String status = "REJECTED".equals(e.outcome()) ? Reversals.REJECTED : Reversals.WITHDRAWN;
            UUID actor = lastActor(e, "REJECT");
            tx.executeWithoutResult(s -> store.decided(request.id(), status, actor, null, null));
            return Map.of("status", status);
        }
        UUID approver = lastActor(e, "APPROVE");
        if (!Reversals.fourEyes(request.requestedBy(), approver)) {
            tx.executeWithoutResult(s -> store.decided(request.id(), Reversals.FAILED, null, null,
                    "The reversal needs a second approver other than the requester"));
            return Map.of("status", Reversals.FAILED, "reason", "four-eyes");
        }
        UUID reversalRun = tx.execute(s -> apply(request, approver));
        if (reversalRun == null) {
            return Map.of("status", Reversals.FAILED);
        }
        return Map.of("status", Reversals.APPLIED, "reversalRunId", reversalRun.toString());
    }

    /** Inside the Payroll transaction: the reversal run created, approved and posted, the original REVERSED. */
    private UUID apply(Request request, UUID approver) {
        store.find(request.id(), true);
        RunRow original = runs.run(request.originalRunId(), true).orElseThrow();
        String refusal = Reversals.refusal(original.runType(), original.subtypeCode(), original.status(),
                scopes.simulation(original.id()));
        if (refusal != null) {
            store.decided(request.id(), Reversals.FAILED, approver, null, "The run is " + original.status());
            return null;
        }
        // PAY-P2-10: the reversal is taxed in its own month (the month it is applied, never before the original's)
        LocalDate taxMonth = Reversals.taxMonth(original.taxMonth(), clock.today());
        UUID id = store.insertReversalRun(original.id(), Reversals.runNo(original.runNo()), taxMonth);
        store.copyNegated(original.id(), id);
        store.copyNegatedPit(original.id(), id, taxMonth);
        runs.calculated(id);
        runs.submitted(id);
        runs.approved(id, approver);
        // PAY-P2-12: no money moves, so the reversal run is PAID at once (no bank file: files need APPROVED; no
        // payslip: PayslipService skips reversal runs); the original's payslips are labelled reversed
        runs.paid(id, OffsetDateTime.now());
        // postings (PAY-P2-10): opposite year-to-date rows and negative PIT rows in the reversal's month; the original
        // stays REVERSED in the month-cumulative PIT and the filed 05/KK (PitStore.FROZEN), the reversal's PAID rows
        // offset it in the month of the reversal, so no supplementary return is needed for the original's month
        runs.postYtd(id, taxMonth, YTD_LINE_CODES);
        si.reverseRun(original.id());
        recoveries.reverseRun(original.id());
        runs.restoreInputs(original.id());
        runs.restoreFinalisationLines(original.id());
        retro.cancelForOrigin(original.id(), "Origin run reversed");
        // PAY-P2-11: what the original paid as retro is pending again, paid once by the next paying run
        retro.reopenPaidBy(original.id(), id, Reversals.runNo(original.runNo()));
        String previous = original.status();
        store.reversed(original.id());
        store.decided(request.id(), Reversals.APPLIED, approver, id, null);
        RunRow reversal = runs.run(id, false).orElseThrow();
        publish(reversal, RunLifecycle.APPROVED, null);
        publish(reversal, RunLifecycle.PAID, RunLifecycle.APPROVED);
        publish(runs.run(original.id(), false).orElseThrow(), RunLifecycle.REVERSED, previous);
        return id;
    }

    private void publish(RunRow run, String status, String previous) {
        outbox.publish(new PayrollRunStatusChanged(TenantContext.current().tenantId(), run.legalEntityId(), run.id(),
                run.runNo(), run.payGroupId(), run.payPeriodId(), run.periodMonth(), run.runType(), status, previous,
                List.of()));
    }

    private ReversalView view(Request r) {
        String runNo = runs.run(r.originalRunId(), false).map(RunRow::runNo).orElse(null);
        return new ReversalView(r.id(), r.originalRunId(), runNo, r.reversalRunId(), r.reason(), r.requestedBy(),
                r.requestedAt(), r.workflowInstanceId(), r.status(), r.decidedBy(), r.decidedAt(), r.failure());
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
}
