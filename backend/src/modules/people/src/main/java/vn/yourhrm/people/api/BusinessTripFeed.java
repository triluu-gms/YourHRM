package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * People's inbox for T&amp;A business trips (IN-16 {@code att.BusinessTripApproved}, ATT-P-08; BR-PPL-113). T&amp;A owns
 * trips; People keeps a projection ({@code hr.expense_business_trip}) only to prefill and check business-trip expense
 * claims and cash advances. Called by the event-bus adapter inside the tenant's {@code TenantContext}; idempotent on
 * {@code eventId} ({@code hr.inbox_message}).
 *
 * <p>PPL-INTEGRATE: T&amp;A (BR-ATT-070, P2) - publish {@code att.BusinessTripApproved} / its change and cancellation
 * and wire the adapter to {@link #businessTripChanged}; T&amp;A has no such event yet.
 */
public interface BusinessTripFeed {

    /** One approved (or, with {@code status} CANCELLED / REJECTED, withdrawn) trip; dates inclusive. */
    record TripChange(UUID tripId, UUID employmentId, UUID legalEntityId, LocalDate startDate, LocalDate endDate,
            String startPart, String endPart, String destination, boolean overseas, String countryCode,
            UUID costCentreId, String status) {
    }

    IntegrationInbox.Outcome businessTripChanged(UUID eventId, TripChange change);
}
