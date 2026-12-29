package vn.yourhrm.attendance.internal.domain.toil;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Time off in lieu (BR-ATT-050), pure. A lot is the TOIL earned by the overtime of one work date in one category; its
 * remaining minutes are the sum of its ledger rows. Time off is taken first-in first-out (oldest work date first, then
 * the category order); expiry and termination pay out a lot's remaining minutes as overtime minutes of its category in
 * the proportion the lot was earned.
 */
public final class ToilRules {

    private ToilRules() {
    }

    /** A lot's state: credited minutes left and overtime minutes left behind them. */
    public record Lot(LocalDate workDate, String category, int remainingMin, int remainingOtMin, LocalDate expiresOn) {

        public boolean expiredOn(LocalDate d) {
            return expiresOn != null && expiresOn.isBefore(d);
        }
    }

    /** A consumption of {@code minutes} (positive) from a lot, with the overtime minutes behind them. */
    public record Draw(LocalDate workDate, String category, int minutes, int otMinutes, LocalDate expiresOn) {
    }

    /** Credited minutes for {@code otMinutes} of overtime at {@code ratio}, rounded half-up to whole minutes. */
    public static int credit(int otMinutes, BigDecimal ratio) {
        return BigDecimal.valueOf(otMinutes).multiply(ratio).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    /** Expiry of a lot earned on {@code workDate}: the end of the month {@code months} later (null = never). */
    public static LocalDate expiry(LocalDate workDate, Integer months) {
        if (months == null) {
            return null;
        }
        LocalDate d = workDate.plusMonths(months);
        return d.withDayOfMonth(d.lengthOfMonth());
    }

    /**
     * Draws {@code minutes} from the lots with a positive remainder not expired on {@code asOf}, oldest first. Returns
     * the draws; their sum is less than {@code minutes} when the lots do not cover it.
     */
    public static List<Draw> fifo(List<Lot> lots, int minutes, LocalDate asOf) {
        List<Draw> out = new ArrayList<>();
        int left = minutes;
        List<Lot> sorted = lots.stream().filter(l -> l.remainingMin() > 0 && !l.expiredOn(asOf))
                .sorted(Comparator.comparing(Lot::workDate).thenComparing(Lot::category)).toList();
        for (Lot l : sorted) {
            if (left <= 0) {
                break;
            }
            int take = Math.min(left, l.remainingMin());
            out.add(new Draw(l.workDate(), l.category(), take, otShare(l, take), l.expiresOn()));
            left -= take;
        }
        return out;
    }

    /** All of a lot's remainder (expiry, termination). */
    public static Draw all(Lot l) {
        return new Draw(l.workDate(), l.category(), l.remainingMin(), Math.max(0, l.remainingOtMin()), l.expiresOn());
    }

    /** Overtime minutes behind {@code take} credited minutes of the lot, proportional, rounded half-up. */
    static int otShare(Lot l, int take) {
        if (take >= l.remainingMin()) {
            return Math.max(0, l.remainingOtMin());
        }
        return BigDecimal.valueOf((long) l.remainingOtMin() * take)
                .divide(BigDecimal.valueOf(l.remainingMin()), 0, RoundingMode.HALF_UP).intValueExact();
    }

    /** Minutes of a TOIL leave of {@code days} at {@code minutesPerDay}, rounded half-up. */
    public static int minutesOfDays(BigDecimal days, int minutesPerDay) {
        return days.multiply(BigDecimal.valueOf(minutesPerDay)).setScale(0, RoundingMode.HALF_UP).intValueExact();
    }

    /** Days for {@code minutes} at {@code minutesPerDay}, 4 decimals (rounded down: never more than the balance). */
    public static BigDecimal daysOf(int minutes, int minutesPerDay) {
        return BigDecimal.valueOf(minutes).divide(BigDecimal.valueOf(minutesPerDay), 4, RoundingMode.DOWN);
    }
}
