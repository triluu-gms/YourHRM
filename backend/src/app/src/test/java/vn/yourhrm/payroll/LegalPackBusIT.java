package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.saas.internal.application.bus.DeliveryWorker;
import vn.yourhrm.saas.internal.application.bus.OutboxRelay;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestBusProbe;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * P10 step 5 over the event bus: SaaS publishes {@code saas.LegalParameterPackPublished} once, on the sentinel tenant;
 * the bus fans it out to every live tenant for the EACH_TENANT consumers ({@code core.LegalPackApplied},
 * {@code people.LegalPackApplied}, {@code pay.LegalPackApplied}) and runs each in that tenant's context. A calculated
 * run the change reaches becomes stale; a terminated tenant gets nothing; a fan-out job for a consumer that takes the
 * event only once is refused.
 */
class LegalPackBusIT extends IntegrationTest {

    static final List<String> CONSUMERS = List.of("core.LegalPackApplied", "pay.LegalPackApplied",
            "people.LegalPackApplied", "saas.LegalPackNotice");

    @Autowired
    OutboxRelay relay;

    @Autowired
    DeliveryWorker worker;

    @Test
    void aPublishedPackReachesEveryLiveTenantsPayroll() throws Exception {
        UUID tenant = FIX.tenant("bus-pack");
        UUID run = calculatedFebruaryRun(tenant);
        UUID gone = FIX.tenant("bus-pack-gone");
        ADMIN.update("update saas.tenant set state = 'TERMINATED' where id = ?", gone);

        UUID global = ADMIN.queryForObject("select sys.global_tenant_id()", UUID.class);
        UUID event = Ids.newId();
        ADMIN.update("""
                insert into saas.outbox_event (tenant_id, id, aggregate_type, aggregate_id, event_type, payload)
                values (?, ?, 'legal_param_pack', ?, 'saas.LegalParameterPackPublished', cast(? as jsonb))""",
                global, event, Ids.newId(), """
                        {"packId":"%s","packCode":"VN-IT","packVersion":999002,"supersededPackId":null,
                         "supersededPackVersion":999001,"changedKeys":["LEAVE.ANNUAL_DAYS","PIT.BRACKETS"],
                         "effectiveDate":"2027-01-01"}""".formatted(Ids.newId()));
        relay.drain(500);

        assertThat(ADMIN.queryForList("""
                select payload ->> 'consumer' from saas.job
                 where tenant_id = ? and payload ->> 'event_id' = ? and (payload ->> 'fanout')::boolean
                 order by 1""", String.class, tenant, event.toString())).containsExactlyElementsOf(CONSUMERS);
        assertThat(ADMIN.queryForObject("select count(*) from saas.job where payload ->> 'event_id' = ? "
                + "and tenant_id in (?, ?)", Integer.class, event.toString(), gone, global)).isZero();

        worker.drain(500);
        assertThat(ADMIN.queryForList("""
                select state from saas.job where tenant_id = ? and payload ->> 'event_id' = ?""", String.class,
                tenant, event.toString())).containsOnly("SUCCEEDED").hasSize(CONSUMERS.size());
        assertThat(ADMIN.queryForObject("select stale_reason from pay.payroll_run where tenant_id = ? and id = ?",
                String.class, tenant, run)).isEqualTo("LEGAL_PACK");
        assertThat(ADMIN.queryForObject("""
                select status from pay.inbox_message where tenant_id = ? and consumer = 'pay.LegalPackApplied'""",
                String.class, tenant)).isEqualTo("PROCESSED");
        // People has nothing to re-derive (insurance.multi_contract_rule did not change)
        assertThat(ADMIN.queryForObject("""
                select status from hr.inbox_message where tenant_id = ? and consumer = 'people.LegalPackApplied'
                   and event_id = ?""", String.class, tenant, event)).isEqualTo("SKIPPED");

        // a fan-out job for a consumer that takes global events once (under PlatformContext) is refused
        UUID probe = Ids.newId();
        ADMIN.update("""
                insert into saas.outbox_event (tenant_id, id, aggregate_type, aggregate_id, event_type, payload,
                       published_at)
                values (?, ?, 'it', ?, ?, '{}', now())""", global, probe, Ids.newId(), TestBusProbe.GLOBAL_EVENT);
        ADMIN.update("""
                insert into saas.job (tenant_id, queue, job_type, payload, idempotency_key)
                select ?, 'events', 'bus.Deliver', jsonb_build_object('source_schema', 'saas', 'event_id', id::text,
                       'event_created_at', created_at::text, 'event_type', event_type, 'consumer', 'core.ItBusProbe',
                       'fanout', true), 'forged-fanout'
                  from saas.outbox_event where id = ?""", tenant, probe);
        worker.drain(50);
        assertThat(ADMIN.queryForObject("""
                select state from saas.job where tenant_id = ? and idempotency_key = 'forged-fanout'""", String.class,
                tenant)).isEqualTo("DEAD");
    }

