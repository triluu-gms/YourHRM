package vn.yourhrm.core.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Positions for other modules (BR-CORE-022/023, P-05 lookups): bulk lookup as of a date and the position-control
 * check People runs before an assignment ({@code core.position_control} = OFF / SOFT / STRICT). Evaluated in the
 * current {@code TenantContext}, without a user permission check (system-to-system).
 */
public interface Positions {

    record PositionInfo(UUID id, String code, String title, UUID jobTitleId, UUID orgUnitId, UUID legalEntityId,
            UUID locationId, UUID costCentreId, UUID reportsToPositionId, UUID gradeMinId, UUID gradeMaxId,
            BigDecimal fteBudget, String status, boolean critical, LocalDate validFrom, LocalDate validTo) {
    }

    List<PositionInfo> find(Collection<UUID> positionIds, LocalDate asOf);

    default Optional<PositionInfo> find(UUID positionId, LocalDate asOf) {
        return find(List.of(positionId), asOf).stream().findFirst();
    }

    /** Reason codes of {@link ControlResult#reasons()}. */
    String POSITION_REQUIRED = "position-required";
    String UNKNOWN_POSITION = "unknown-position";
    String POSITION_OTHER_LEGAL_ENTITY = "position-other-legal-entity";
    String POSITION_CLOSED = "position-closed";
    String POSITION_NOT_ACTIVE = "position-not-active";
    String POSITION_FROZEN = "position-frozen";
    String POSITION_FULL = "position-full";

    /**
     * The positions of one org unit (not its subtree) in effect on {@code asOf}, vacant ones included, by code. People
     * lists the seats of a unit with their occupancy (BR-PPL-038, BR-CORE-024).
     */
    List<PositionInfo> inOrgUnit(UUID orgUnitId, LocalDate asOf);

    /**
     * Outcome of {@link #checkAssignment}.
     *
     * @param mode                  effective {@code core.position_control} of the legal entity on {@code asOf}: OFF,
     *                              SOFT or STRICT
     * @param decision              OK (save), WARN (save and show {@code reasons}) or BLOCK (refuse)
     * @param reasons               reason codes in a stable order (constants of {@link Positions}); empty when OK
     * @param fteBudget             the position's FTE budget on {@code asOf}, null without a known position
     * @param filledFte             FTE held by others (the checked employment excluded) on {@code asOf}
     * @param remainingFte          budget minus filled, never below 0
     * @param requestedFte          the FTE checked (1.00 when the caller passed none)
     * @param asOf                  the date checked (the assignment's effective date, today when none was given)
     * @param positionId            the position checked, null when none was given
     * @param positionOrgUnitId     the position's org unit on {@code asOf} (People may compare it with the
     *                              assignment's unit)
     * @param positionLegalEntityId the position's legal entity on {@code asOf}
     * @param positionStatus        PROPOSED / ACTIVE / FROZEN / CLOSED on {@code asOf}, null when unknown
     */
    record ControlResult(String mode, String decision, List<String> reasons, BigDecimal fteBudget,
            BigDecimal filledFte, BigDecimal remainingFte, BigDecimal requestedFte, LocalDate asOf, UUID positionId,
            UUID positionOrgUnitId, UUID positionLegalEntityId, String positionStatus) {

        public boolean blocked() {
            return "BLOCK".equals(decision);
        }

        public boolean warning() {
            return "WARN".equals(decision);
        }
    }

    /**
     * Position control of an assignment (BR-CORE-023). CORE-P2-38: this is the single rule; People calls it before
     * saving an assignment and follows the decision (BLOCK: refuse, WARN: save and show the reasons, OK: save).
     *
     * <p>Checks {@code fte} (null = 1.00) of an employee on {@code positionId} (null = no position) in
     * {@code legalEntityId} (null = tenant-level setting, no legal entity comparison) from {@code from} (null = today).
     * The holding of {@code excludingEmploymentId} is not counted (a change of the same employee's assignment).
     *
     * <p>Two kinds of reasons:
     * <ul>
     *   <li>Integrity, BLOCK in every mode, OFF included: {@code unknown-position} (no version of the position on the
     *       date), {@code position-other-legal-entity} (the position belongs to another legal entity),
     *       {@code position-closed}.</li>
     *   <li>Control, BLOCK in STRICT, WARN in SOFT, ignored in OFF: {@code position-required} (STRICT only: an
     *       assignment without a position; SOFT accepts it), {@code position-not-active} (PROPOSED),
     *       {@code position-frozen}, {@code position-full} (the requested FTE is above the remaining budget).</li>
     * </ul>
     * The decision is the strictest of its reasons. Holders come from People's {@link PositionHolders} on the date;
     * only that one day is checked (a budget change later in the assignment's period is not looked at). Evaluated in
     * the current {@code TenantContext}, without a user permission check.
     */
    ControlResult checkAssignment(UUID legalEntityId, UUID positionId, BigDecimal fte, LocalDate from,
            UUID excludingEmploymentId);
}
