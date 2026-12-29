package vn.yourhrm.attendance.internal.application.period;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

/**
 * More blocking items of the close checklist (BR-ATT-074) contributed by other T&amp;A areas (Dev4 ta-p2: pending
 * trips / WFH of BR-ATT-070, manager sign-off of BR-ATT-078). Every item is waivable by HR with a reason.
 */
public interface CloseChecklistContributor {

    /**
     * Item code to count (0 = no item) for the period's days {@code [from, to]}; {@code employmentId} set for a
     * leaver's early close, null for the period.
     */
    Map<String, Long> items(UUID periodId, UUID legalEntityId, LocalDate from, LocalDate to, UUID employmentId);
}
