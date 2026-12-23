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

    /**
     * The positions of one org unit (not its subtree) in effect on {@code asOf}, vacant ones included, by code. People
     * lists the seats of a unit with their occupancy (BR-PPL-038, BR-CORE-024).
     */
    List<PositionInfo> inOrgUnit(UUID orgUnitId, LocalDate asOf);

    /**
     * {@code decision}: OK, WARN (SOFT mode: the assignment may go ahead, show {@code reasons}) or BLOCK (STRICT).
     * {@code mode} is the effective {@code core.position_control} value for the legal entity on the date.
     */
    record ControlResult(String mode, String decision, List<String> reasons, BigDecimal fteBudget,
            BigDecimal filledFte, BigDecimal remainingFte) {
    }

    /**
     * Position control for assigning {@code fte} of an employee to {@code positionId} (null = no position) in
     * {@code legalEntityId} from {@code from}. {@code excludingEmploymentId} is not counted as a holder (a change of
     * the same employee's assignment). Reasons: {@code position-required}, {@code unknown-position},
     * {@code position-not-active}, {@code position-frozen}, {@code position-full}, {@code position-other-legal-entity}.
     */
    // CORE-INTEGRATE: People's assignment service calls this before saving an assignment (BR-CORE-023).
    ControlResult checkAssignment(UUID legalEntityId, UUID positionId, BigDecimal fte, LocalDate from,
            UUID excludingEmploymentId);
}
