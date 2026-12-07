package vn.yourhrm.payroll.internal.application.payslip;

import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import vn.yourhrm.payroll.api.PayrollRunStatusChanged;
import vn.yourhrm.payroll.internal.domain.run.RunLifecycle;
import vn.yourhrm.payroll.internal.infra.PayOutbox;

/**
 * Issues payslips when a run becomes APPROVED and withdraws the pending ones when it is UNLOCKED (US-PAY-093/094),
 * after the run's Payroll transaction committed, in a transaction of its own: a failure never undoes the approval
 * (C&amp;B issues again from the run, and the publication job issues for approved runs without payslips).
 */
@Component
class PayslipRunListener {

    private final PayslipService payslips;

    PayslipRunListener(PayslipService payslips) {
        this.payslips = payslips;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    void on(PayOutbox.Published published) {
        if (!(published.event() instanceof PayrollRunStatusChanged e)) {
            return;
        }
        if (RunLifecycle.APPROVED.equals(e.status())) {
            payslips.onApproved(e.runId());
        } else if (RunLifecycle.UNLOCKED.equals(e.status())) {
            payslips.onUnlocked(e.runId());
        }
    }
}
