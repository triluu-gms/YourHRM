package vn.yourhrm.payroll.internal.application.retro;

import java.time.LocalDate;
import java.util.Arrays;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.attendance.api.RetroDeltaCreated;
import vn.yourhrm.payroll.internal.application.inbound.Inbound;
import vn.yourhrm.people.api.AssignmentEvents.TemporaryTransferChanged;
import vn.yourhrm.people.api.ContractEvents.ContractChanged;
import vn.yourhrm.people.api.EmploymentEvents.PrimaryEmploymentChanged;

/**
 * Retro detection from other modules' events (US-PAY-085): T&amp;A's {@code att.RetroDeltaCreated} and People's
 * {@code people.PrimaryEmploymentChanged} from a past month, each through Payroll's inbox.
 */
@Component
class RetroListeners {

    static final String CONSUMER = "pay.RetroDetection";

    private final Inbound inbound;
    private final RetroService retro;

    RetroListeners(Inbound inbound, RetroService retro) {
        this.inbound = inbound;
        this.retro = retro;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(RetroDeltaCreated e) {
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, id -> retro.attendanceRetro(e.employmentId(),
                e.originalPeriodStart(), e.targetResultId(), e.originalResultId(), e.items().size()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(ContractChanged e) {
        if (!"SUSPENDED".equals(e.subtype()) && !"RESUMED".equals(e.subtype()) || e.effectiveDate() == null) {
            return;
        }
        LocalDate to = "SUSPENDED".equals(e.subtype()) ? e.suspendedUntil() : null;
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, id -> retro.interruptionChanged(e.employmentId(),
                e.effectiveDate(), to, "CONTRACT", "contract:" + id));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(TemporaryTransferChanged e) {
        LocalDate from = "ENDED".equals(e.status()) ? e.effectiveDate() : e.startDate();
        if (from == null) {
            return;
        }
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, id -> retro.interruptionChanged(e.employmentId(),
                from, "ENDED".equals(e.status()) ? null : e.endDate(), "TRANSFER", "transfer:" + id));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(PrimaryEmploymentChanged e) {
        if (e.validFrom() == null) {
            return;
        }
        inbound.receive(CONSUMER, e.tenantId(), e.eventType(), e, id -> retro.primaryEmploymentChanged(
                Arrays.asList(e.employmentId(), e.previousEmploymentId()), e.validFrom(), e.validTo(),
                "primary:" + id));
    }
}
