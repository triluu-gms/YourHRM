package vn.yourhrm.people.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Dev1 ppl-p2: Core's positions as People needs them for the incumbency view and position control (BR-PPL-038,
 * BR-CORE-022/023/024): the FTE budget, status and the effective {@code core.position_control} mode. Core P2 publishes
 * {@code vn.yourhrm.core.api.Positions} on branch {@code dev1/core-p2-org-position} (not integrated yet); until then
 * {@link #NONE} applies (no budget known, control OFF) and the integration tests register a fake.
 *
 * <p>// PPL-INTEGRATE: Dev1 Core P2 - adapter over core.api.Positions#find (fteBudget, status) and
 * Positions#checkAssignment (mode); then People implements core.api.PositionHolders / OrgUnitMembers with
 * PositionIncumbencyService#holders / #members.
 */
public interface PositionDirectory {

    /**
     * @param status      PROPOSED, ACTIVE, FROZEN or CLOSED (Core)
     * @param controlMode OFF, SOFT or STRICT ({@code core.position_control} of the legal entity on the date)
     */
    record PositionBudget(UUID positionId, String code, String title, UUID legalEntityId, UUID orgUnitId,
            BigDecimal fteBudget, String status, String controlMode) {
    }

    boolean available();

    /** Positions in effect on {@code asOf} by id (unknown ids are absent). */
    Map<UUID, PositionBudget> budgets(Collection<UUID> positionIds, LocalDate asOf);

    /** Positions of an org unit in effect on {@code asOf} (vacant ones included). */
    List<PositionBudget> ofOrgUnit(UUID orgUnitId, LocalDate asOf);

    PositionDirectory NONE = new PositionDirectory() {
        @Override
        public boolean available() {
            return false;
        }

        @Override
        public Map<UUID, PositionBudget> budgets(Collection<UUID> positionIds, LocalDate asOf) {
            return Map.of();
        }

        @Override
        public List<PositionBudget> ofOrgUnit(UUID orgUnitId, LocalDate asOf) {
            return List.of();
        }

        @Override
        public String toString() {
            return "PositionDirectory.NONE (Core positions not integrated: no budget, control OFF)";
        }
    };
}
