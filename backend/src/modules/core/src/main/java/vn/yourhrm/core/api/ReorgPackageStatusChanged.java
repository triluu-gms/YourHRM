package vn.yourhrm.core.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code core.ReorgPackageStatusChanged} (BR-CORE-014, GAP-053): a reorganisation package moved to {@code status}
 * (PENDING_APPROVAL, APPROVED, SCHEDULED, ACTIVATING, ACTIVE, ACTIVATED_WITH_ERRORS, REJECTED, CANCELLED, DRAFT when
 * withdrawn). {@code moved} / {@code failed} are People's mapping counts once known, else null.
 */
public record ReorgPackageStatusChanged(UUID tenantId, UUID packageId, String packageCode, String previousStatus,
        String status, LocalDate effectiveDate, Integer moved, Integer failed) {

    public static final String TYPE = "core.ReorgPackageStatusChanged";
}
