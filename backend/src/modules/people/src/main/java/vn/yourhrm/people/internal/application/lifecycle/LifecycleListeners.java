package vn.yourhrm.people.internal.application.lifecycle;

import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.people.api.AssignmentEvents.AssignmentChanged;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.HireCancelled;
import vn.yourhrm.people.api.SeparationEvents.TerminationCancelled;
import vn.yourhrm.people.api.SeparationEvents.TerminationScheduled;
import vn.yourhrm.people.internal.application.checklist.ChecklistService;
import vn.yourhrm.people.internal.application.offboarding.OffboardingService;
import vn.yourhrm.people.internal.application.offboarding.PostSeparationService;
import vn.yourhrm.people.internal.infra.HrDb;

/**
 * Lifecycle hooks of the checklist, offboarding and post-separation streams (BR-PPL-060/062/076), each run in a NEW
 * People transaction after the change that published the event committed; a failure is logged and never undoes the
 * hire or the separation (the checklist can still be opened by hand).
 * <ul>
 *   <li>{@code people.EmployeeHired} (preview at approval or final at activation): the ONBOARDING checklist, anchored
 *       on the hire date (once per employment);</li>
 *   <li>{@code people.HireCancelled}: open ONBOARDING checklists are cancelled;</li>
 *   <li>{@code people.TerminationScheduled}: the OFFBOARDING checklist (anchored on the last working date), the
 *       post-separation obligations and, when enabled, the exit interview invitation;</li>
 *   <li>{@code people.TerminationCancelled}: the offboarding checklist and the open obligations are cancelled;</li>
 *   <li>{@code people.AssignmentChanged} of a transfer (TRANSFER, LOCATION_CHANGE): a TRANSFER checklist when a
 *       template exists.</li>
 * </ul>
 */
@Component
class LifecycleListeners {

    private static final Logger log = LoggerFactory.getLogger(LifecycleListeners.class);
    private static final List<String> TRANSFER_ACTIONS = List.of("TRANSFER", "LOCATION_CHANGE");

    private final ChecklistService checklists;
    private final OffboardingService offboarding;
    private final PostSeparationService obligations;
    private final List<LifecycleHook> hooks;
    private final TransactionTemplate hrTx;
    private final TransactionTemplate coreTx;

    LifecycleListeners(ChecklistService checklists, OffboardingService offboarding,
            PostSeparationService obligations, List<LifecycleHook> hooks,
            @Qualifier(HrDb.TX) PlatformTransactionManager hrTm, PlatformTransactionManager coreTm) {
        this.checklists = checklists;
        this.offboarding = offboarding;
        this.obligations = obligations;
        this.hooks = hooks;
        this.hrTx = new TransactionTemplate(hrTm);
        this.hrTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.coreTx = new TransactionTemplate(coreTm);
        this.coreTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(EmployeeHired e) {
        if (e.initialLoad()) {
            return;
        }
        run("onboarding checklist of " + e.employmentId(), () -> checklists.open(e.employmentId(), "ONBOARDING",
                null, null, e.hireDate(), null, true));
        hooks.forEach(h -> run("hire hook " + h.getClass().getSimpleName(), () -> h.hired(e)));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(HireCancelled e) {
        run("onboarding cancel of " + e.employmentId(), () -> checklists.cancelFor(e.employmentId(), "ONBOARDING",
                null, "Hire cancelled (" + e.cancelKind() + ")"));
        hooks.forEach(h -> run("hire-cancel hook " + h.getClass().getSimpleName(), () -> h.hireCancelled(e)));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(TerminationScheduled e) {
        run("offboarding checklist of " + e.separationId(), () -> checklists.open(e.employmentId(), "OFFBOARDING",
                e.separationId(), e.separationId(), e.lastWorkingDate(), null, true));
        run("post-separation obligations of " + e.separationId(), () -> obligations.open(e.separationId()));
        run("exit interview of " + e.separationId(), () -> offboarding.invite(e.separationId(), true));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(TerminationCancelled e) {
        run("offboarding cancel of " + e.separationId(), () -> checklists.cancelFor(e.employmentId(), "OFFBOARDING",
                e.separationId(), "Separation cancelled"));
        run("obligations cancel of " + e.separationId(), () -> obligations.cancel(e.separationId()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(AssignmentChanged e) {
        if (e.initialLoad() || !"CHANGE".equals(e.changeKind()) || !"PRIMARY".equals(e.assignmentType())
                || !TRANSFER_ACTIONS.contains(e.actionCode())) {
            return;
        }
        run("transfer checklist of " + e.employmentId(), () -> checklists.open(e.employmentId(), "TRANSFER",
                e.assignmentId(), null, e.effectiveDate(), null, true));
    }

    private void run(String what, Runnable work) {
        try {
            coreTx.executeWithoutResult(c -> hrTx.executeWithoutResult(s -> work.run()));
        } catch (RuntimeException ex) {
            log.warn("Lifecycle step failed: {}: {}", what, ex.toString());
        }
    }

}
