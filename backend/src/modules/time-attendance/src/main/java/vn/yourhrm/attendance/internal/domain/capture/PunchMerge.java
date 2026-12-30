package vn.yourhrm.attendance.internal.domain.capture;

import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

/**
 * Merge of duplicate punches (BR-ATT-026): a punch of the same employee within the window (default 60 s) of an
 * already accepted punch, from any terminal or channel, is stored as {@code MERGED} into that punch (evidence is kept,
 * daily processing reads only VALID punches). The kept punch is the one stored first; a re-sent offline buffer whose
 * punches arrive late therefore merges into the live ones. Window 0 = no merge.
 */
public final class PunchMerge {

    private PunchMerge() {
    }

    /** An accepted punch of the employment. */
    public record Kept(UUID id, Instant punchAt) {
    }

    /** The accepted punch {@code at} merges into, if any: the nearest one within {@code window} (inclusive). */
    public static Optional<Kept> into(Collection<Kept> accepted, Instant at, Duration window) {
        if (window.isZero() || window.isNegative()) {
            return Optional.empty();
        }
        Kept best = null;
        long bestGap = Long.MAX_VALUE;
        for (Kept k : accepted) {
            long gap = Math.abs(Duration.between(k.punchAt(), at).toMillis());
            if (gap <= window.toMillis() && gap < bestGap) {
                best = k;
                bestGap = gap;
            }
        }
        return Optional.ofNullable(best);
    }
}