    @Test
    void aTenantsNewOverrideSetMakesItsOlderRunsStale() throws Exception {
        UUID tenant = FIX.tenant("bus-override");
        UUID run = calculatedFebruaryRun(tenant);                     // calculated with override version 0
        overridesActivated(tenant, 1, "LEAVE.ANNUAL_DAYS", "");       // not a payroll key
        overridesActivated(tenant, 2, "PIT.FAMILY_DEDUCTION",          // another legal entity's override
                ",\"tenantWide\":false,\"legalEntityIds\":[\"%s\"]".formatted(Ids.newId()));
        relay.drain(500);
        worker.drain(500);
        assertThat(ADMIN.queryForObject("select stale_reason from pay.payroll_run where tenant_id = ? and id = ?",
                String.class, tenant, run)).isNull();

        overridesActivated(tenant, 3, "PIT.FAMILY_DEDUCTION", "");    // an event without the LE fields: tenant-wide
        relay.drain(500);
        worker.drain(500);

        assertThat(ADMIN.queryForList("""
                select state from saas.job where tenant_id = ? and payload ->> 'consumer' = 'pay.LegalOverridesApplied'
                """, String.class, tenant)).containsExactly("SUCCEEDED", "SUCCEEDED", "SUCCEEDED");
        assertThat(ADMIN.queryForObject("select stale_reason from pay.payroll_run where tenant_id = ? and id = ?",
                String.class, tenant, run)).isEqualTo("LEGAL_OVERRIDE");
        assertThat(ADMIN.queryForList("""
                select status from pay.inbox_message where tenant_id = ? and consumer = 'pay.LegalOverridesApplied'
                 order by received_at""", String.class, tenant)).containsExactly("SKIPPED", "PROCESSED", "PROCESSED");
    }

    // ---------------------------------------------------------------- helpers

    UUID calculatedFebruaryRun(UUID tenant) throws Exception {
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID role = FIX.role(tenant, "PAY_BUS", false, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE);
        TestUser admin = FIX.user(tenant, "bus-pack-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID group = UUID.fromString(JsonPath.read(mvc.perform(post("/api/v1/payroll/pay-groups").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"code":"VP","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,"payDayMonthOffset":1,
                         "stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id"));
        LocalDate feb = LocalDate.of(2027, 2, 1);
        return RunFixtures.run(ADMIN, tenant, group,
                RunFixtures.period(ADMIN, tenant, group, feb, feb.withDayOfMonth(28)), le, "CALCULATED");
    }

    static void overridesActivated(UUID tenant, int version, String key, String extra) {
        ADMIN.update("""
                insert into saas.outbox_event (tenant_id, id, aggregate_type, aggregate_id, event_type, payload)
                values (?, ?, 'legal_param_override_set', ?, 'saas.LegalParameterOverridesActivated',
                        cast(? as jsonb))""", tenant, Ids.newId(), tenant, """
                        {"tenantId":"%s","overrideSetId":"%s","overrideVersion":%d,"supersededOverrideSetId":null,
                         "changedKeys":["%s"],"effectiveDate":"2027-01-01"%s}""".formatted(tenant, Ids.newId(),
                        version, key, extra));
    }
}
