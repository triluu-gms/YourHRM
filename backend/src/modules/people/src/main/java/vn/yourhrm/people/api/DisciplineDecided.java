package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.DisciplineDecided} (BR-PPL-080, BRD OUT-26, Dev3 ppl-p2): a discipline decision was approved through
 * the Core workflow. Consumers: Payroll (an EXTEND_RAISE postpones the step increase by {@code sanctionTo}), the
 * reporting store. A DISMISSAL still needs its separation (ground DISMISSAL) to end the employment. No description or
 * evidence (D7). Material liability (damages) is a separate {@code people.MaterialLiabilityDecided}: a discipline never
 * carries money (art. 127).
 *
 * @param sanctionCode REPRIMAND | EXTEND_RAISE | DEMOTION | DISMISSAL
 * @param sanctionTo   end of an EXTEND_RAISE period, null otherwise
 * @param expungeDate  planned expungement (null for DISMISSAL)
 */
public record DisciplineDecided(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID caseId, UUID decisionId, String decisionNo, String sanctionCode,
        LocalDate sanctionFrom, LocalDate sanctionTo, LocalDate expungeDate) implements PeopleEvent {

    @Override
    public String eventType() {
        return "people.DisciplineDecided";
    }
}
