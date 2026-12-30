package vn.yourhrm.attendance.internal.domain.timesheet;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.Shift;
import vn.yourhrm.attendance.internal.domain.timesheet.Intervals.Span;

/**
 * What the Phase-2 shift kinds change in the daily calculation (Dev1 ta-p2 hooks of {@link DayCalculator}; FIXED shifts
 * are computed exactly as before).
 *
 * <ul>
 *   <li><b>FLEX</b> (BR-ATT-012): the shift's start / end is the band in which work counts; the day asks for the
 *       standard hours (not the band's length); late arrival / early departure are measured against the core hours
 *       only (no core hours: never late or early); the default full-day minimum is the required minutes.</li>
 *   <li><b>SPLIT</b> (BR-ATT-013): the gaps between blocks are unpaid breaks, so presence in a gap is neither work nor
 *       overtime; each later block has its own late return and each earlier block its own early leave (grace per
 *       block); with the FIRST_LAST policy and an even number of at least 4 punches the punches are paired one block
 *       at a time (ALL_PAIRS), otherwise a late return could not be seen.</li>
 * </ul>
 */
public final class ShiftKindRules {

    private ShiftKindRules() {
    }

    /** Working minutes the day asks for: the required hours of a FLEX shift, else the layout's working minutes. */
    public static int requiredMinutes(Shift shift) {
        if (shift.flex() && shift.stdHours() != null) {
            return shift.stdHours().multiply(BigDecimal.valueOf(60)).setScale(0, RoundingMode.HALF_UP).intValue();
        }
        return shift.layout().workingMinutes();
    }

    /** Default full-day minimum when the shift sets none. */
    static int defaultFullMinutes(Shift shift, int requiredMin) {
        return shift.flex() ? requiredMin : Math.max(0, requiredMin - shift.graceInMin() - shift.graceOutMin());
    }

    /** The pairing mode to apply on the day of {@code shift}. */
    static String pairingMode(Shift shift, String mode, int punchCount) {
        boolean firstLast = mode == null || "FIRST_LAST".equals(mode);
        if (shift != null && firstLast && shift.layout().isSplit() && punchCount >= 4 && punchCount % 2 == 0) {
            return "ALL_PAIRS";
        }
        return mode;
    }

    /**
     * Expected arrival / departure on the work date's timeline ({@code s}, {@code e} = shift start / end): the shift's
     * own ends, the core hours of a FLEX shift, or null when a FLEX shift has no core hours (no late / early).
     * Public since Dev4 ta-p2-r3 (D-ta-r2-dev4-08) so that the MSS dashboard uses the same rule.
     */
    public static long[] anchors(Shift shift, long s, long e) {
        if (!shift.flex()) {
            return new long[] {s, e};
        }
        if (shift.coreStart() == null || shift.coreEnd() == null) {
            return null;
        }
        int cs = shift.layout().offset(shift.coreStart());
        int ce = shift.layout().offset(shift.coreEnd());
        if (ce == 0) {
            ce = shift.layout().spanMinutes();
        }
        return new long[] {s + cs, s + ce};
    }

    /**
     * Late return after each gap and early leave before each gap of a SPLIT shift, beyond the grace minutes of the
     * shift, as {@code {late, early}} minutes. A block without any presence adds nothing here (it is absent time).
     */
    static long[] splitLateEarly(Shift shift, long s, List<Span> presence) {
        if (!shift.layout().isSplit() || presence.isEmpty()) {
            return new long[] {0, 0};
        }
        List<int[]> blocks = shift.layout().blocks();
        long late = 0;
        long early = 0;
        for (int i = 0; i < blocks.size(); i++) {
            long bs = s + blocks.get(i)[0];
            long be = s + blocks.get(i)[1];
            List<Span> inBlock = Intervals.intersect(presence, List.of(new Span(bs, be)));
            if (inBlock.isEmpty()) {
                continue;
            }
            if (i > 0) {
                long l = inBlock.getFirst().start() - bs;
                if (l > shift.graceInMin()) {
                    late += l;
                }
            }
            if (i < blocks.size() - 1) {
                long x = be - inBlock.getLast().end();
                if (x > shift.graceOutMin()) {
                    early += x;
                }
            }
        }
        return new long[] {late, early};
    }
}
