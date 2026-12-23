package vn.yourhrm.payroll.internal.domain.loan;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * Interest of an employee loan, per instalment (BR-PAY-091 P2, Dev4 pay-p2). Pure: whole VND, HALF_UP per instalment.
 * <ul>
 * <li>{@code REDUCING}: interest of instalment i = principal still open before instalment i (the principal of
 * instalments i..n) x annual rate / 12.</li>
 * <li>{@code FLAT}: interest of every instalment = original principal x annual rate / 12.</li>
 * </ul>
 * The preferential-rate benefit (benchmark rate above the loan's rate) is computed the same way with the rate
 * difference, for information only {@code [verify-legal]}: whether it is taxable income is not decided.
 */
public final class LoanInterest {

    public static final String FLAT = "FLAT";
    public static final String REDUCING = "REDUCING";

    private static final BigDecimal MONTHS_PCT = BigDecimal.valueOf(1200);

    private LoanInterest() {
    }

    /** The interest and the information benefit of one instalment. */
    public record Row(int installmentNo, BigDecimal base, BigDecimal interest, BigDecimal benefit) {
    }

    /**
     * @param principals    the principal of each instalment, in order (they add up to the loan's principal)
     * @param annualRatePct the loan's rate, % per year
     * @param benchmarkPct  the reference rate, % per year (null = no benefit computed)
     */
    public static List<Row> schedule(List<BigDecimal> principals, String method, BigDecimal annualRatePct,
            BigDecimal benchmarkPct) {
        if (!FLAT.equals(method) && !REDUCING.equals(method)) {
            throw new IllegalArgumentException("method");
        }
        if (annualRatePct == null || annualRatePct.signum() <= 0) {
            throw new IllegalArgumentException("rate");
        }
        BigDecimal total = principals.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal gap = benchmarkPct == null ? BigDecimal.ZERO : benchmarkPct.subtract(annualRatePct)
                .max(BigDecimal.ZERO);
        List<Row> out = new ArrayList<>();
        BigDecimal open = total;
        for (int i = 0; i < principals.size(); i++) {
            BigDecimal base = REDUCING.equals(method) ? open : total;
            out.add(new Row(i + 1, base, monthly(base, annualRatePct), monthly(base, gap)));
            open = open.subtract(principals.get(i));
        }
        return out;
    }

    static BigDecimal monthly(BigDecimal base, BigDecimal annualPct) {
        return base.multiply(annualPct).divide(MONTHS_PCT, 0, RoundingMode.HALF_UP);
    }
}
