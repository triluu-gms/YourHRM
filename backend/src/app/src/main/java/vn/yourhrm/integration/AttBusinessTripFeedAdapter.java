package vn.yourhrm.integration;

import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.api.BusinessTripApproved;
import vn.yourhrm.people.api.BusinessTripFeed;
import vn.yourhrm.people.api.BusinessTripFeed.TripChange;
import vn.yourhrm.people.api.IntegrationInbox.Outcome;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * ATT-P2C-08 (IN-16, BR-PPL-113): T&amp;A's {@code att.BusinessTripApproved} into People's {@link BusinessTripFeed}, the
 * projection {@code hr.expense_business_trip} used to prefill and check business-trip expense claims and cash
 * advances. It lives in the app module because People may not depend on T&amp;A (T&amp;A depends on People), like
 * {@link RecruitmentHireHandoffSource}.
 *
 * <ul>
 *   <li>A bus consumer ({@value #NAME}), so People dedupes on the id of T&amp;A's outbox event ({@code hr.inbox_message});
 *       the bus runs it with the event's tenant bound and retries it when People fails.</li>
 *   <li>Mapping: fields of the same name; {@code status} kept (APPROVED / CANCELLED); {@code durationDays},
 *       {@code projectCode} and {@code retro} are dropped (People computes the per diem by day and half day itself;
 *       PAY-P2C-11: the project code is not project time).</li>
 *   <li>A changed trip arrives as CANCELLED for the old one then APPROVED for the new one, or APPROVED again with the
 *       same {@code tripId}: the projection is overwritten by {@code tripId}.</li>
 * </ul>
 */
@Component
class AttBusinessTripFeedAdapter implements BusConsumer {

    static final String NAME = "people.AttBusinessTripFeed";

    private final BusinessTripFeed feed;
    private final JsonMapper json;

    AttBusinessTripFeedAdapter(BusinessTripFeed feed, JsonMapper json) {
        this.feed = feed;
        this.json = json;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public Set<String> eventTypes() {
        return Set.of(BusinessTripApproved.TYPE);
    }

    @Override
    public void handle(BusEvent event) {
        BusinessTripApproved e = json.readValue(event.payload(), BusinessTripApproved.class);
        Outcome outcome = feed.businessTripChanged(event.eventId(), map(e));
        if (outcome == Outcome.FAILED) {
            throw new IllegalStateException(event.eventType() + " failed in People (" + NAME + ")");
        }
    }

    static TripChange map(BusinessTripApproved e) {
        return new TripChange(e.tripId(), e.employmentId(), e.legalEntityId(), e.startDate(), e.endDate(),
                e.startPart(), e.endPart(), e.destination(), e.overseas(), e.countryCode(), e.costCentreId(),
                e.status());
    }
}
