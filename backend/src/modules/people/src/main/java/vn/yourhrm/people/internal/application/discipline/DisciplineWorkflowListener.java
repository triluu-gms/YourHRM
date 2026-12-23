package vn.yourhrm.people.internal.application.discipline;

import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.internal.application.lifecycle.LifecycleStep;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * Applies the outcome of the Core approvals of the discipline stream ({@code hr.DISCIPLINE}, and the liability / reward
 * process types once their service is registered as an {@link OutcomeHandler}); acknowledges or reports the callback.
 */
@Component
class DisciplineWorkflowListener {

    /** Applies a workflow outcome to the subject of one process type. */
    interface OutcomeHandler {

        String processTypeCode();

        Map<String, Object> apply(UUID subjectId, String outcome, UUID workflowInstanceId);

        static OutcomeHandler of(String process, TriFunction fn) {
            return new OutcomeHandler() {
                @Override
                public String processTypeCode() {
                    return process;
                }

                @Override
                public Map<String, Object> apply(UUID subjectId, String outcome, UUID workflowInstanceId) {
                    return fn.apply(subjectId, outcome, workflowInstanceId);
                }
            };
        }
    }

    @FunctionalInterface
    interface TriFunction {
        Map<String, Object> apply(UUID subjectId, String outcome, UUID workflowInstanceId);
    }

    private static final Logger log = LoggerFactory.getLogger(DisciplineWorkflowListener.class);

    private final ObjectProvider<OutcomeHandler> handlers;
    private final WorkflowService workflow;

    DisciplineWorkflowListener(ObjectProvider<OutcomeHandler> handlers, WorkflowService workflow) {
        this.handlers = handlers;
        this.workflow = workflow;
    }

    @EventListener
    void on(WorkflowCompleted e) {
        OutcomeHandler h = handlers.orderedStream().filter(x -> x.processTypeCode().equals(e.processTypeCode()))
                .findFirst().orElse(null);
        if (h == null) {
            return;
        }
        Map<String, Object> result;
        try {
            result = h.apply(e.subjectId(), e.outcome(), e.instanceId());
        } catch (RuntimeException ex) {
            log.warn("Applying {} outcome {} to {} failed: {}", e.processTypeCode(), e.outcome(), e.subjectId(),
                    ex.getMessage());
            workflow.reportCallbackFailure(e.callbackId(), ex.getMessage());
            return;
        }
        workflow.acknowledgeCallback(e.callbackId(), result);
    }

    /** The handlers and daily step of the discipline stream. */
    @Configuration(proxyBeanMethods = false)
    static class Wiring {

        @Bean
        OutcomeHandler disciplineOutcome(DisciplineService discipline) {
            return OutcomeHandler.of(DisciplineCatalogues.PROCESS_DISCIPLINE, discipline::applyOutcome);
        }

        @Bean
        OutcomeHandler liabilityOutcome(LiabilityService liabilities) {
            return OutcomeHandler.of(DisciplineCatalogues.PROCESS_LIABILITY, liabilities::applyOutcome);
        }

        @Bean
        OutcomeHandler rewardOutcome(RewardService rewards) {
            return OutcomeHandler.of(DisciplineCatalogues.PROCESS_REWARD, rewards::applyOutcome);
        }

        @Bean
        LifecycleStep disciplineExpungeStep(DisciplineService discipline) {
            return LifecycleStep.of("disciplineExpunge", 30, discipline::expungeDue);
        }
    }
}
