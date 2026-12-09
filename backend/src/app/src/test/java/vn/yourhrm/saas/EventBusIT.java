package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.saas.internal.application.bus.DeliveryWorker;
import vn.yourhrm.saas.internal.application.bus.OutboxRelay;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestBusProbe;

/**
 * The Phase-1 event bus (ADR-0004 rev. 2): the relay turns outbox rows into one {@code bus.Deliver} job per subscribed
 * consumer (pointer only) and marks them published; the worker delivers in the event's tenant (platform context for a
 * global event), retries with back-off and parks a delivery as DEAD after the last attempt; a forged job never reaches
 * a consumer. End to end: People's month-end headcount becomes SaaS billable usage per legal entity × module, deduped
 * on redelivery, and the operator's usage report bills max(committed seats, billable persons).
 */
class EventBusIT extends IntegrationTest {

    @Autowired
    OutboxRelay relay;

    @Autowired
    DeliveryWorker worker;

    @Autowired
    TestBusProbe probe;

    @Test
    void relayDeliversRetriesAndParksDeadDeliveries() {
        UUID tenant = FIX.tenant("bus-probe");
        UUID ok = outbox("core", tenant, TestBusProbe.TENANT_EVENT, "{\"fail\": false}");
        UUID bad = outbox("core", tenant, TestBusProbe.TENANT_EVENT, "{\"fail\": true}");
        UUID global = outbox("saas", ADMIN.queryForObject("select sys.global_tenant_id()", UUID.class),
                TestBusProbe.GLOBAL_EVENT, "{\"fail\": false}");
        UUID nobody = outbox("core", tenant, "core.ItNobodyListens", "{}");

        relay.drain(500);
        assertThat(ADMIN.queryForObject("select count(*) from core.outbox_event where id in (?, ?, ?) "
                + "and published_at is not null", Integer.class, ok, bad, nobody)).isEqualTo(3);
        Map<String, Object> job = ADMIN.queryForMap("""
                select queue, job_type, idempotency_key, payload::text as payload from saas.job
                 where payload ->> 'event_id' = ?""", ok.toString());
        assertThat(job).containsEntry("queue", "events").containsEntry("job_type", "bus.Deliver")
                .containsEntry("idempotency_key", "core.ItBusProbe:" + ok);
        assertThat((String) job.get("payload")).doesNotContain("fail");          // a pointer, never the payload
        assertThat(ADMIN.queryForObject("select count(*) from saas.job where payload ->> 'event_id' = ?",
                Integer.class, nobody.toString())).isZero();

        worker.drain(50);
        assertThat(probe.calls(ok)).singleElement()
                .satisfies(c -> assertThat(c.boundTenant()).isEqualTo(tenant));
        assertThat(probe.calls(global)).singleElement()
                .satisfies(c -> assertThat(c.platform()).isTrue());
        assertThat(state(ok)).isEqualTo("SUCCEEDED");
        assertThat(state(global)).isEqualTo("SUCCEEDED");
        assertThat(probe.calls(bad)).hasSize(3);                                  // yhrm.bus.max-attempts=3
        assertThat(state(bad)).isEqualTo("DEAD");
        assertThat(ADMIN.queryForObject("select last_error from saas.job where payload ->> 'event_id' = ?",
                String.class, bad.toString())).contains("probe told to fail");

        // a job forged by a module role (pointing at another tenant's event) never reaches the consumer
        UUID other = FIX.tenant("bus-forged");
        ADMIN.update("""
                insert into saas.job (tenant_id, queue, job_type, payload, idempotency_key)
                values (?, 'events', 'bus.Deliver', jsonb_build_object('source_schema', 'core', 'event_id', ?::text,
                        'event_created_at', (select created_at from core.outbox_event where id = ?)::text,
                        'event_type', 'core.ItBusProbe', 'consumer', 'core.ItBusProbe'), 'forged')""",
                other, ok, ok);
        worker.drain(50);
        assertThat(probe.calls(ok)).hasSize(1);
        assertThat(ADMIN.queryForObject("select state from saas.job where tenant_id = ? and idempotency_key = 'forged'",
                String.class, other)).isEqualTo("DEAD");
    }

