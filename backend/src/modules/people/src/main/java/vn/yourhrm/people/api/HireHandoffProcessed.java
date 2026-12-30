package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.HireHandoffProcessed} (GAP-019, BR-PPL-050..053 / BR-REC-050): People's answer to a Recruitment
 * hand-off ({@code rec.CandidateHired}). ACCEPTED: HR created the person (or used the matched one), the PRE_HIRE
 * employment, the first assignment, the draft contract and the salary record; REJECTED: HR refused the hand-off with a
 * reason. Shape agreed with Recruitment's {@code HandoffResultConsumer} contract: {@code hireId, status, personId,
 * employmentId, assignmentId, contractId, reasonCode, reason}. No P3 (D7).
 *
 * @param status ACCEPTED or REJECTED
 */
public record HireHandoffProcessed(UUID tenantId, UUID legalEntityId, UUID hireId, String status, UUID personId,
        UUID employmentId, UUID assignmentId, UUID contractId, String reasonCode, String reason,
        LocalDate startDate) implements PeopleEvent {

    public static final String TYPE = "people.HireHandoffProcessed";
    public static final String ACCEPTED = "ACCEPTED";
    public static final String REJECTED = "REJECTED";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public LocalDate effectiveDate() {
        return startDate;
    }
}
