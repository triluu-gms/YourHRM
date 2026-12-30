package vn.yourhrm.recruitment.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code rec.InternalTransferAccepted} (REC-P2, BR-REC-053): the hire of an internal candidate is an instruction to
 * People to change the existing employment (new assignment / transfer, new salary) through People's own job-change and
 * salary-change process, not a new hire (R2-02 §5 #24, GAP-021). Same idempotency key and pull API as
 * {@link CandidateHired}; no salary in the payload (D7 / D-rec-dev4-01: pulled as group COMPENSATION).
 *
 * @param employmentId the internal candidate's current employment
 */
public record InternalTransferAccepted(UUID tenantId, UUID legalEntityId, UUID hireId, UUID applicationId,
        UUID candidateId, UUID employmentId, UUID offerId, int offerVersion, UUID requisitionId,
        CandidateHired.Assignment assignment, List<String> availableGroups) implements HireEvent {

    public static final String TYPE = "rec.InternalTransferAccepted";

    public InternalTransferAccepted {
        availableGroups = availableGroups == null ? List.of() : List.copyOf(availableGroups);
    }

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "hire_handoff";
    }

    @Override
    public UUID aggregateId() {
        return hireId;
    }

    @Override
    public LocalDate effectiveDate() {
        return assignment == null ? null : assignment.startDate();
    }
}
