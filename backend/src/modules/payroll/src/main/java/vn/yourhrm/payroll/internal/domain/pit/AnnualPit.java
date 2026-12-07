package vn.yourhrm.payroll.internal.domain.pit;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.calc.PitTax;

/**
 * The annual PIT of an employee who authorised the employer to finalise (BR-PAY-057, US-PAY-080; {@code [verify-legal]}):
 * the income the legal entity paid in the tax year, month by month from its frozen runs and its opening balances of
 * the months before go-live, against the annual schedule (monthly thresholds x 12), the self deduction for
 * {@code selfMonths} and the dependants for their registered months, at the deductions in force at the year end.
 * The difference with the PIT withheld is a refund (negative) or extra withholding (positive). Pure and deterministic.
 */
public final class AnnualPit {

    /** One month's income of the legal entity: {@code source} RUN or OPENING. */
    public record Month(LocalDate month, String source, BigDecimal taxable, BigDecimal insurance,
            BigDecimal otherDeductions, BigDecimal withheld) {
    }

    public record Result(BigDecimal taxable, BigDecimal insurance, BigDecimal otherDeductions, int selfMonths,
            int dependantMonths, BigDecimal selfDeduction, BigDecimal dependantDeduction, BigDecimal assessable,
            BigDecimal due, BigDecimal withheld, BigDecimal refund, BigDecimal payable, List<LocalDate> months,
            List<LocalDate> missingMonths) {

        public BigDecimal familyDeduction() {
            return selfDeduction.add(dependantDeduction);
        }
    }

    private AnnualPit() {
    }

    /**
     * @param employedFrom first day employed by the legal entity in the year (missing months are counted from it)
     * @param employedTo   last day employed in the year, or null
     */
    public static Result compute(List<Month> months, int selfMonths, int dependantMonths, LegalSource legal,
            int taxYear, LocalDate employedFrom, LocalDate employedTo) {
        BigDecimal taxable = BigDecimal.ZERO;
        BigDecimal ins = BigDecimal.ZERO;
        BigDecimal other = BigDecimal.ZERO;
        BigDecimal withheld = BigDecimal.ZERO;
        Set<LocalDate> seen = new TreeSet<>();
        for (Month m : months) {
            taxable = taxable.add(m.taxable());
            ins = ins.add(m.insurance());
            other = other.add(m.otherDeductions());
            withheld = withheld.add(m.withheld());
            seen.add(m.month().withDayOfMonth(1));
        }
        PitTax.Result r = PitTax.residentYear(taxable, ins, other, selfMonths, dependantMonths, legal, taxYear);
        BigDecimal diff = r.tax().subtract(withheld);
        List<LocalDate> missing = new ArrayList<>();
        LocalDate first = LocalDate.of(taxYear, 1, 1);
        LocalDate from = employedFrom == null || employedFrom.isBefore(first) ? first : employedFrom.withDayOfMonth(1);
        LocalDate last = LocalDate.of(taxYear, 12, 1);
        LocalDate to = employedTo == null || employedTo.getYear() > taxYear ? last : employedTo.withDayOfMonth(1);
        for (LocalDate m = from; !m.isAfter(to); m = m.plusMonths(1)) {
            if (!seen.contains(m)) {
                missing.add(m);
            }
        }
        return new Result(taxable, ins, other, selfMonths, dependantMonths, r.selfDeduction(),
                r.dependantDeduction(), r.assessable(), r.tax(), withheld,
                diff.signum() < 0 ? diff.negate() : BigDecimal.ZERO, diff.signum() > 0 ? diff : BigDecimal.ZERO,
                List.copyOf(seen), List.copyOf(missing));
    }
}
