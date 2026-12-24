package vn.yourhrm.core.api;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The outcome of one staffing-plan line in {@link HeadcountProposalResolved} (CORE-P2-33).
 *
 * @param planLineId          the plan line ({@code rec.staffing_plan_line}, soft reference)
 * @param positionId          the Core position of the line, null for a proposed position
 * @param proposedPositionRef the plan's key of a proposed position (null when the line has a position)
 * @param outcome             {@code APPLIED} (the position FTE budget was overwritten from the effective date),
 *                            {@code SKIPPED} (not applied: left out of a partial application, dismissed, or its
 *                            position was not in effect), {@code UNCHANGED} (the budget already had this value) or
 *                            {@code NO_POSITION} (no Core position yet; Core never creates one by itself)
 * @param fte                 the planned (absolute) FTE of the line
 */
public record HeadcountProposalLineOutcome(UUID planLineId, UUID positionId, String proposedPositionRef,
        String outcome, BigDecimal fte) {

    public static final String APPLIED = "APPLIED";
    public static final String SKIPPED = "SKIPPED";
    public static final String UNCHANGED = "UNCHANGED";
    public static final String NO_POSITION = "NO_POSITION";
}
