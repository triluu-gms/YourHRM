package vn.yourhrm.recruitment.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code rec.StaffingPlanApproved} (BRD 05 P7, BR-REC-004): a staffing plan version was approved. Carries the approved
 * FTE / headcount per org unit and position and the proposed positions, for the Core position API (Core C-25: the Core
 * position FTE budget stays the authoritative seat budget) and reporting. The <b>cost</b> budget stays in Recruitment
 * and is not in the payload. Core has no position-write API yet: until it has, the lines stay
 * {@code core_sync_status = PENDING} and this event is the hand-over.
 */
public record StaffingPlanApproved(UUID tenantId, UUID planId, UUID legalEntityId, String planCode, int planVersion,
        UUID supersededPlanId, LocalDate periodStart, LocalDate periodEnd, List<Line> lines) {

    public static final String TYPE = "rec.StaffingPlanApproved";

    public StaffingPlanApproved {
        lines = List.copyOf(lines);
    }

    /**
     * @param positionId          null for a proposed position
     * @param proposedPositionRef the proposal key until Core creates the position
     */
    public record Line(UUID lineId, UUID orgUnitId, UUID positionId, String proposedPositionRef, UUID jobTitleId,
            UUID gradeId, int plannedHc, BigDecimal plannedFte) {
    }

    public String eventType() {
        return TYPE;
    }
}
