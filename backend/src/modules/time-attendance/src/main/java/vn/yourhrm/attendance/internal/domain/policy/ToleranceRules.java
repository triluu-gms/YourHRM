package vn.yourhrm.attendance.internal.domain.policy;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules.Side;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules.Tolerance;
import vn.yourhrm.attendance.internal.domain.timesheet.DayCalculator;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.CodeQty;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.DayResult;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.Shift;

/**
 * Late arrival / early departure by policy (BR-ATT-034), applied around the daily calculation: the policy's grace
 * replaces the shift's grace before the calculation ({@link #shift}), then the late / early minutes the calculation
 * found beyond the grace are turned into what the policy counts ({@link #apply}). T&amp;A outputs minutes and counts
 * (LATE_MIN / EARLY_MIN, LATE_COUNT / EARLY_COUNT) and, for HALF_DAY, half a day of absence; never money.
 */
public final class ToleranceRules {

    private ToleranceRules() {
    }

    /** Exception added when late / early minutes above the policy's limit turned half of the day into absence. */
    public static final String LATE_HALF_DAY = "LATE_HALF_DAY";
    public static final String EARLY_HALF_DAY = "EARLY_HALF_DAY";

    /**
     * The shift with the policy's grace minutes. Everything else is kept, the kind (FIXED / FLEX / SPLIT), the core
     * window of a FLEX shift and the layout with the blocks of a SPLIT shift included (D-ta-r2-dev3-fix-01: the
     * phase-1 constructor used before turned FLEX / SPLIT shifts into FIXED ones under a tolerance policy).
     */
    public static Shift shift(Shift s, Tolerance t) {
        if (s == null) {
            return null;
        }
        return new Shift(s.id(), s.layout(), t.late().graceMin(), t.early().graceMin(), s.roundingRule(),
                s.windowBeforeMin(), s.windowAfterMin(), s.minMinutesHalfDay(), s.minMinutesFullDay(), s.stdHours(),
                s.dayValue(), s.shiftGroupCode(), s.kind(), s.coreStart(), s.coreEnd());
    }

    /** Minutes counted for {@code raw} late / early minutes beyond the grace (0 = within the grace). */
    public static int counted(int raw, Side side) {
        if (raw <= 0) {
            return 0;
        }
        int m = side.deductGrace() ? raw : Math.max(0, raw - side.graceMin());
        if ("BLOCK".equals(side.mode()) && m > 0) {
            int b = side.blockMin();
            m = ((m + b - 1) / b) * b;
        }
        return m;
    }

    /** True when {@code raw} minutes turn half of the day into absence (HALF_DAY mode above its limit). */
    public static boolean halfDay(int raw, Side side) {
        return "HALF_DAY".equals(side.mode()) && raw > side.halfDayAfterMin();
    }

    /**
     * The day result with the late / early minutes the policy counts. HALF_DAY above its limit moves half of the
     * shift's day value from the worked code to absence (V), so that at most the rest of the day stays worked (absence
     * the shortfall already caused is not doubled), and counts no minutes for that side.
     */
    public static DayResult apply(DayResult r, Shift shift, Tolerance t) {
        if (r == null || shift == null || (r.lateMin() == 0 && r.earlyMin() == 0)) {
            return r;
        }
        boolean lateHalf = halfDay(r.lateMin(), t.late());
        boolean earlyHalf = halfDay(r.earlyMin(), t.early());
        int late = lateHalf ? 0 : counted(r.lateMin(), t.late());
        int early = earlyHalf ? 0 : counted(r.earlyMin(), t.early());
        List<CodeQty> codes = new ArrayList<>(r.codes());
        List<String> exceptions = new ArrayList<>(r.exceptions());
        BigDecimal dayValue = r.dayValue();
        String status = r.dayStatus();
        int halves = (lateHalf ? 1 : 0) + (earlyHalf ? 1 : 0);
        if (halves > 0) {
            BigDecimal half = shift.dayValue().divide(BigDecimal.valueOf(2), 4, RoundingMode.HALF_UP)
                    .multiply(BigDecimal.valueOf(halves));
            BigDecimal worked = qty(codes, DayCalculator.WORK_CODE);
            // the half day of absence does not stack on absence the shortfall already caused
            BigDecimal moved = worked.subtract(shift.dayValue().subtract(half)).max(BigDecimal.ZERO).min(worked);
            if (moved.signum() > 0) {
                set(codes, DayCalculator.WORK_CODE, worked.subtract(moved));
                set(codes, DayCalculator.ABSENT_CODE, qty(codes, DayCalculator.ABSENT_CODE).add(moved));
                dayValue = dayValue.subtract(moved).max(BigDecimal.ZERO);
                status = dayValue.signum() == 0 ? "ABSENT" : "PARTIAL";
            }
            if (lateHalf) {
                exceptions.add(LATE_HALF_DAY);
            }
            if (earlyHalf) {
                exceptions.add(EARLY_HALF_DAY);
            }
        }
        if (late == 0) {
            exceptions.remove("LATE");
        }
        if (early == 0) {
            exceptions.remove("EARLY");
        }
        codes.sort(Comparator.comparing(CodeQty::qty).reversed());
        return new DayResult(r.dayType(), status, codes.isEmpty() ? null : codes.getFirst().code(), codes,
                r.firstInAt(), r.lastOutAt(), r.scheduledHours(), r.workedHours(), r.paidBreakHours(),
                r.protectedBreakMin(), late, early, r.absentHours(), r.nightHours(), r.otCandidateMin(), dayValue,
                exceptions, r.blocking(), r.manualOverride(), r.otSpans());
    }

    private static BigDecimal qty(List<CodeQty> codes, String code) {
        return codes.stream().filter(c -> c.code().equals(code)).map(CodeQty::qty).reduce(BigDecimal.ZERO,
                BigDecimal::add);
    }

    private static void set(List<CodeQty> codes, String code, BigDecimal q) {
        codes.removeIf(c -> c.code().equals(code));
        if (q.signum() > 0) {
            codes.add(new CodeQty(code, q));
        }
    }
}
