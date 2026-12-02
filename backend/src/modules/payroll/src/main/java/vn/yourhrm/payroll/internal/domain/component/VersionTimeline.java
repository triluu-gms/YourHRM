package vn.yourhrm.payroll.internal.domain.component;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The ACTIVE versions of one component form a timeline without overlaps (Pattern A, DDL
 * {@code component_version_period_ex}). Pure functions: resolve the version in force on a date, and plan the
 * activation of a DRAFT.
 */
public final class VersionTimeline {

    /** A version on the timeline. */
    public record Dated(UUID id, EffectivePeriod period) {
    }

    /**
     * Outcome of {@link #planActivation}: either {@code conflicts} (activation refused) or, when allowed, an optional
     * open-ended version to end on the candidate's start date ({@code toClose}, may be {@code null}).
     */
    public record ActivationPlan(List<Dated> conflicts, Dated toClose) {

        public boolean allowed() {
            return conflicts.isEmpty();
        }
    }

    private VersionTimeline() {
    }

    /** The ACTIVE version whose period contains {@code date}, if any. */
    public static Optional<Dated> inForce(List<Dated> active, LocalDate date) {
        return active.stream().filter(v -> v.period().contains(date)).findFirst();
    }

    /**
     * Plans the activation of {@code candidate} among the {@code active} versions (the candidate itself is ignored).
     * Overlaps are refused, except, when {@code closeOpenEnded} is set, a single overlap with a version that starts
     * before the candidate and is either open-ended or ends exactly where the candidate ends (a successor created by
     * "supersede" takes over the rest of its predecessor's period): that version is ended on the candidate's start
     * date ("new terms from date X"). A bounded version is never shortened in any other way, so no day loses or
     * changes coverage except from the candidate's start.
     */
    public static ActivationPlan planActivation(Dated candidate, List<Dated> active, boolean closeOpenEnded) {
        List<Dated> overlapping = active.stream()
                .filter(v -> !v.id().equals(candidate.id()) && v.period().overlaps(candidate.period()))
                .sorted(Comparator.comparing(v -> v.period().validFrom()))
                .toList();
        if (overlapping.isEmpty()) {
            return new ActivationPlan(List.of(), null);
        }
        if (closeOpenEnded && overlapping.size() == 1) {
            Dated only = overlapping.getFirst();
            boolean takesOverTail = only.period().isOpenEnded()
                    || only.period().validTo().equals(candidate.period().validTo());
            if (takesOverTail && only.period().validFrom().isBefore(candidate.period().validFrom())) {
                return new ActivationPlan(List.of(), only);
            }
        }
        return new ActivationPlan(overlapping, null);
    }
}
