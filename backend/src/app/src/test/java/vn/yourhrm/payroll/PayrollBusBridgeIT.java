package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.SeparationEvents.EmployeeTerminated;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.saas.internal.application.bus.DeliveryWorker;
import vn.yourhrm.saas.internal.application.bus.OutboxRelay;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;

/**
 * Payroll's and T&A's in-process People listeners are also on the event bus as a safety net (ListenerBridge): the bus copy of
 * an event the listener already handled is a DUPLICATE in the same inbox consumer (the content id of the record read
 * back from the outbox equals the in-process one, so nothing is applied twice), and an event the in-process path
 * missed (only in the outbox, e.g. the instance died after commit) is delivered by the bus.
 */
class PayrollBusBridgeIT extends IntegrationTest {

    static final LocalDate HIRE = LocalDate.of(2027, 1, 1);
    static final LocalDate END = LocalDate.of(2027, 3, 31);

    @Autowired
    JsonMapper json;

    @Autowired
    HrOutbox hrOutbox;

    @Autowired
    @Qualifier(HrDb.TX)
    PlatformTransactionManager hrTm;

    @Autowired
    OutboxRelay relay;

    @Autowired
    DeliveryWorker worker;

    @Test
    void handledEventsAreDuplicatesAndMissedOnesAreDelivered() throws Exception {
        UUID tenant = FIX.tenant("bus-bridge");
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID employment = Ids.newId();
        EmployeeHired hired = hired(tenant, le, employment);
        TenantContext ctx = new TenantContext(tenant, null, null, "it-bridge", null);
        // People's real outbox: the row AND the in-process event, which Payroll's listeners handle after commit
        TenantContext.callWith(ctx, () -> new TransactionTemplate(hrTm).execute(s -> hrOutbox.publish(hired)));
        assertThat(profileStatus(tenant, employment)).isEqualTo("ACTIVE");
        List<String> before = inbox(tenant);
        assertThat(before).contains("pay.PeopleProjection:PROCESSED");
        List<String> attBefore = attInbox(tenant);
        assertThat(attBefore).contains("att.EmploymentProjection:PROCESSED");

        relay.drain(500);
        worker.drain(500);
        assertThat(ADMIN.queryForList("""
                select payload ->> 'consumer' || ':' || state from saas.job
                 where tenant_id = ? and payload ->> 'event_type' = 'people.EmployeeHired' order by 1""",
                String.class, tenant))
                .contains("pay.PeopleProjection:SUCCEEDED", "pay.PayGroupAssignment:SUCCEEDED",
                        "att.EmploymentProjection:SUCCEEDED")
                .noneMatch(s -> s.endsWith(":DEAD"));
        assertThat(inbox(tenant)).as("the bus copies were duplicates").isEqualTo(before);
        assertThat(attInbox(tenant)).as("T&A too").isEqualTo(attBefore);

        // an event only in the outbox (the in-process delivery was lost): the bus applies it
        UUID event = Ids.newId();
        ADMIN.update("""
                insert into hr.outbox_event (tenant_id, id, legal_entity_id, aggregate_type, aggregate_id, event_type,
                       employment_id, payload)
                values (?, ?, ?, 'employment', ?, 'people.EmployeeTerminated', ?, cast(? as jsonb))""",
                tenant, event, le, employment, employment, json.writeValueAsString(new EmployeeTerminated(tenant, le,
                        hired.personId(), employment, END, Ids.newId(), null, "RESIGNATION", null, null, END, END,
                        null, null, null, List.of(), null, null, false)));
        relay.drain(500);
        worker.drain(500);
        assertThat(profileStatus(tenant, employment)).isEqualTo("TERMINATED");
        assertThat(inbox(tenant)).contains("pay.PeopleProjection:PROCESSED");
    }

    static EmployeeHired hired(UUID tenant, UUID le, UUID employment) {
        return new EmployeeHired(tenant, le, Ids.newId(), employment, HIRE, false, "NEW", "BR-001", "Nguyễn Bus", HIRE,
                null, null, "EMPLOYEE", null, null, null, null, null, null, null, null, null, null, List.of());
    }

    static String profileStatus(UUID tenant, UUID employment) {
        return ADMIN.queryForObject("select employment_status from pay.employee_pay_profile where tenant_id = ? "
                + "and employment_id = ?", String.class, tenant, employment);
    }

    static List<String> attInbox(UUID tenant) {
        return ADMIN.queryForList("""
                select consumer || ':' || status from att.inbox_message where tenant_id = ?
                 order by consumer, received_at, event_id""", String.class, tenant);
    }

    static List<String> inbox(UUID tenant) {
        return ADMIN.queryForList("""
                select consumer || ':' || status from pay.inbox_message where tenant_id = ?
                 order by consumer, received_at, event_id""", String.class, tenant);
    }
}
