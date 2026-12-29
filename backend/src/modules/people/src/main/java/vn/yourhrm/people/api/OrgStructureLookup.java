package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * Lookup of Core's org units and positions as of a date (IN-02 / IN-03; US-PPL-033/034). Implemented by People's
 * {@code CoreOrgStructureLookup} over Core's {@code core.api.OrgStructure} and {@code Positions} (CORE-P2-39), so
 * People validates the soft references of an assignment and walks the position hierarchy for position-based managers.
 *
 * <p>Fallback {@link #NONE} (only in a context without Core): {@link #available()} is false; org unit and position ids
 * are then accepted unvalidated and a manager cannot be derived from a position.
 */
public interface OrgStructureLookup {

    /** {@code active}: false when the unit's version on the date is CLOSED. */
    record OrgUnitRef(UUID id, UUID legalEntityId, UUID locationId, boolean active) {
    }

    /** {@code reportsToPositionId}: the manager position (next level up), null at the top. */
    record PositionRef(UUID id, UUID orgUnitId, UUID legalEntityId, UUID jobTitleId, UUID reportsToPositionId,
            String status) {
    }

    boolean available();

    /** The org unit version in effect on {@code asOf}; empty when it does not exist then. */
    Optional<OrgUnitRef> orgUnit(UUID orgUnitId, LocalDate asOf);

    /** The position version in effect on {@code asOf}; empty when it does not exist then. */
    Optional<PositionRef> position(UUID positionId, LocalDate asOf);

    /** Fallback without Core (unit tests, slices). */
    OrgStructureLookup NONE = new OrgStructureLookup() {
        @Override
        public boolean available() {
            return false;
        }

        @Override
        public Optional<OrgUnitRef> orgUnit(UUID orgUnitId, LocalDate asOf) {
            return Optional.empty();
        }

        @Override
        public Optional<PositionRef> position(UUID positionId, LocalDate asOf) {
            return Optional.empty();
        }

        @Override
        public String toString() {
            return "OrgStructureLookup.NONE (no Core: references unvalidated)";
        }
    };
}
