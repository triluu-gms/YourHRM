package vn.yourhrm.payroll.internal.application.loan;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.application.sidebt.SiArrearsRecovery;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Recovery;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.loan.DeductionStore;
import vn.yourhrm.payroll.internal.infra.loan.DeductionStore.Order;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore.Loan;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore.Txn;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Records what an approved payroll run recovered of loans, advances and deduction orders (BR-PAY-091..093), and takes
 * it back when the run is unlocked. <b>Called by the run lifecycle (EP-PAY-04)</b>, inside its transaction, with the
 * {@link Recovery} list of each employee's {@code CalcResult}: {@link #recordApproved} when the run becomes APPROVED,
 * {@link #reverseRun} when an APPROVED run is UNLOCKED (before it is recalculated). No user permission check: the run
 * lifecycle checks its own.
 *
 * <ul>
 * <li>Loans: a PAYROLL ledger movement (also for 0, so the run is known to have been recorded), the balance lowered,
 * the earliest open instalments settled, the unpaid ones due by the period CARRIED (they stay due next period); a loan
 * paid off becomes SETTLED.</li>
 * <li>Employee SI arrears (PAY-P2C-01): a RUN recovery of {@code pay.si_debt_recovery} per arrear; taken back by a
 * REVERSAL row ({@link SiArrearsRecovery}).</li>
 * <li>Deduction orders: a {@code pay.deduction_recovery} row; {@code recovered_amount} raised and {@code
 * carried_amount} set to the part not recovered (BR-PAY-093); an order whose total is recovered, or past its end
 * month with nothing carried, becomes COMPLETED.</li>
 * </ul>
 * Idempotent per run: a run already recorded (and not reversed) is not recorded again.
 */
@Service
public class RecoveryLedger {

    private final LoanStore loans;
    private final DeductionStore orders;
    private final LoanLedger ledger;
    private final LoanInterestService interest;
    private final SiArrearsRecovery siArrears;

    RecoveryLedger(LoanStore loans, DeductionStore orders, LoanLedger ledger, LoanInterestService interest,
            SiArrearsRecovery siArrears) {
        this.siArrears = siArrears;
        this.loans = loans;
        this.orders = orders;
        this.ledger = ledger;
        this.interest = interest;
    }

    /**
     * @param runId        the approved run
     * @param employmentId the employee of the result
     * @param periodMonth  first day of the run's period
     * @param date         the business date of the approval (ledger date)
     * @param recoveries   {@code CalcResult.recoveries()} of the employee
     */
    @PayTransactional
    public void recordApproved(UUID runId, UUID employmentId, LocalDate periodMonth, LocalDate date,
            List<Recovery> recoveries) {
        LocalDate month = periodMonth.withDayOfMonth(1);
        for (Recovery r : recoveries) {
            UUID ref = UUID.fromString(r.ref());
            if (SiArrearsRecovery.SOURCE.equals(r.source())) {
                siArrears.recordApproved(runId, employmentId, ref, date, r); // PAY-P2C-01
            } else if (LoanInterestService.SOURCE.equals(r.source())) {
                interest.recordApproved(runId, ref, month, r); // Dev4 pay-p2 (BR-PAY-091 P2)
            } else if ("LOAN".equals(r.source())) {
                recordLoan(runId, employmentId, ref, month, date, r);
            } else {
                recordOrder(runId, employmentId, ref, month, r);
            }
        }
    }

    private void recordLoan(UUID runId, UUID employmentId, UUID loanId, LocalDate month, LocalDate date,
            Recovery r) {
        Loan l = loans.find(loanId, true).orElseThrow(() -> ApiException.notFound("loan", loanId));
        if (!l.employmentId().equals(employmentId)) {
            throw ApiException.unprocessable("loan-of-another-employment", "Loan " + l.loanNo()
                    + " is not of the employment");
        }
        if (recorded(loans.ofRun(runId), loanId)) {
            return;
        }
        BigDecimal amount = r.recovered().min(l.outstanding());
        String alloc = ledger.allocateForward(loanId, amount, month, runId);
        BigDecimal after = l.outstanding().subtract(amount);
        loans.insertTxn(loanId, "PAYROLL", date, month, amount, after, runId, null, alloc, null);
        boolean settled = after.signum() == 0;
        if (!loans.update(loanId, l.version(), settled ? "SETTLED" : l.status(), after,
                settled ? null : l.pausedFrom(), settled ? null : l.pauseReason(), l.workflowInstanceId(),
                l.disbursedAt(), settled ? date : null)) {
            throw ApiException.conflict("stale-version", "Loan " + l.loanNo() + " was changed meanwhile");
        }
    }

    private void recordOrder(UUID runId, UUID employmentId, UUID orderId, LocalDate month, Recovery r) {
        Order o = orders.find(orderId, true).orElseThrow(() -> ApiException.notFound("deduction order", orderId));
        if (!o.employmentId().equals(employmentId)) {
            throw ApiException.unprocessable("order-of-another-employment", "The deduction order is not of the"
                    + " employment");
        }
        if (orders.ofRun(runId).stream().anyMatch(x -> x.orderId().equals(orderId))) {
            return;
        }
        BigDecimal recovered = o.recoveredAmount().add(r.recovered());
        if (o.totalAmount() != null) {
            recovered = recovered.min(o.totalAmount());
        }
        BigDecimal carried = r.carried().max(BigDecimal.ZERO);
        boolean done = o.totalAmount() != null && recovered.compareTo(o.totalAmount()) >= 0
                || o.toMonth() != null && !o.toMonth().isAfter(month) && carried.signum() == 0;
        if (done) {
            carried = BigDecimal.ZERO;
        }
        orders.insertRecovery(orderId, runId, employmentId, month, r.due(), r.recovered(), r.carried(),
                o.carriedAmount(), o.status(), r.reason());
        orders.applyRecovery(orderId, recovered, carried, done ? "COMPLETED" : o.status());
    }

    /** Takes back every recording of the run (run UNLOCKED); a no-op when nothing is recorded. */
    @PayTransactional
    public void reverseRun(UUID runId) {
        interest.reverseRun(runId); // Dev4 pay-p2 (BR-PAY-091 P2)
        siArrears.reverseRun(runId); // PAY-P2C-01
        List<Txn> txns = loans.ofRun(runId);
        java.util.Map<UUID, Txn> lastPayroll = new java.util.LinkedHashMap<>();
        txns.stream().filter(t -> "PAYROLL".equals(t.type())).forEach(t -> lastPayroll.put(t.loanId(), t));
        for (Txn t : lastPayroll.values()) {
            if (!recorded(txns, t.loanId())) {
                continue;
            }
            Loan l = loans.find(t.loanId(), true).orElseThrow();
            ledger.deallocate(l.id(), t.allocationsJson());
            BigDecimal after = l.outstanding().add(t.amount());
            loans.insertTxn(l.id(), "REVERSAL", t.date(), t.periodMonth(), t.amount(), after, runId, null,
                    t.allocationsJson(), null);
            String status = "SETTLED".equals(l.status()) ? "ACTIVE" : l.status();
            loans.update(l.id(), l.version(), status, after, l.pausedFrom(), l.pauseReason(), l.workflowInstanceId(),
                    l.disbursedAt(), "SETTLED".equals(l.status()) ? null : l.settledAt());
        }
        for (DeductionStore.Recovery x : orders.ofRun(runId)) {
            Order o = orders.find(x.orderId(), true).orElseThrow();
            orders.applyRecovery(o.id(), o.recoveredAmount().subtract(x.recovered()).max(BigDecimal.ZERO),
                    x.carriedBefore(), x.statusBefore());
            orders.reverse(x.id());
        }
    }

    /** More PAYROLL than REVERSAL movements of the loan in the run's ledger. */
    private static boolean recorded(List<Txn> runTxns, UUID loanId) {
        long payroll = runTxns.stream().filter(t -> t.loanId().equals(loanId) && "PAYROLL".equals(t.type())).count();
        long reversal = runTxns.stream().filter(t -> t.loanId().equals(loanId) && "REVERSAL".equals(t.type()))
                .count();
        return payroll > reversal;
    }
}
