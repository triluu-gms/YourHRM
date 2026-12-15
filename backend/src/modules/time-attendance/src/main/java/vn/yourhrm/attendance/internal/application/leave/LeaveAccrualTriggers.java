package vn.yourhrm.attendance.internal.application.leave;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.attendance.internal.application.schedule.EmploymentDaysChanged;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Recomputes the leave already accrued when a contract suspension of the employment arrives, changes or ends (ATT-039,
 * Q12 [verify-legal]; BRD review 2026-12-07 §3.3): after the projection committed, in its own T&amp;A transaction, see
 * {@link LeaveBalanceService#recomputeAccrual}. A failure is logged and never undoes the projection; the nightly
 * accrual run does not revisit past months, so a failed recompute needs the event to be redelivered or an ADJUST.
 */
@Component
class LeaveAccrualTriggers {

    private static final Logger log = LoggerFactory.getLogger(LeaveAccrualTriggers.class);

    private final LeaveBalanceService balances;

    LeaveAccrualTriggers(LeaveBalanceService balances) {
        this.balances = balances;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void onEmploymentDays(EmploymentDaysChanged e) {
        if (!"SUSPENSION".equals(e.cause()) || e.from() == null) {
            return;
        }
        Runnable r = () -> {
            try {
                int n = balances.recomputeAccrual(e.employmentId(), e.from(), e.to());
                if (n > 0) {
                    log.info("Leave accrual of {} recomputed after a suspension change: {} correction(s)",
                            e.employmentId(), n);
                }
            } catch (RuntimeException ex) {
                log.warn("Leave accrual recompute of {} [{}, {}] failed: {}", e.employmentId(), e.from(), e.to(),
                        ex.toString());
            }
        };
        if (TenantContext.isBound() && TenantContext.current().tenantId().equals(e.tenantId())) {
            r.run();
        } else {
            TenantContext.runWith(new TenantContext(e.tenantId(), null, "att-leave-accrual", null, null), r);
        }
    }
}
