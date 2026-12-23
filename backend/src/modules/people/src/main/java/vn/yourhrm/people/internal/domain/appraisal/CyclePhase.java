package vn.yourhrm.people.internal.domain.appraisal;

/**
 * Phases of an appraisal cycle in their order (process P6): planning → goal setting → mid-year review → self review →
 * manager review → calibration → closed (final ratings locked). A cycle only moves forward; phases may be skipped
 * (e.g. no mid-year review). CANCELLED is terminal and reachable from any open phase.
 */
public enum CyclePhase {
    PLANNING, GOAL_SETTING, MID_REVIEW, SELF_REVIEW, MANAGER_REVIEW, CALIBRATION, CLOSED, CANCELLED;

    public boolean open() {
        return this != CLOSED && this != CANCELLED;
    }

    public boolean canAdvanceTo(CyclePhase target) {
        if (!open()) {
            return false;
        }
        if (target == CANCELLED) {
            return true;
        }
        return target.ordinal() > ordinal();
    }
}
