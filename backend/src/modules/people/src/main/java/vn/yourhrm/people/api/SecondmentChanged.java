package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.SecondmentChanged} (OUT-05, catalogue gap-analysis §6; BRD names SecondmentStarted / SecondmentEnded;
 * BR-PPL-034): an employee is seconded to another legal entity of the tenant without ending the employment at the home
 * legal entity. Status STARTED on the first day, ENDED on the day after the last day, CANCELLED when an approved
 * secondment is cancelled before it starts. Consumers: Payroll (paying legal entity, cost re-charge), T&amp;A (host
 * calendar), Core (data scope). No amounts, no P3 (D7).
 *
 * @param legalEntityId        the home legal entity (employer of the employment)
 * @param hostLegalEntityId    where the employee works during the secondment
 * @param payingLegalEntityId  who pays during the secondment (home or host)
 * @param costRecharge         the home legal entity re-charges the cost to the host
 * @param endDate              last day of the secondment (inclusive)
 */
public record SecondmentChanged(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, String status, UUID assignmentId, UUID assignmentKey, UUID hostLegalEntityId,
        UUID payingLegalEntityId, boolean costRecharge, LocalDate startDate, LocalDate endDate, UUID orgUnitId,
        UUID positionId, UUID jobTitleId, UUID decisionId, boolean retro, String earliestAffectedPeriod)
        implements PeopleEvent {

    @Override
    public String eventType() {
        return "people.SecondmentChanged";
    }
}
