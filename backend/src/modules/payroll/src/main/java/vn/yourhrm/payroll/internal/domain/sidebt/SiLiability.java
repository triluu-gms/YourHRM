package vn.yourhrm.payroll.internal.domain.sidebt;

import java.math.BigDecimal;
import java.time.LocalDate;
import vn.yourhrm.payroll.internal.domain.siretro.LateInterest;

/**
 * The SI liability of one contribution month of a legal entity (BR-PAY-049): what the SI history says is payable
 * (employee + employer shares of SI, HI, UI and OA_OD), what was paid to VSS, the outstanding balance and the
 * late-payment interest estimated on it past the due date ({@link LateInterest}, {@code [verify-legal]}), plus the
 * interest of the month's retroactive adjustments (BR-PAY-048). An overpayment is a negative outstanding (credit) and
 * bears no interest. Pure.
 */
public final class SiLiability {

    /**
     * @param interest null when the daily rate is unknown
     * @param status   PAID (nothing outstanding), PARTIAL, UNPAID, OVERPAID or NONE (nothing payable or paid)
     */
    public record Month(LocalDate month, BigDecimal payableEmployee, BigDecimal payableEmployer, BigDecimal payable,
            BigDecimal paid, BigDecimal outstanding, LocalDate dueDate, int lateDays, BigDecimal interest,
            BigDecimal retroInterest, BigDecimal employeeArrears, String status) {
    }

    private SiLiability() {
    }

    public static Month of(LocalDate month, BigDecimal ee, BigDecimal er, BigDecimal paid, BigDecimal dailyRate,
            int dueMonthsAfter, LocalDate asOf, BigDecimal retroInterest, BigDecimal employeeArrears) {
        BigDecimal e = nz(ee);
        BigDecimal r = nz(er);
        BigDecimal payable = e.add(r);
        BigDecimal p = nz(paid);
        BigDecimal outstanding = payable.subtract(p);
        LateInterest.Result li = LateInterest.compute(month, outstanding, dailyRate, dueMonthsAfter, asOf);
        String status;
        if (payable.signum() == 0 && p.signum() == 0) {
            status = "NONE";
        } else if (outstanding.signum() == 0) {
            status = "PAID";
        } else if (outstanding.signum() < 0) {
            status = "OVERPAID";
        } else if (p.signum() > 0) {
            status = "PARTIAL";
        } else {
            status = "UNPAID";
        }
        return new Month(month.withDayOfMonth(1), e, r, payable, p, outstanding, li.dueDate(), li.lateDays(),
                li.amount(), nz(retroInterest), nz(employeeArrears), status);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
