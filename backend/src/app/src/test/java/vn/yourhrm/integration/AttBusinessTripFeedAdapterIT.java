package vn.yourhrm.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.attendance.api.BusinessTripApproved;
import vn.yourhrm.saas.internal.application.bus.DeliveryWorker;
import vn.yourhrm.saas.internal.application.bus.OutboxRelay;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;

/**
 * ATT-P2C-08 (IN-16, BR-PPL-113): T&amp;A's {@code att.BusinessTripApproved} outbox events reach People's
 * {@code hr.expense_business_trip} over the Phase-1 bus; a cancellation sets CANCELLED; the same outbox event
 * delivered twice is written once (People's inbox, keyed by T&amp;A's outbox event id).
 */
class AttBusinessTripFeedAdapterIT extends IntegrationTest {

    @Autowired
    OutboxRelay relay;

    @Autowired
    DeliveryWorker worker;

    @Autowired
    AttBusinessTripFeedAdapter adapter;

    @Autowired
    JsonMapper json;

    void deliverAll() {
        for (int i = 0; i < 5; i++) {
            relay.drain(1000);
            worker.drain(1000);
        }
    }

    BusinessTripApproved trip(UUID tenant, UUID le, UUID tripId, UUID employment, String status) {
        LocalDate from = LocalDate.of(2027, 3, 2);
        return new BusinessTripApproved(tenant, le, tripId, employment, Ids.newId(), from, from.plusDays(2), "FULL",
                "MORNING", new BigDecimal("2.5"), "Đà Nẵng", false, "VN", null, "PRJ-1", status, false);
    }

    /** Writes the event into T&amp;A's outbox as {@code AttOutbox} does; returns its id. */
    UUID outbox(BusinessTripApproved e) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into att.outbox_event (tenant_id, id, legal_entity_id, aggregate_type, aggregate_id, event_type,
                       schema_version, effective_date, is_retro, payload)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))""", e.tenantId(), id, e.legalEntityId(),
                e.aggregateType(), e.aggregateId(), e.eventType(), e.schemaVersion(), java.sql.Date.valueOf(
                        e.effectiveDate()), e.retro(), json.writeValueAsString(e));
        return id;
    }

    Map<String, Object> projection(UUID tripId) {
        return ADMIN.queryForMap("""
                select status, employment_id, start_date, end_date, start_part, end_part, destination, source_event_id
                  from hr.expense_business_trip where id = ?""", tripId);
    }

    @Test
    void approvedAndCancelledTripsReachThePeopleProjectionOnceEach() {
        UUID tenant = FIX.tenant("att-trip-feed");
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID employment = Ids.newId();
        UUID tripId = Ids.newId();

        BusinessTripApproved approved = trip(tenant, le, tripId, employment, "APPROVED");
        UUID approvedEvent = outbox(approved);
        deliverAll();
        Map<String, Object> row = projection(tripId);
        assertThat(row.get("status")).isEqualTo("APPROVED");
        assertThat(row.get("employment_id")).isEqualTo(employment);
        assertThat(row.get("start_date").toString()).isEqualTo("2027-03-02");
        assertThat(row.get("end_date").toString()).isEqualTo("2027-03-04");
        assertThat(row.get("destination")).isEqualTo("Đà Nẵng");
        assertThat(row.get("source_event_id")).isEqualTo(approvedEvent);
        assertThat(ADMIN.queryForObject("""
                select count(*) from hr.inbox_message where tenant_id = ? and event_id = ? and status = 'PROCESSED'""",
                Integer.class, tenant, approvedEvent)).isOne();

        // the same outbox event delivered again: DUPLICATE, nothing written a second time
        BusEvent again = new BusEvent(approvedEvent, BusinessTripApproved.TYPE, 1, "att", tenant, le,
                "business_trip", tripId, Instant.now(), approved.startDate(), null, false, false,
                json.writeValueAsString(approved));
        ADMIN.update("update hr.expense_business_trip set destination = 'x' where id = ?", tripId);
        TenantContext.runWith(new TenantContext(tenant, null, null, "t", null), () -> adapter.handle(again));
        assertThat(projection(tripId).get("destination")).isEqualTo("x");
        assertThat(ADMIN.queryForObject("select count(*) from hr.inbox_message where tenant_id = ? and event_id = ?",
                Integer.class, tenant, approvedEvent)).isOne();

        // cancelled by T&A
        UUID cancelEvent = outbox(trip(tenant, le, tripId, employment, "CANCELLED"));
        deliverAll();
        assertThat(projection(tripId)).containsEntry("status", "CANCELLED").containsEntry("source_event_id",
                cancelEvent);

        // approved again with the same trip id (changed trip): the projection is overwritten
        outbox(trip(tenant, le, tripId, employment, "APPROVED"));
        deliverAll();
        assertThat(projection(tripId)).containsEntry("status", "APPROVED").containsEntry("destination", "Đà Nẵng");
    }
}
