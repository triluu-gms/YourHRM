package vn.yourhrm.core.api;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * SPI implemented by People (consumer-declared, ADR-0001 decision 3; CORE-P2-41): the job title and org unit of an
 * employment's primary assignment on a date, so {@link UserDirectory} can show "who is this" next to a display name.
 * Evaluated in the current {@code TenantContext}, without a user permission check. Ids only (Core resolves the
 * names); employments without an assignment on the date are absent from the result.
 *
 * <p>Without an implementation ({@link #NONE}) the directory shows names only.
 */
public interface EmploymentPlacements {

    record Placement(UUID jobTitleId, UUID orgUnitId) {
    }

    Map<UUID, Placement> placements(Collection<UUID> employmentIds, LocalDate asOf);

    // CORE-INTEGRATE: People implements this over hr.assignment (PRIMARY line, current version).
    EmploymentPlacements NONE = (employmentIds, asOf) -> Map.of();
}
