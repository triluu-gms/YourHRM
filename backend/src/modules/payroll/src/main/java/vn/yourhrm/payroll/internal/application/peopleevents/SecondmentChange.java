package vn.yourhrm.payroll.internal.application.peopleevents;

import java.time.LocalDate;
import java.util.UUID;
import vn.yourhrm.people.api.SecondmentChanged;

/**
 * Payroll's view of a People secondment (biệt phái) change (BR-PAY-086 P2, BR-PPL-034): what Payroll needs of
 * {@code people.SecondmentChanged} ({@link PeopleEventListener} maps it with {@link #of}). The secondment is the
 * People assignment line ({@code assignmentKey}), stable across its versions.
 *
 * @param status STARTED | ENDED | CANCELLED (People), CHANGED (reserved)
 * @param payBy  HOME | HOST: which legal entity pays during the secondment (null = not said)
 */
public record SecondmentChange(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID secondmentId, String status, UUID hostLegalEntityId, LocalDate startDate,
        LocalDate endDate, String payBy, boolean costRecharge, UUID payingLegalEntityId) {

    /** Maps the People event: who pays is HOME / HOST when the paying legal entity is one of the two, else null. */
    public static SecondmentChange of(SecondmentChanged e) {
        UUID paying = e.payingLegalEntityId();
        String payBy = paying == null ? null
                : paying.equals(e.hostLegalEntityId()) ? "HOST"
                : paying.equals(e.legalEntityId()) ? "HOME" : null;
        UUID line = e.assignmentKey() != null ? e.assignmentKey() : e.assignmentId();
        return new SecondmentChange(e.tenantId(), e.legalEntityId(), e.personId(), e.employmentId(),
                e.effectiveDate(), line, e.status(), e.hostLegalEntityId(), e.startDate(), e.endDate(), payBy,
                e.costRecharge(), paying);
    }
}
