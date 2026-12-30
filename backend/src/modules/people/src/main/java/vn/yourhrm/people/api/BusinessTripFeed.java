package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * People's inbox for T&amp;A business trips (IN-16 {@code att.BusinessTripApproved}, ATT-P-08; BR-PPL-113). T&amp;A owns
 * trips; People keeps a projection ({@code hr.expense_business_trip}) only to prefill and check business-trip expense
 * claims and cash advances. Called by the event-bus adapter inside the tenant's {@code TenantContext}; idempotent on
 * {@code eventId} ({@code hr.inbox_message}).
 *
 * <p>ATT-P2C-08 (decision-log §21): wired by the bus consumer {@code vn.yourhrm.integration.AttBusinessTripFeedAdapter}
 * in the app module (People may not depend on T&amp;A), deduped on the id of T&amp;A's outbox event. Fields of the same
 * name, {@code status} kept; {@code durationDays}, {@code projectCode} and {@code retro} are dropped. A changed trip
 * arrives as CANCELLED + APPROVED, or APPROVED again with the same {@code tripId} (the projection is overwritten).
 */
public interface BusinessTripFeed {

    /** One approved (or, with {@code status} CANCELLED / REJECTED, withdrawn) trip; dates inclusive. */
    record TripChange(UUID tripId, UUID employmentId, UUID legalEntityId, LocalDate startDate, LocalDate endDate,
            String startPart, String endPart, String destination, boolean overseas, String countryCode,
            UUID costCentreId, String status) {
    }

    IntegrationInbox.Outcome businessTripChanged(UUID eventId, TripChange change);
}
