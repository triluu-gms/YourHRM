package vn.yourhrm.attendance.internal.domain.schedule;

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The time layout of one shift (BR-ATT-010): local start / end times on the work date (the date the shift starts,
 * BRD §7.3), {@code end <= start} meaning the shift ends the next day (equal = a 24h shift), and its breaks. Minutes are
 * counted from the shift start, so a break after midnight of an overnight shift is placed correctly. A split shift
 * (BR-ATT-013) is one layout whose blocks are separated by unpaid fixed breaks flagged {@link Break#splitGap()}.
 */
public record ShiftLayout(LocalTime start, LocalTime end, List<Break> breaks) {

    /**
     * A break; {@code start}/{@code end} null for a flexible break (duration only). {@code splitGap}: the unpaid gap
     * between two blocks of a split shift (BR-ATT-013), not a rest break.
     */
    public record Break(LocalTime start, LocalTime end, int durationMin, boolean paid, boolean flexible,
            boolean splitGap) {

        public Break(LocalTime start, LocalTime end, int durationMin, boolean paid, boolean flexible) {
            this(start, end, durationMin, paid, flexible, false);
        }

        /** An ordinary break keeps its former canonical form, so the inputs hash of existing days does not change. */
        @Override
        public String toString() {
            return "Break[start=" + start + ", end=" + end + ", durationMin=" + durationMin + ", paid=" + paid
                    + ", flexible=" + flexible + (splitGap ? ", splitGap=true]" : "]");
        }
    }

    public ShiftLayout {
        breaks = List.copyOf(breaks);
    }

    public boolean crossesMidnight() {
        return !end.isAfter(start);
    }

    /** Length of the shift in minutes (1440 for a 24h shift). */
    public int spanMinutes() {
        return offset(end) == 0 ? 1440 : offset(end);
    }

    /** Minutes of the shift that are working time: span minus unpaid breaks (paid breaks count, VN-03). */
    public int workingMinutes() {
        return spanMinutes() - breaks.stream().filter(b -> !b.paid()).mapToInt(Break::durationMin).sum();
    }

    /**
     * Working minutes of the shift inside the window {@code [from, to)} (hourly leave, BR-ATT-061): the window's length
     * minus the parts of unpaid fixed breaks in it, at most {@link #workingMinutes()} (flexible breaks have no place,
     * so only that cap applies to them). Returns -1 when the window does not lie inside the shift.
     */
    public int workingMinutesWithin(LocalTime from, LocalTime to) {
        int s = offset(from);
        int e = offset(to);
        if (e <= s) {
            e += 1440;
        }
        if (s >= spanMinutes() || e > spanMinutes()) {
            return -1;
        }
        int minutes = e - s;
        for (Break b : breaks) {
            if (!b.paid() && !b.flexible() && b.start() != null && b.end() != null && b.durationMin() > 0) {
                int bs = offset(b.start());
                int be = bs + b.durationMin();
                minutes -= Math.max(0, Math.min(e, be) - Math.max(s, bs));
            }
        }
        return Math.min(Math.max(minutes, 0), workingMinutes());
    }

    /** Longest stretch of work without any break, in minutes (flexible breaks are not placed and not counted). */
    public int longestContinuousMinutes() {
        List<int[]> fixed = placedBreaks();
        int longest = 0;
        int cursor = 0;
        for (int[] b : fixed) {
            longest = Math.max(longest, b[0] - cursor);
            cursor = Math.max(cursor, b[1]);
        }
        return Math.max(longest, spanMinutes() - cursor);
    }

    /** Total break minutes, paid and unpaid, fixed and flexible (split gaps excluded: they are not rest breaks). */
    public int breakMinutes() {
        return breaks.stream().filter(b -> !b.splitGap()).mapToInt(Break::durationMin).sum();
    }

    /** True when the layout has split gaps (two or more blocks, BR-ATT-013). */
    public boolean isSplit() {
        return breaks.stream().anyMatch(Break::splitGap);
    }

    /**
     * The blocks of work as {@code [start, end)} minute offsets from the shift start: one block for an ordinary shift,
     * the stretches between the split gaps for a split shift.
     */
    public List<int[]> blocks() {
        List<int[]> gaps = new ArrayList<>();
        for (Break b : breaks) {
            if (b.splitGap() && b.start() != null) {
                int s = offset(b.start());
                gaps.add(new int[] {s, s + b.durationMin()});
            }
        }
        gaps.sort(Comparator.comparingInt(a -> a[0]));
        List<int[]> out = new ArrayList<>();
        int cursor = 0;
        for (int[] g : gaps) {
            if (g[0] > cursor) {
                out.add(new int[] {cursor, g[0]});
            }
            cursor = Math.max(cursor, g[1]);
        }
        if (cursor < spanMinutes()) {
            out.add(new int[] {cursor, spanMinutes()});
        }
        return out;
    }

    /** Length of the longest block (the whole span for an ordinary shift). */
    public int longestBlockMinutes() {
        return blocks().stream().mapToInt(b -> b[1] - b[0]).max().orElse(spanMinutes());
    }

    /** Rest-break minutes inside the longest block (split gaps excluded). */
    public int breakMinutesInLongestBlock() {
        if (!isSplit()) {
            return breakMinutes();
        }
        int[] longest = blocks().stream().max(Comparator.comparingInt(b -> b[1] - b[0])).orElse(new int[] {0, 0});
        int sum = 0;
        for (Break b : breaks) {
            if (b.splitGap()) {
                continue;
            }
            if (b.flexible() || b.start() == null) {
                sum += b.durationMin();
                continue;
            }
            int s = offset(b.start());
            if (s >= longest[0] && s < longest[1]) {
                sum += b.durationMin();
            }
        }
        return sum;
    }

    /** Problems with the breaks (empty when consistent), as stable codes. */
    public List<String> breakProblems() {
        List<String> problems = new ArrayList<>();
        for (Break b : breaks) {
            if (b.durationMin() <= 0) {
                problems.add("break-duration-invalid");
            } else if (!b.flexible()) {
                if (b.start() == null || b.end() == null) {
                    problems.add("break-times-required");
                    continue;
                }
                int s = offset(b.start());
                int e = offset(b.end());
                if (e <= s) {
                    e = e + 1440;
                }
                if (s >= spanMinutes() || e > spanMinutes()) {
                    problems.add("break-outside-shift");
                } else if (e - s != b.durationMin()) {
                    problems.add("break-duration-mismatch");
                }
            } else if (b.start() != null || b.end() != null) {
                problems.add("flexible-break-has-times");
            }
            if (b.splitGap() && (b.paid() || b.flexible())) {
                problems.add("split-gap-unpaid-fixed");
            }
        }
        List<int[]> placed = placedBreaks();
        for (int i = 1; i < placed.size(); i++) {
            if (placed.get(i)[0] < placed.get(i - 1)[1]) {
                problems.add("breaks-overlap");
                break;
            }
        }
        if (workingMinutes() <= 0) {
            problems.add("breaks-exceed-shift");
        }
        return problems.stream().distinct().toList();
    }

    /** Minutes from the shift start to {@code t} (0..1439), wrapping past midnight. */
    public int offset(LocalTime t) {
        int m = (t.toSecondOfDay() - start.toSecondOfDay()) / 60;
        return Math.floorMod(m, 1440);
    }

    private List<int[]> placedBreaks() {
        List<int[]> out = new ArrayList<>();
        for (Break b : breaks) {
            if (!b.flexible() && b.start() != null && b.end() != null && b.durationMin() > 0) {
                int s = offset(b.start());
                out.add(new int[] {s, s + b.durationMin()});
            }
        }
        out.sort(Comparator.comparingInt(a -> a[0]));
        return out;
    }
}
