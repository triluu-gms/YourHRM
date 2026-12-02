package vn.yourhrm.payroll.internal.domain.component;

import java.util.List;

/**
 * BR-PAY-004 / US-PAY-011: a change never alters a component version that a submitted or approved payroll run used.
 * Pure rule; the usages come from the config snapshots of the runs (see {@code ConfigSnapshot}).
 *
 * <p>A run "uses" a version when its config snapshot contains the version; what it used is the part of the version's
 * period that falls in the run's pay period. A change to the version is allowed only if, afterwards, the version still
 * covers every such part with the same content. Content of an ACTIVE version never changes (only DRAFTs are edited),
 * so the rule is about its period:
 *
 * <ul>
 * <li>retiring (or deleting) it removes it from every date: refused while any protected run uses it;
 * <li>ending it on date D (activation of a successor with {@code closeOpenEnded}, supersede) is refused when a
 * protected run used it on or after D; ending it after the last used day is allowed, otherwise a component used once
 * could never change again.
 * </ul>
 *
 * Protected runs (D2: results freeze at SUBMITTED): SUBMITTED, APPROVED, PAID, CLOSED, REVERSED and UNLOCKED (an
 * unlocked run still points to the snapshot of its approved results until it is recalculated), plus any run that was
 * ever approved ({@code approved_at} set). DRAFT, CALCULATED, REJECTED and CANCELLED runs are not protected: they are
 * recalculated from a fresh snapshot.
 */
public final class ApprovedRunGuard {

    public static final List<String> PROTECTED_RUN_STATUSES = List.of("SUBMITTED", "APPROVED", "PAID", "CLOSED",
            "REVERSED", "UNLOCKED");

    private ApprovedRunGuard() {
    }

    /**
     * The usages that a change of a version from {@code current} to {@code proposed} would break; {@code proposed}
     * {@code null} means the version is removed (retired or deleted). Empty: the change is allowed.
     */
    public static List<RunUsage> broken(EffectivePeriod current, EffectivePeriod proposed, List<RunUsage> usages) {
        if (proposed == null) {
            return List.copyOf(usages);
        }
        return usages.stream()
                .filter(u -> current.intersection(u.period()).map(used -> !proposed.covers(used)).orElse(false))
                .toList();
    }
}
