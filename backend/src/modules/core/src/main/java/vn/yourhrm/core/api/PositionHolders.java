package vn.yourhrm.core.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * SPI implemented by People (consumer-declared, ADR-0001 decision 3): who holds a position on a date and with what
 * FTE. Core combines it with its FTE budget for the position occupancy (BR-CORE-024: budget, filled, vacant), the
 * org chart (BR-CORE-016: holders, vacancy flag) and position control (BR-CORE-023). Evaluated in the current
 * {@code TenantContext}, without a user permission check (Core filters by its own scope). Display data only: no
 * identity numbers, no salary (D7).
 *
 * <p>Without an implementation nobody holds any position ({@link #NONE}).
 */
public interface PositionHolders {

    /**
     * @param fte             the holder's FTE on the seat (1.00 = full time); concurrent assignments count their FTE
     * @param photoDocumentId the person's photo in the document service, if any
     */
    record Holder(UUID employmentId, String employeeNo, String displayName, BigDecimal fte, String assignmentType,
            UUID photoDocumentId) {
    }

    /** Holders by position id (positions without holders may be absent from the map). */
    Map<UUID, List<Holder>> holders(Collection<UUID> positionIds, LocalDate asOf);

    // CORE-INTEGRATE: People (hr.assignment.position_id + fte) implements this; until then no seat is filled.
    PositionHolders NONE = (positionIds, asOf) -> Map.of();
}
