package vn.yourhrm.payroll.internal.domain.paygroup;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Places a new pay-group assignment span over the ACTIVE assignment rows of one employment (BR-PAY-085, Pattern A:
 * one pay group per employment at any date). Pure: it returns the row changes, the store applies them in the order
 * given (shortened / cancelled rows first, so the projection of T&amp;A, which keeps no status, never sees two rows
 * overlap).
 *
 * <ul>
 * <li>a row that starts before the new span and ends inside it is shortened to end where the new span starts;</li>
 * <li>a row that starts inside the new span and ends after it starts where the new span ends;</li>
 * <li>a row around the new span is split: shortened, and its tail inserted after the span (same group, source,
 * rule and reason);</li>
 * <li>a row inside the span is replaced: the first such row is reused for the new span (same id, so a consumer
 * that keeps no status upserts it), the others are cancelled.</li>
 * </ul>
 * Dates are [from, to): {@code to} exclusive, null = open.
 */
public final class AssignmentPlanner {

    private AssignmentPlanner() {
    }

    /** One assignment row; {@code id} null for a row still to be inserted. */
    public record Span(UUID id, UUID payGroupId, LocalDate from, LocalDate to, String source, UUID ruleId,
            String reasonCode) {

        public Span {
            Objects.requireNonNull(payGroupId, "payGroupId");
            Objects.requireNonNull(from, "from");
            if (to != null && !to.isAfter(from)) {
                throw new IllegalArgumentException("empty span " + from + " - " + to);
            }
        }

        public boolean covers(LocalDate d) {
            return !d.isBefore(from) && (to == null || d.isBefore(to));
        }

        boolean overlaps(LocalDate f, LocalDate t) {
            return (t == null || from.isBefore(t)) && (to == null || to.isAfter(f));
        }

        Span withDates(LocalDate f, LocalDate t) {
            return new Span(id, payGroupId, f, t, source, ruleId, reasonCode);
        }

        Span withId(UUID newId) {
            return new Span(newId, payGroupId, from, to, source, ruleId, reasonCode);
        }

        /** Same group, source, rule, reason and dates. */
        public boolean sameAs(Span o) {
            return payGroupId.equals(o.payGroupId) && from.equals(o.from) && Objects.equals(to, o.to)
                    && Objects.equals(source, o.source) && Objects.equals(ruleId, o.ruleId)
                    && Objects.equals(reasonCode, o.reasonCode);
        }
    }

    /** A change to apply. */
    public sealed interface Change {
    }

    /** An existing row takes new dates (shortened or moved start). */
    public record Reshape(Span before, Span after) implements Change {
    }

    /** An existing row is cancelled. */
    public record Cancel(Span row) implements Change {
    }

    /** An existing row is reused for other values (group, dates, source, rule, reason). */
    public record Replace(Span before, Span after) implements Change {
    }

    /** A new row. */
    public record Insert(Span row) implements Change {
    }

    /**
     * The changes that place {@code placed} (its id is ignored) over {@code active}; empty when a row already holds
     * exactly the same values.
     */
    public static List<Change> place(List<Span> active, Span placed) {
        LocalDate f = placed.from();
        LocalDate t = placed.to();
        List<Span> overlapping = active.stream().filter(s -> s.overlaps(f, t))
                .sorted(Comparator.comparing(Span::from)).toList();
        if (overlapping.size() == 1 && overlapping.getFirst().sameAs(placed.withId(overlapping.getFirst().id()))) {
            return List.of();
        }
        List<Change> first = new ArrayList<>();
        List<Change> last = new ArrayList<>();
        Span reused = null;
        for (Span s : overlapping) {
            boolean startsBefore = s.from().isBefore(f);
            boolean endsAfter = t != null && (s.to() == null || s.to().isAfter(t));
            if (startsBefore && endsAfter) {
                first.add(new Reshape(s, s.withDates(s.from(), f)));
                last.add(new Insert(new Span(null, s.payGroupId(), t, s.to(), s.source(), s.ruleId(),
                        s.reasonCode())));
            } else if (startsBefore) {
                first.add(new Reshape(s, s.withDates(s.from(), f)));
            } else if (endsAfter) {
                first.add(new Reshape(s, s.withDates(t, s.to())));
            } else if (reused == null) {
                reused = s;
            } else {
                first.add(new Cancel(s));
            }
        }
        List<Change> out = new ArrayList<>(first);
        out.add(reused == null ? new Insert(placed.withId(null)) : new Replace(reused, placed.withId(reused.id())));
        out.addAll(last);
        return out;
    }

    /**
     * The changes that end the employment's rows on {@code endExclusive} (termination: the day after the
     * termination date, P8-03): rows starting on or after it are cancelled, the row around it is shortened.
     */
    public static List<Change> endAt(List<Span> active, LocalDate endExclusive) {
        List<Change> out = new ArrayList<>();
        for (Span s : active) {
            if (!s.from().isBefore(endExclusive)) {
                out.add(new Cancel(s));
            } else if (s.to() == null || s.to().isAfter(endExclusive)) {
                out.add(new Reshape(s, s.withDates(s.from(), endExclusive)));
            }
        }
        return out;
    }

    /** The row covering {@code d}, if any. */
    public static java.util.Optional<Span> covering(List<Span> active, LocalDate d) {
        return active.stream().filter(s -> s.covers(d)).findFirst();
    }

    /** Start of the first row after {@code d} (the end of a gap starting at {@code d}), or null. */
    public static LocalDate nextStart(List<Span> active, LocalDate d) {
        return active.stream().map(Span::from).filter(x -> x.isAfter(d)).min(Comparator.naturalOrder())
                .orElse(null);
    }
}
