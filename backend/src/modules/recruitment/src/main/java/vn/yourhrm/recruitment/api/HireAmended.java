package vn.yourhrm.recruitment.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code rec.HireAmended} (REC-P3, BR-REC-046/052): after the hand-off and before the start, the terms changed (a new
 * accepted offer version or a new start date). People re-pulls the changed groups by {@code hireId}; no P3 and no
 * salary in the payload (D7 / D-rec-dev4-01).
 *
 * @param amendSeq      1, 2, ... per hire (ordering at People)
 * @param changedGroups e.g. ASSIGNMENT, COMPENSATION, START_DATE
 */
public record HireAmended(UUID tenantId, UUID legalEntityId, UUID hireId, int amendSeq, UUID offerId,
        int offerVersion, CandidateHired.Assignment assignment, List<String> changedGroups, String reasonCode)
        implements HireEvent {

    public static final String TYPE = "rec.HireAmended";

    public HireAmended {
        changedGroups = changedGroups == null ? List.of() : List.copyOf(changedGroups);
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
