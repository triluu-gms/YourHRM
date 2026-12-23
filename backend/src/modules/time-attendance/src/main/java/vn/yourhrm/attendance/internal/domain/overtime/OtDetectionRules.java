package vn.yourhrm.attendance.internal.domain.overtime;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Overtime detected from punches (BR-ATT-043): the presence outside the shift (daily processing's OT candidate time)
 * that no request covers, cut into continuous pieces; each piece shorter than the minimum block is ignored and the rest
 * is rounded down to the rounding step from its start. Pure and deterministic.
 */
public final class OtDetectionRules {

    private OtDetectionRules() {
    }

    public record Span(Instant start, Instant end) {

        public long minutes() {
            return Duration.between(start, end).toMinutes();
        }
    }

    /** A detected piece; {@code auto} = inside the AUTO policy's daily limit. */
    public record Piece(Instant start, Instant end, int minutes, boolean auto) {
    }

    /** {@code actual} minus {@code covered}, merged and sorted. */
    public static List<Span> uncovered(List<Span> actual, List<Span> covered) {
        List<Span> out = new ArrayList<>(merge(actual));
        for (Span c : merge(covered)) {
            List<Span> next = new ArrayList<>();
            for (Span a : out) {
                if (!c.end().isAfter(a.start()) || !c.start().isBefore(a.end())) {
                    next.add(a);
                    continue;
                }
                if (c.start().isAfter(a.start())) {
                    next.add(new Span(a.start(), c.start()));
                }
                if (c.end().isBefore(a.end())) {
                    next.add(new Span(c.end(), a.end()));
                }
            }
            out = next;
        }
        return out;
    }

    /**
     * The counted pieces: each uncovered span of at least {@code minBlockMin} minutes, rounded down to
     * {@code roundingMin} from its start; then the first {@code autoMaxMin} counted minutes of the day (null = none)
     * are marked auto, splitting a piece at the limit.
     */
    public static List<Piece> pieces(List<Span> uncovered, int minBlockMin, int roundingMin, Integer autoMaxMin) {
        List<Piece> out = new ArrayList<>();
        long autoLeft = autoMaxMin == null ? 0 : autoMaxMin;
        for (Span s : uncovered) {
            long m = s.minutes();
            if (m <= 0 || m < minBlockMin) {
                continue;
            }
            long counted = (m / roundingMin) * roundingMin;
            if (counted <= 0) {
                continue;
            }
            Instant start = s.start();
            if (autoLeft > 0) {
                long a = Math.min(autoLeft, counted);
                out.add(new Piece(start, start.plusSeconds(a * 60), (int) a, true));
                autoLeft -= a;
                start = start.plusSeconds(a * 60);
                counted -= a;
            }
            if (counted > 0) {
                out.add(new Piece(start, start.plusSeconds(counted * 60), (int) counted, false));
            }
        }
        return out;
    }

    public static int total(List<Span> spans) {
        return (int) spans.stream().mapToLong(Span::minutes).sum();
    }

    static List<Span> merge(List<Span> spans) {
        List<Span> sorted = spans.stream().filter(s -> s.end().isAfter(s.start()))
                .sorted(Comparator.comparing(Span::start)).toList();
        List<Span> out = new ArrayList<>();
        for (Span s : sorted) {
            if (!out.isEmpty() && !s.start().isAfter(out.getLast().end())) {
                Span last = out.removeLast();
                out.add(new Span(last.start(), s.end().isAfter(last.end()) ? s.end() : last.end()));
            } else {
                out.add(s);
            }
        }
        return out;
    }
}
