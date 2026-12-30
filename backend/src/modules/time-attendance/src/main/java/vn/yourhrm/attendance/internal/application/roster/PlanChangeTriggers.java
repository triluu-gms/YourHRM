package vn.yourhrm.attendance.internal.application.roster;

import java.time.LocalDate;
import java.util.Collection;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.attendance.api.DaySwapChanged;
import vn.yourhrm.attendance.api.PlannedDaysChanged;
import vn.yourhrm.attendance.internal.application.timesheet.TimesheetProcessor;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Daily processing after a Phase-2 plan change committed (Dev1 ta-p2): a day swap (BR-ATT-004) recomputes the open
 * days of every employment of its legal entity on the two dates; a roster publication, a changed published roster line
 * or an approved shift swap (BR-ATT-017/019, {@code att.PlannedDaysChanged}) recomputes the employment's days. Future
 * days are computed when they come; CLOSED days stay frozen and LOCKED days become retro requests, as for every
 * recalculation. Failures are logged and never undo the change.
 */
@Component
class PlanChangeTriggers {

    private static final Logger log = LoggerFactory.getLogger(PlanChangeTriggers.class);

    private final TimesheetProcessor processor;
    private final BusinessClock clock;

    PlanChangeTriggers(TimesheetProcessor processor, BusinessClock clock) {
        this.processor = processor;
        this.clock = clock;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void onDaySwap(DaySwapChanged e) {
        LocalDate from = e.effectiveDate();
        LocalDate to = e.offDate().isAfter(e.workDate()) ? e.offDate() : e.workDate();
        inTenant(e.tenantId(), () -> {
            Collection<UUID> emps = processor.employmentsOf(e.legalEntityId(), from, to);
            emps.forEach(emp -> run(emp, from, to));
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void onPlannedDays(PlannedDaysChanged e) {
        inTenant(e.tenantId(), () -> run(e.employmentId(), e.rangeFrom(), e.rangeTo()));
    }

    private void run(UUID employmentId, LocalDate from, LocalDate to) {
        LocalDate today = clock.today();
        LocalDate end = to.isAfter(today) ? today : to;
        if (from.isAfter(end)) {
            return;
        }
        try {
            var s = processor.recompute(employmentId, from, end);
            if (!s.failures().isEmpty()) {
                log.warn("Daily processing of {} [{}, {}]: {}", employmentId, from, end, s.failures());
            }
        } catch (RuntimeException ex) {
            log.warn("Daily processing of {} [{}, {}] failed: {}", employmentId, from, end, ex.toString());
        }
    }

    private static void inTenant(UUID tenantId, Runnable r) {
        if (TenantContext.isBound() && TenantContext.current().tenantId().equals(tenantId)) {
            r.run();
        } else {
            TenantContext.runWith(new TenantContext(tenantId, null, "att-processing", null, null), r);
        }
    }
}
