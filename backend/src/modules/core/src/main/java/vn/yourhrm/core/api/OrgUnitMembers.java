package vn.yourhrm.core.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * SPI implemented by People (C-10 assignment lookup, BR-CORE-014): the employees with an active assignment in an org
 * unit on a date. Core lists them when a reorg package merges, splits or dissolves the unit, so each one is mapped to
 * a target unit (and optionally a position) before activation; activation is refused while one is unmapped. Display
 * data only (employee number and name, no identity numbers). Evaluated in the current {@code TenantContext} without a
 * user permission check.
 */
public interface OrgUnitMembers {

    record Member(UUID employmentId, UUID assignmentKey, String employeeNo, String displayName, UUID positionId) {
    }

    List<Member> activeIn(UUID orgUnitId, LocalDate on);

    // CORE-INTEGRATE: People implements this over hr.assignment; until then no unit has members.
    OrgUnitMembers NONE = (orgUnitId, on) -> List.of();
}
