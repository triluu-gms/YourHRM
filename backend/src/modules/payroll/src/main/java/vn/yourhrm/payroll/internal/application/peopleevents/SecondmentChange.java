package vn.yourhrm.payroll.internal.application.peopleevents;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Payroll's view of a People secondment (biệt phái) change (BR-PAY-086 P2). People P2 Dev1
 * ({@code dev1/ppl-p2-assignment-org}, event {@code people.SecondmentChanged}) is not merged into {@code pay/p2}: this
 * record is what Payroll needs of it, so the intake, its storage and its screen exist already.
 *
 * <p>PAY-INTEGRATE: Dev4 / People P2 Dev1 - add a {@code @TransactionalEventListener} for
 * {@code vn.yourhrm.people.api.SecondmentChanged} in {@link PeopleEventListener} mapping its fields onto this record
 * (status STARTED / CHANGED / ENDED, the host legal entity and who pays) and calling
 * {@link PeopleEventIntakeService#onSecondment}.
 *
 * @param status STARTED | CHANGED | ENDED
 * @param payBy  HOME | HOST: which legal entity pays during the secondment (null = not said)
 */
public record SecondmentChange(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID secondmentId, String status, UUID hostLegalEntityId, LocalDate startDate,
        LocalDate endDate, String payBy) {
}
