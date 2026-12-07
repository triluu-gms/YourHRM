package vn.yourhrm.payroll.internal.application.loan;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.application.PayrollProcessTypes;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * Applies the outcome of {@code pay.LOAN_APPROVAL} (US-PAY-089) in a Payroll transaction and acknowledges the
 * callback; a failure is reported to Core for retry.
 */
@Component
class LoanWorkflowListener {

    private static final Logger log = LoggerFactory.getLogger(LoanWorkflowListener.class);

    private final LoanService loans;
    private final WorkflowService workflow;

    LoanWorkflowListener(LoanService loans, WorkflowService workflow) {
        this.loans = loans;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        if (!PayrollProcessTypes.LOAN_APPROVAL.equals(e.processTypeCode())) {
            return;
        }
        Map<String, Object> result;
        try {
            result = loans.applyOutcome(e.subjectId(), e.outcome());
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to loan {} failed: {}", e.processTypeCode(), e.outcome(), e.subjectId(),
                    ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }
}
