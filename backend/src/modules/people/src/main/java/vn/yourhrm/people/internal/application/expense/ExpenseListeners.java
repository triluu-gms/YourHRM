package vn.yourhrm.people.internal.application.expense;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.SeparationEvents.TerminationScheduled;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * Expense reactions: approvals of cash advances and expense claims, and the termination (open advances with consent
 * are deducted in the final settlement, BR-PPL-112 / OUT-29), in the transaction that schedules it.
 */
@Component
class ExpenseListeners {

    private static final Logger log = LoggerFactory.getLogger(ExpenseListeners.class);

    private final CashAdvanceService advances;
    private final ExpenseClaimService claims;
    private final WorkflowService workflow;

    ExpenseListeners(CashAdvanceService advances, ExpenseClaimService claims, WorkflowService workflow) {
        this.advances = advances;
        this.claims = claims;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        boolean advance = ExpenseCatalogues.PROCESS_ADVANCE.equals(e.processTypeCode());
        if (!advance && !ExpenseCatalogues.PROCESS_CLAIM.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = advance ? advances.applyOutcome(e.subjectId(), e.outcome())
                    : claims.applyOutcome(e.subjectId(), e.outcome());
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to {} failed: {}", e.processTypeCode(), e.outcome(), e.subjectId(),
                    ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }

    @EventListener
    @HrTransactional
    void on(TerminationScheduled e) {
        advances.onTerminationScheduled(e.employmentId(), e.terminationDate());
    }
}
