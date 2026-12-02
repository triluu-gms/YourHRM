package vn.yourhrm.payroll.internal.domain.calc;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;
import vn.yourhrm.payroll.internal.domain.calc.LegalReader.Bracket;

/**
 * PIT of a whole month or year outside a run, with the kernel's rules and legal keys: the residency recalculation
 * report (US-PAY-071) and the year-end finalisation (US-PAY-080). Deterministic, {@link BigDecimal} only.
 */
public final class PitTax {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal TWELVE = BigDecimal.valueOf(12);

    /**
     * @param assessable         thu nhập tính thuế
     * @param selfDeduction      self deduction counted
     * @param dependantDeduction dependant deduction counted
     * @param tax                PIT due
     */
    public record Result(BigDecimal assessable, BigDecimal selfDeduction, BigDecimal dependantDeduction,
            BigDecimal tax) {
    }

    private PitTax() {
    }

    /** One month of a resident: the monthly schedule and deductions in force at {@code asOf}. */
    public static Result residentMonth(BigDecimal taxable, BigDecimal insurance, BigDecimal otherDeductions,
            boolean family, int dependants, LegalSource legal, LocalDate asOf) {
        LegalReader lr = new LegalReader(legal);
        BigDecimal self = family ? lr.decimal(PayrollLegalKeys.PIT_DEDUCTION_SELF, asOf) : BigDecimal.ZERO;
        BigDecimal deps = family && dependants > 0 ? lr.decimal(PayrollLegalKeys.PIT_DEDUCTION_DEPENDANT, asOf)
                .multiply(BigDecimal.valueOf(dependants)) : BigDecimal.ZERO;
        BigDecimal assessable = taxable.subtract(insurance).subtract(otherDeductions).subtract(self).subtract(deps)
                .max(BigDecimal.ZERO);
        return new Result(assessable, self, deps,
                GrossToNet.progressive(assessable, lr.brackets(PayrollLegalKeys.PIT_BRACKETS, asOf)));
    }

    /** One month of a non-resident: the flat rate on the taxable income, no deduction (BR-PAY-053). */
    public static Result nonResidentMonth(BigDecimal taxable, LegalSource legal, LocalDate asOf) {
        BigDecimal rate = new LegalReader(legal).decimal(PayrollLegalKeys.PIT_NON_RESIDENT_RATE, asOf);
        return new Result(taxable, BigDecimal.ZERO, BigDecimal.ZERO,
                taxable.multiply(rate).divide(HUNDRED, 0, RoundingMode.HALF_UP));
    }

    /**
     * The year of a resident (BR-PAY-057, US-PAY-080): the annual schedule is the monthly schedule of the year's last
     * day with every threshold x 12; the self deduction counts 12 months, dependants their registered months, each at
     * the deduction in force at the year end.
     *
     * @param familyMonths   months the self deduction counts (12, or fewer when the legal pack says so)
     * @param dependantMonths sum over dependants of the months each is registered
     */
    public static Result residentYear(BigDecimal taxable, BigDecimal insurance, BigDecimal otherDeductions,
            int familyMonths, int dependantMonths, LegalSource legal, int taxYear) {
        LocalDate asOf = LocalDate.of(taxYear, 12, 31);
        LegalReader lr = new LegalReader(legal);
        BigDecimal self = familyMonths == 0 ? BigDecimal.ZERO : lr.decimal(PayrollLegalKeys.PIT_DEDUCTION_SELF, asOf)
                .multiply(BigDecimal.valueOf(familyMonths));
        BigDecimal deps = dependantMonths == 0 ? BigDecimal.ZERO
                : lr.decimal(PayrollLegalKeys.PIT_DEDUCTION_DEPENDANT, asOf)
                        .multiply(BigDecimal.valueOf(dependantMonths));
        BigDecimal assessable = taxable.subtract(insurance).subtract(otherDeductions).subtract(self).subtract(deps)
                .max(BigDecimal.ZERO);
        List<Bracket> annual = lr.brackets(PayrollLegalKeys.PIT_BRACKETS, asOf).stream()
                .map(b -> new Bracket(b.upTo() == null ? null : b.upTo().multiply(TWELVE), b.ratePct())).toList();
        return new Result(assessable, self, deps, GrossToNet.progressive(assessable, annual));
    }
}
