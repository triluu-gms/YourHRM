package vn.yourhrm.payroll.internal.application.loan;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.application.sidebt.SiArrearsRecovery;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Deduction;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.infra.loan.DeductionStore;
import vn.yourhrm.payroll.internal.infra.loan.DeductionStore.Order;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore.Instalment;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore.Loan;

/**
 * The kernel's deduction input of one employment and period (BR-PAY-091..093): the instalments of the ACTIVE loans
 * and advances due by the period (carried ones included) and the deduction orders in force, as
 * {@link Deduction}s, after the open employee SI arrears ({@link SiArrearsRecovery}, PAY-P2C-01). A PAUSED loan
 * has nothing due but its balance is still settled on exit. Runs in the caller's Payroll transaction (the
 * assembler's).
 */
@Component
public class RecoverySource {

    private final LoanStore loans;
    private final DeductionStore orders;
    private final LoanInterestService interest;
    private final SiArrearsRecovery siArrears;

    RecoverySource(LoanStore loans, DeductionStore orders, LoanInterestService interest,
            SiArrearsRecovery siArrears) {
        this.siArrears = siArrears;
        this.loans = loans;
        this.orders = orders;
        this.interest = interest;
    }

    public List<Deduction> deductions(UUID employmentId, LocalDate periodMonth) {
        LocalDate month = periodMonth.withDayOfMonth(1);
        // PAY-P2C-01: the employee SI arrears first (STATUTORY, oldest first), when the legal entity recovers them
        List<Deduction> out = new ArrayList<>(siArrears.deductions(employmentId, month,
                month.plusMonths(1).minusDays(1)));
        for (Loan l : loans.recoverable(employmentId, month)) {
            BigDecimal due = BigDecimal.ZERO;
            if ("ACTIVE".equals(l.status())) {
                for (Instalment i : loans.schedule(l.id())) {
                    if (!i.dueMonth().isAfter(month) && !"WAIVED".equals(i.status()) && i.open().signum() > 0) {
                        due = due.add(i.open());
                    }
                }
            }
            // Dev4 pay-p2 (BR-PAY-091 P2): the interest due, a line of its own before the instalment
            Deduction i = interest.deduction(l, month);
            if (i != null) {
                out.add(i);
            }
            boolean advance = !"LOAN".equals(l.loanType());
            String code = l.componentCode() != null ? l.componentCode()
                    : advance ? KernelCodes.ADVANCE_RECOVERY : KernelCodes.LOAN_RECOVERY;
            out.add(new Deduction(l.id().toString(), "LOAN", advance ? "ADVANCE" : "LOAN", code,
                    (advance ? "Thu hồi tạm ứng " : "Trả góp khoản vay ") + l.loanNo(), 0, due, null, null, null,
                    l.outstanding(), true));
        }
        for (Order o : orders.recoverable(employmentId, month)) {
            boolean inForce = o.toMonth() == null || !o.toMonth().isBefore(month);
            BigDecimal remaining = o.totalAmount() == null ? null : o.totalAmount().subtract(o.recoveredAmount());
            BigDecimal amount = null;
            BigDecimal pct = null;
            BigDecimal carried = o.carriedAmount();
            if ("PERCENT".equals(o.amountType()) && inForce) {
                pct = o.pct();
            } else {
                amount = (inForce && o.amount() != null ? o.amount() : BigDecimal.ZERO).add(o.carriedAmount());
                carried = BigDecimal.ZERO;
            }
            // PAY-P2C-09: a material liability is settled on exit as far as the damage cap allows; the rest stays
            boolean settleOnExit = "people.MaterialLiabilityDecided".equals(o.sourceType()) && remaining != null;
            out.add(new Deduction(o.id().toString(), "ORDER", o.orderType(), o.componentCode(), o.componentName(),
                    o.priority(), amount, pct, carried, o.capPct(), remaining, settleOnExit));
        }
        return out;
    }
}
