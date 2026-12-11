package vn.yourhrm.payroll.internal.application.settlement;

import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.payroll.internal.application.inbound.Inbound;
import vn.yourhrm.payroll.internal.application.settlement.FinalSettlementService.Separation;
import vn.yourhrm.people.api.SeparationEvents.EmployeeTerminated;
import vn.yourhrm.people.api.SeparationEvents.TerminationCancelled;
import vn.yourhrm.people.api.SeparationEvents.TerminationScheduled;
import vn.yourhrm.shared.auth.api.EntitlementCheck;

/**
 * People's separation stream opens and maintains the final settlement (US-PAY-087/088, ADR-0019
 * {@code FinalSettlementProcess}): {@code TerminationScheduled} opens it with the deadline clock,
 * {@code EmployeeTerminated} refreshes it and brings the service periods (severance, US-PAY-088),
 * {@code TerminationCancelled} cancels an OPEN one.
 */
@Component
class SettlementListeners {

    static final String CONSUMER = "pay.FinalSettlement";

    private final Inbound inbound;
    private final FinalSettlementService settlements;
    private final SeveranceService severance;

    private final EntitlementCheck entitlement;

    SettlementListeners(Inbound inbound, FinalSettlementService settlements, SeveranceService severance,
            EntitlementCheck entitlement) {
        this.entitlement = entitlement;
        this.inbound = inbound;
        this.settlements = settlements;
        this.severance = severance;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(TerminationScheduled e) {
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, id -> {
            if (!payrollEntitled(e.legalEntityId())) {
                return false;
            }
            settlements.fromPeople(new Separation(e.employmentId(), e.personId(), e.legalEntityId(), e.separationId(),
                    e.terminationDate() != null ? e.terminationDate() : e.effectiveDate(), e.lastWorkingDate(),
                    e.reasonCode(), e.separationType(), e.initiatedBy(), e.noticeShortfallDays()));
            return true;
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(EmployeeTerminated e) {
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, id -> {
            if (!payrollEntitled(e.legalEntityId())) {
                return false;
            }
            UUID settlementId = settlements.fromPeople(new Separation(e.employmentId(), e.personId(),
                    e.legalEntityId(), e.separationId(), e.terminationDate() != null ? e.terminationDate()
                            : e.effectiveDate(), e.lastWorkingDate(), e.legalGroundCode(), e.separationType(), null,
                    e.noticeShortfallDays()));
            // US-PAY-088: the service periods and severance type
            severance.terminated(settlementId, e.severanceType(), e.severanceEligibility(), e.servicePeriods());
            return true;
        });
    }

    /**
     * No settlement case is opened where payroll is not entitled for the legal entity (BR-SAAS-008): never bought, or
     * ended (its data is read-only). A cancellation still reaches the cases that exist.
     */
    private boolean payrollEntitled(UUID legalEntityId) {
        return entitlement.isEnabled("module.pay", legalEntityId);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(TerminationCancelled e) {
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e,
                id -> settlements.terminationCancelled(e.employmentId()));
    }
}
