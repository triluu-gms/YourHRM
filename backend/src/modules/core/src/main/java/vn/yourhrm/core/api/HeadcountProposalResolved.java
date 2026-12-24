package vn.yourhrm.core.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code core.HeadcountProposalResolved} (C-25, CORE-P2-33): an admin applied or dismissed the headcount change
 * proposal Core made from an approved staffing plan version ({@code rec.StaffingPlanApproved}). Recruitment consumes
 * it to update the sync status of its plan lines. Ids, codes, dates and FTE only; no personal data (D7).
 *
 * @param proposalId     the Core proposal
 * @param planId         the source plan version ({@code rec.staffing_plan}, soft reference)
 * @param planVersion    the source plan version number
 * @param effectiveDate  the plan period start: the FTE budgets change from it
 * @param status         {@code APPLIED} or {@code DISMISSED}
 * @param note           the dismissal reason, or the optional note of an application (null when none)
 * @param lines          the outcome of every line of the proposal
 */
public record HeadcountProposalResolved(UUID tenantId, UUID proposalId, UUID planId, String planCode, int planVersion,
        UUID legalEntityId, LocalDate effectiveDate, String status, String note,
        List<HeadcountProposalLineOutcome> lines) {

    public static final String TYPE = "core.HeadcountProposalResolved";

    public static final String APPLIED = "APPLIED";
    public static final String DISMISSED = "DISMISSED";

    public HeadcountProposalResolved {
        lines = lines == null ? List.of() : List.copyOf(lines);
    }
}
