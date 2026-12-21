package vn.yourhrm.recruitment.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code rec.RequisitionStatusChanged} (BRD 05 P8, BR-REC-009/019): a requisition was approved, cancelled, closed or
 * filled, so Core can mark the position as "in recruitment" (and clear the mark). BRD P8 names the variants
 * {@code RequisitionApproved / Cancelled / Filled}; the event catalogue (gap-analysis §6) has one event with the variant
 * as a field, which is what this is ({@code change}: APPROVED, ON_HOLD, RESUMED, CANCELLED, CLOSED, FILLED). No salary
 * data (D7 minimal payload). Written to {@code rec.outbox_event} in the transaction of the change and published
 * in-process.
 *
 * @param openVacancies vacancies still open after the change ({@code vacancies - filled - reserved}, 0 once final)
 */
public record RequisitionStatusChanged(UUID tenantId, UUID requisitionId, String code, UUID legalEntityId,
        UUID orgUnitId, UUID positionId, String change, String status, int vacancies, int filledCount,
        int reservedCount, int openVacancies, LocalDate effectiveDate) {

    public static final String TYPE = "rec.RequisitionStatusChanged";

    public String eventType() {
        return TYPE;
    }
}
