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

    /**
     * REDUCING interest recomputed on the principal still open (decision PAY-P2-28): the interest of instalment i is
     * the open principal of instalments i..n (what is left to repay from i on, the instalments waived excluded by the
     * caller with 0) x annual rate / 12. Used after a partial early repayment for the instalments not yet recovered.
     *
     * @param openPrincipals the principal still open of each instalment, in order
     */
    public static List<Row> reducingOnOpen(List<BigDecimal> openPrincipals, BigDecimal annualRatePct,
            BigDecimal benchmarkPct) {
        if (annualRatePct == null || annualRatePct.signum() <= 0) {
            throw new IllegalArgumentException("rate");
        }
        BigDecimal gap = benchmarkPct == null ? BigDecimal.ZERO : benchmarkPct.subtract(annualRatePct)
                .max(BigDecimal.ZERO);
        BigDecimal[] suffix = new BigDecimal[openPrincipals.size() + 1];
        suffix[openPrincipals.size()] = BigDecimal.ZERO;
        for (int i = openPrincipals.size() - 1; i >= 0; i--) {
            suffix[i] = suffix[i + 1].add(openPrincipals.get(i).max(BigDecimal.ZERO));
        }
        List<Row> out = new ArrayList<>();
        for (int i = 0; i < openPrincipals.size(); i++) {
            out.add(new Row(i + 1, suffix[i], monthly(suffix[i], annualRatePct), monthly(suffix[i], gap)));
        }
        return out;
    }

    /**
     * Spreads an early repayment over the open instalments in proportion to what each still owes (decision
     * PAY-P2-28: the number of instalments stays, each gets smaller): whole VND, rounded down, the VND left over going
     * to the last instalments first. {@code amount} is at most the total open.
     *
     * @return the amount taken from each instalment, in order
     */
    public static List<BigDecimal> proRata(List<BigDecimal> open, BigDecimal amount) {
        BigDecimal total = open.stream().map(o -> o.max(BigDecimal.ZERO)).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (amount.signum() < 0 || amount.compareTo(total) > 0) {
            throw new IllegalArgumentException("amount");
        }
        List<BigDecimal> take = new ArrayList<>();
        BigDecimal given = BigDecimal.ZERO;
        for (BigDecimal o : open) {
            BigDecimal t = total.signum() == 0 || o.signum() <= 0 ? BigDecimal.ZERO
                    : amount.multiply(o).divide(total, 0, RoundingMode.DOWN);
            take.add(t);
            given = given.add(t);
        }
        BigDecimal left = amount.subtract(given);
        for (int i = open.size() - 1; i >= 0 && left.signum() > 0; i--) {
            BigDecimal room = open.get(i).max(BigDecimal.ZERO).subtract(take.get(i));
            BigDecimal more = left.min(room);
            take.set(i, take.get(i).add(more));
            left = left.subtract(more);
        }
        return take;
    }

    static BigDecimal monthly(BigDecimal base, BigDecimal annualPct) {
        return base.multiply(annualPct).divide(MONTHS_PCT, 0, RoundingMode.HALF_UP);
    }
}
