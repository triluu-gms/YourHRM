package vn.yourhrm.core.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code core.PositionChanged} (BR-CORE-022): a position was created or changed from {@code effectiveFrom}.
 * {@code change}: CREATED, CHANGED, STATUS_CHANGED (freeze / reactivate / close), MOVED_BY_REORG, CLOSED_BY_REORG,
 * VERSION_REMOVED. Carries the values in effect from that date so Recruitment can block new requisitions for a
 * frozen seat (P-03 step 5) and People can re-check position control. No personal data.
 */
public record PositionChanged(UUID tenantId, UUID positionId, String code, String change, LocalDate effectiveFrom,
        UUID legalEntityId, UUID orgUnitId, UUID jobTitleId, String status, BigDecimal fteBudget, UUID reorgPackageId) {

    public static final String TYPE = "core.PositionChanged";
}
