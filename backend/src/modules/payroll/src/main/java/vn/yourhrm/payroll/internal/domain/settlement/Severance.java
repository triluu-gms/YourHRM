package vn.yourhrm.payroll.internal.domain.settlement;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Period;
import java.time.YearMonth;
import java.util.List;

/**
 * Severance and job-loss allowance of a leaver (US-PAY-088, decision P14-05; Labour Code art. 46/47, Decree 145 art. 8),
 * pure. {@code [verify-legal]} throughout; every legal value comes in as a parameter (LPS).
 * <ul>
 *   <li>Service: the periods People supplies — WORKED and RECOGNISED_PRIOR count, PAID_SEVERANCE / PAID_JOB_LOSS are
 *       already compensated, EXCLUDED do not count — less the months the employee contributed to unemployment
 *       insurance (Payroll's SI history, opening balances included).</li>
 *   <li>Years: whole years, the remaining months up to {@code halfYearMonths} count as half a year, more as a year.</li>
 *   <li>Basis: the average contractual monthly salary of the 6 calendar months before the termination month (the
 *       salary in force on each month's last day; months without a salary are left out), opening history included.</li>
 *   <li>Amount: basis x years x months per year; the job-loss allowance is at least {@code minMonths} x basis.</li>
 * </ul>
 */
public final class Severance {

    private Severance() {
    }

    /** A service period from People ({@code to} inclusive). */
    public record ServicePeriod(String kind, LocalDate from, LocalDate to) {
    }

    /** A salary version: contractual monthly salary from {@code from} ({@code to} exclusive, null = open). */
    public record Salary(LocalDate from, LocalDate to, BigDecimal monthly) {
    }

    /** The legal values. */
    public record Rules(BigDecimal monthsPerYear, BigDecimal halfYearMonths, BigDecimal minMonths,
            int basisMonths) {
    }

    public record Result(BigDecimal serviceMonths, BigDecimal paidMonths, BigDecimal uiMonths,
            BigDecimal countedMonths, BigDecimal countedYears, BigDecimal basis, BigDecimal amount) {
    }

    /** Months of a period: whole months plus the remaining days / 30, 2 decimals. */
    public static BigDecimal months(LocalDate from, LocalDate toInclusive) {
        if (toInclusive.isBefore(from)) {
            return BigDecimal.ZERO;
        }
        Period p = Period.between(from, toInclusive.plusDays(1));
        return BigDecimal.valueOf(p.toTotalMonths()).add(BigDecimal.valueOf(p.getDays())
                .divide(BigDecimal.valueOf(30), 2, RoundingMode.HALF_UP));
    }

    public static BigDecimal months(List<ServicePeriod> periods, List<String> kinds) {
        return periods.stream().filter(p -> kinds.contains(p.kind())).map(p -> months(p.from(), p.to()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Whole years plus half a year for up to {@code halfYearMonths} remaining months, a year for more. */
    public static BigDecimal years(BigDecimal months, BigDecimal halfYearMonths) {
        if (months.signum() <= 0) {
            return BigDecimal.ZERO;
        }
        BigDecimal twelve = BigDecimal.valueOf(12);
        BigDecimal whole = months.divide(twelve, 0, RoundingMode.DOWN);
        BigDecimal rest = months.subtract(whole.multiply(twelve));
        BigDecimal extra = rest.signum() == 0 ? BigDecimal.ZERO
                : rest.compareTo(halfYearMonths) <= 0 ? new BigDecimal("0.5") : BigDecimal.ONE;
        return whole.add(extra);
    }

    /** The average salary of the {@code n} calendar months before the termination month. */
    public static BigDecimal basis(List<Salary> salaries, LocalDate terminationDate, int n) {
        BigDecimal sum = BigDecimal.ZERO;
        int counted = 0;
        YearMonth m = YearMonth.from(terminationDate);
        for (int i = 1; i <= n; i++) {
            LocalDate last = m.minusMonths(i).atEndOfMonth();
            BigDecimal inForce = null;
            for (Salary s : salaries) {
                if (!s.from().isAfter(last) && (s.to() == null || s.to().isAfter(last))) {
                    inForce = s.monthly();
                }
            }
            if (inForce != null) {
                sum = sum.add(inForce);
                counted++;
            }
        }
        return counted == 0 ? BigDecimal.ZERO : sum.divide(BigDecimal.valueOf(counted), 0, RoundingMode.HALF_UP);
    }

    /**
     * The months of salary the allowance pays: years x months per year; the job-loss allowance is at least
     * {@code minMonths}.
     */
    public static BigDecimal allowanceMonths(String kind, BigDecimal years, Rules rules) {
        BigDecimal months = years.multiply(rules.monthsPerYear());
        if ("JOB_LOSS".equals(kind) && rules.minMonths() != null) {
            months = months.max(rules.minMonths());
        }
        return months;
    }

    /**
     * @param kind     SEVERANCE or JOB_LOSS
     * @param uiMonths months of unemployment-insurance contribution inside the service
     */
    public static Result compute(String kind, List<ServicePeriod> periods, BigDecimal uiMonths,
            List<Salary> salaries, LocalDate terminationDate, Rules rules) {
        BigDecimal service = months(periods, List.of("WORKED", "RECOGNISED_PRIOR"));
        BigDecimal paid = months(periods, List.of("PAID_SEVERANCE", "PAID_JOB_LOSS"));
        BigDecimal ui = uiMonths == null ? BigDecimal.ZERO : uiMonths;
        BigDecimal excluded = months(periods, List.of("EXCLUDED"));
        BigDecimal counted = service.subtract(paid).subtract(excluded).subtract(ui).max(BigDecimal.ZERO);
        BigDecimal years = years(counted, rules.halfYearMonths());
        BigDecimal basis = basis(salaries, terminationDate, rules.basisMonths());
        BigDecimal amount = basis.multiply(allowanceMonths(kind, years, rules));
        return new Result(service, paid, ui, counted, years, basis, amount.setScale(0, RoundingMode.HALF_UP));
    }
}
