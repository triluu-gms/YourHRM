package vn.yourhrm.payroll.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Lock status of a legal entity (BR-PAY-087, IF-PAY-P-20, US-PAY-025; Core C-16 / BR-CORE-015): derived from the
 * payroll runs of every pay group of the legal entity, so Core can warn about or block retroactive organisation and
 * legal-entity changes. A period is locked once a run of it is APPROVED, PAID or CLOSED (COMPARISON runs never lock);
 * an unlocked run being redone ({@code unlock_seq > 0}, not re-approved yet) is reported as {@code unlocking}.
 * Evaluated in the current {@code TenantContext} without a user permission check (system-to-system).
 */
public interface LegalEntityPayLocks {

    /**
     * One pay group of the legal entity.
     *
     * @param lockedThrough  the last day (inclusive) of the latest locked period, null when none
     * @param lockedStatus   the status of the run that locks {@code lockedThrough}
     * @param unlocking      a run of the group was unlocked and is not approved again yet
     * @param unlockingFrom  the start of the earliest period being redone after an unlock
     */
    record GroupLock(UUID payGroupId, String payGroupCode, LocalDate lockedThrough, String lockedStatus,
            boolean unlocking, LocalDate unlockingFrom) {
    }

    /**
     * @param lockedThrough  the latest {@code lockedThrough} over the groups (null: nothing locked)
     * @param locked         {@code asOf} falls on or before {@code lockedThrough}: a change effective on
     *                       {@code asOf} touches a locked payroll period
     */
    record Status(UUID legalEntityId, LocalDate asOf, LocalDate lockedThrough, boolean locked, boolean unlocking,
            List<GroupLock> groups) {
    }

    Status status(UUID legalEntityId, LocalDate asOf);
}
