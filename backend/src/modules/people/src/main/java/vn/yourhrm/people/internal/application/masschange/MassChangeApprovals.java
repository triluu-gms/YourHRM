package vn.yourhrm.people.internal.application.masschange;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * Dev1 ppl-p2: outcome of a mass-change approval ({@code hr.MASS_CHANGE}). APPROVED queues the asynchronous run (it
 * starts after the People commit), REJECTED / CANCELLED closes the batch; then the callback is acknowledged.
 */
@Component
class MassChangeApprovals {

    private static final Logger log = LoggerFactory.getLogger(MassChangeApprovals.class);

    private final MassChangeService service;
    private final WorkflowService workflow;
    private final TransactionTemplate hrTx;
    private final TransactionTemplate coreTx;

    MassChangeApprovals(MassChangeService service, WorkflowService workflow,
            @Qualifier(HrDb.TX) PlatformTransactionManager hrTm, PlatformTransactionManager coreTm) {
        this.service = service;
        this.workflow = workflow;
        this.hrTx = new TransactionTemplate(hrTm);
        this.hrTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.coreTx = new TransactionTemplate(coreTm);
        this.coreTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(WorkflowCompleted e) {
        if (!MassChangeService.PROCESS_TYPE.equals(e.processTypeCode())) {
            return;
        }
        try {
            coreTx.executeWithoutResult(c -> {
                Boolean started = hrTx.execute(s -> service.onWorkflowCompleted(e.subjectId(), e.instanceId(),
                        e.outcome()));
                workflow.acknowledgeCallback(e.callbackId(), Map.of("status",
                        Boolean.TRUE.equals(started) ? "RUNNING" : "CLOSED"));
            });
        } catch (RuntimeException ex) {
            log.warn("Mass change {} could not be resolved after workflow {}", e.subjectId(), e.instanceId(), ex);
            coreTx.executeWithoutResult(s -> workflow.reportCallbackFailure(e.callbackId(),
                    ex.getClass().getSimpleName() + ": " + ex.getMessage()));
        }
    }
}
