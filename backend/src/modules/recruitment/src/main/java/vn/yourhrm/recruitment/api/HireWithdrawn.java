package vn.yourhrm.recruitment.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code rec.HireWithdrawn} (REC-P3, BR-REC-046/052): the candidate reneged after the hand-off and before the start;
 * People cancels what it prepared for {@code hireId} (pre-hire employment, draft contract, salary record).
 *
 * @param employmentId People's employment when the hand-off had been accepted, else null
 */
public record HireWithdrawn(UUID tenantId, UUID legalEntityId, UUID hireId, UUID employmentId, String reasonCode,
        LocalDate effectiveDate) implements HireEvent {

    public static final String TYPE = "rec.HireWithdrawn";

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
}