    @Test
    void monthEndHeadcountBecomesBillableUsage() throws Exception {
        String sfx = Ids.newId().toString().substring(24);
        UUID tenant = FIX.tenant("bus-bill");
        UUID le1 = FIX.legalEntity(tenant, "LE1-" + sfx);
        UUID le2 = FIX.legalEntity(tenant, "LE2-" + sfx);
        UUID plan = Ids.newId();
        ADMIN.update("insert into saas.plan (id, code, name_vi, name_en) values (?, ?, 'Gói', 'Plan')", plan,
                "BUS-" + sfx);
        UUID pv = Ids.newId();
        ADMIN.update("""
                insert into saas.plan_version (id, plan_id, plan_version, modules, valid_from)
                values (?, ?, 1, '["core","hr","pay"]', date '2020-01-01')""", pv, plan);
        ADMIN.update("""
                insert into saas.subscription (tenant_id, id, plan_version_id, billing_cycle, start_date, committed_seats)
                values (?, ?, ?, 'MONTHLY', date '2020-01-01', 30)""", tenant, Ids.newId(), pv);
        ADMIN.update("""
                insert into saas.entitlement (tenant_id, id, legal_entity_id, feature_key, is_enabled, source, valid_from)
                values (?, ?, ?, 'module.pay', false, 'OVERRIDE', date '2020-01-01')""", tenant, Ids.newId(), le2);

        LocalDate monthEnd = YearMonth.now().atEndOfMonth();
        UUID e1 = outbox("hr", tenant, "people.HeadcountSnapshotTaken", headcount(tenant, le1, monthEnd, true, 12));
        UUID e2 = outbox("hr", tenant, "people.HeadcountSnapshotTaken", headcount(tenant, le2, monthEnd, true, 25));
        UUID daily = outbox("hr", tenant, "people.HeadcountSnapshotTaken",
                headcount(tenant, le1, monthEnd.minusDays(1), false, 11));
        relay.drain(500);
        worker.drain(50);
        assertThat(state(e1)).isEqualTo("SUCCEEDED");
        assertThat(state(daily)).isEqualTo("SUCCEEDED");

        assertThat(ADMIN.queryForList("""
                select module_code || ':' || quantity::int as row from saas.usage_record
                 where tenant_id = ? and metric_code = 'BILLABLE_PERSON' and legal_entity_id = ? order by 1""",
                String.class, tenant, le1)).containsExactly("core:12", "hr:12", "pay:12");
        assertThat(ADMIN.queryForList("""
                select module_code || ':' || quantity::int as row from saas.usage_record
                 where tenant_id = ? and metric_code = 'BILLABLE_PERSON' and legal_entity_id = ? order by 1""",
                String.class, tenant, le2)).containsExactly("core:25", "hr:25");          // no payroll in LE2
        assertThat(ADMIN.queryForObject("select detail::text from saas.usage_record where tenant_id = ? "
                + "and legal_entity_id = ? and module_code = 'core'", String.class, tenant, le1))
                .contains("\"active\": 12").doesNotContain("person");
        assertThat(ADMIN.queryForObject("""
                select status from saas.inbox_message where consumer = 'saas.BillableHeadcount' and event_id = ?""",
                String.class, daily)).isEqualTo("SKIPPED");

        // a redelivery (a second job for the same event) is a duplicate: nothing is counted twice
        ADMIN.update("""
                insert into saas.job (tenant_id, queue, job_type, payload, idempotency_key)
                select tenant_id, queue, job_type, payload, 'redelivery' from saas.job
                 where payload ->> 'event_id' = ?""", e1.toString());
        worker.drain(50);
        assertThat(ADMIN.queryForObject("select state from saas.job where tenant_id = ? and idempotency_key = 'redelivery'",
                String.class, tenant)).isEqualTo("SUCCEEDED");
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.usage_record where tenant_id = ? and metric_code = 'BILLABLE_PERSON'""",
                Integer.class, tenant)).isEqualTo(5);

        // the operator's usage report: per module, billable persons on the month end vs the 30 committed seats
        mvc.perform(get("/api/v1/platform/commercial/tenants/" + tenant + "/usage")
                        .with(asOperator(Ids.newId(), COMMERCIAL_ADMIN)).param("month", YearMonth.now().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.committedSeats").value(30))
                .andExpect(jsonPath("$.modules[?(@.module == 'core')].billablePersons").value(37))
                .andExpect(jsonPath("$.modules[?(@.module == 'core')].billedQuantity").value(37))
                .andExpect(jsonPath("$.modules[?(@.module == 'pay')].billablePersons").value(12))
                .andExpect(jsonPath("$.modules[?(@.module == 'pay')].billedQuantity").value(30));
    }

    // ---------------------------------------------------------------- helpers

    static UUID outbox(String schema, UUID tenant, String type, String payload) {
        UUID id = Ids.newId();
        ADMIN.update("insert into " + schema + ".outbox_event (tenant_id, id, aggregate_type, aggregate_id, event_type, "
                + "payload) values (?, ?, 'it', ?, ?, cast(? as jsonb))", tenant, id, Ids.newId(), type, payload);
        return id;
    }

    static String headcount(UUID tenant, UUID le, LocalDate day, boolean monthEnd, int active) {
        return """
                {"tenantId":"%s","legalEntityId":"%s","snapshotDate":"%s","monthEnd":%s,"activeCount":%d,
                 "suspendedCount":1,"preHireCount":2}""".formatted(tenant, le, day, monthEnd, active);
    }

    static String state(UUID eventId) {
        return ADMIN.queryForObject("""
                select string_agg(state, ',' order by created_at) from saas.job
                 where payload ->> 'event_id' = ? and idempotency_key not in ('forged', 'redelivery')""",
                String.class, eventId.toString());
    }
}
