package vn.yourhrm.saas.internal.domain.analytics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

/**
 * The HR analytics pack (BR-SAAS-051): per month, the headcount at the month's end, hires, leavers and the monthly
 * turnover rate (leavers ÷ average of the opening and closing headcount, in percent, 2 decimals). Computed from
 * employment periods (hire date, end date) only: no personal data leaves the dataset.
 */
public final class HrMetrics {

    /** One employment: hired on {@code hire}, ended on {@code end} (inclusive last day; null = still employed). */
    public record Period(LocalDate hire, LocalDate end) {
    }

    public record Month(String month, long headcount, long hires, long leavers, BigDecimal turnoverPercent) {
    }

    private HrMetrics() {
    }

    public static List<Month> monthly(List<Period> periods, YearMonth from, YearMonth to) {
        List<Month> out = new ArrayList<>();
        for (YearMonth m = from; !m.isAfter(to); m = m.plusMonths(1)) {
            LocalDate first = m.atDay(1);
            LocalDate last = m.atEndOfMonth();
            long opening = periods.stream().filter(p -> employedOn(p, first.minusDays(1))).count();
            long closing = periods.stream().filter(p -> employedOn(p, last)).count();
            long hires = periods.stream().filter(p -> p.hire() != null && !p.hire().isBefore(first)
                    && !p.hire().isAfter(last)).count();
            long leavers = periods.stream().filter(p -> p.end() != null && !p.end().isBefore(first)
                    && !p.end().isAfter(last)).count();
            BigDecimal average = BigDecimal.valueOf(opening + closing).divide(BigDecimal.valueOf(2), 4,
                    RoundingMode.HALF_UP);
            BigDecimal turnover = average.signum() == 0 ? BigDecimal.ZERO.setScale(2)
                    : BigDecimal.valueOf(leavers).multiply(BigDecimal.valueOf(100)).divide(average, 2,
                            RoundingMode.HALF_UP);
            out.add(new Month(m.toString(), closing, hires, leavers, turnover));
        }
        return out;
    }

    static boolean employedOn(Period p, LocalDate day) {
        return p.hire() != null && !p.hire().isAfter(day) && (p.end() == null || !p.end().isBefore(day));
    }
}
