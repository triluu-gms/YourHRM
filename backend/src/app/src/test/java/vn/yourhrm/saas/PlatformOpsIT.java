package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.COMMERCIAL_ADMIN;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.saas.internal.application.bus.DeliveryWorker;
import vn.yourhrm.saas.internal.application.bus.OutboxRelay;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestBusProbe;

/**
 * Platform operations in the operator back-office (role PLATFORM_OPS): DEAD jobs are listed without business payload,
 * replayed (fresh attempt budget) or discarded with a reason, each audited in the platform chain under the operator.
 * Partition maintenance creates outbox / inbox / usage partitions ahead and drops expired ones, but never an outbox
 * partition that still holds an unpublished event or an event an unfinished delivery points to.
 */
class PlatformOpsIT extends IntegrationTest {

    @Autowired
    OutboxRelay relay;

    @Autowired
    DeliveryWorker worker;

    @Autowired
    TestBusProbe probe;

    final UUID ops = Ids.newId();

    @Test
    void deadJobsAreReplayedOrDiscardedWithAnAuditedReason() throws Exception {
        UUID tenant = FIX.tenant("ops-dead");
        UUID event = EventBusIT.outbox("core", tenant, TestBusProbe.TENANT_EVENT, "{\"fail\": true}");
        relay.drain(500);
        worker.drain(50);
        UUID job = ADMIN.queryForObject("select id from saas.job where payload ->> 'event_id' = ?", UUID.class,
                event.toString());
        assertThat(jobState(job)).isEqualTo("DEAD");
        // a DEAD job of another queue: its payload is business data and never shown
        UUID other = Ids.newId();
        ADMIN.update("""
                insert into saas.job (tenant_id, id, queue, job_type, payload, state, attempts, last_error, finished_at)
                values (?, ?, 'payroll', 'it.SecretWork', '{"salary": 98765432}', 'DEAD', 5, 'boom', now())""",
                tenant, other);

        mvc.perform(get("/api/v1/platform/ops/jobs/dead").param("tenantId", tenant.toString())
                        .with(asOperator(ops, COMMERCIAL_ADMIN)))
                .andExpect(status().isForbidden());
        String dead = mvc.perform(get("/api/v1/platform/ops/jobs/dead").param("tenantId", tenant.toString())
                        .with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[?(@.id == '%s')].pointer.event_id".formatted(job)).value(event.toString()))
                .andExpect(jsonPath("$[?(@.id == '%s')].pointer.consumer".formatted(job)).value("core.ItBusProbe"))
                .andExpect(jsonPath("$[?(@.id == '%s')].attempts".formatted(job)).value(3))
                .andReturn().getResponse().getContentAsString();
        assertThat(dead).contains("probe told to fail")
                .doesNotContain("98765432");
        mvc.perform(get("/api/v1/platform/ops/jobs/dead").param("queue", "payroll")
                        .param("tenantId", tenant.toString()).with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].pointer").isEmpty());
        mvc.perform(get("/api/v1/platform/ops/jobs/summary").with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.queue == 'events' && @.state == 'DEAD')].jobs").isNotEmpty());

        // replay: a reason is required; the job is READY with a fresh budget and fails 3 more times
        resolve(tenant, job, "replay", "").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("reason-required"));
        resolve(tenant, job, "replay", "consumer fixed in 1.4.2").andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("READY"));
        assertThat(ADMIN.queryForObject("select attempts from saas.job where id = ?", Integer.class, job)).isZero();
        resolve(tenant, job, "replay", "twice").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("job-not-dead"));
        worker.drain(50);
        assertThat(probe.calls(event)).hasSize(6);
        assertThat(jobState(job)).isEqualTo("DEAD");

        // discard: CANCELLED, which also releases the outbox partition for retention
        resolve(tenant, job, "discard", "event obsolete").andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("CANCELLED"));
        resolve(tenant, Ids.newId(), "discard", "nothing").andExpect(status().isNotFound());

        assertThat(ADMIN.queryForList("""
                select action || ':' || (detail ->> 'reason') from saas.platform_audit_event
                 where actor_type = 'OPERATOR' and actor_id = ? and tenant_id = ? and detail ->> 'job_id' = ?
                 order by occurred_at, id""", String.class, ops, tenant, job.toString()))
                .containsExactly("job.Replayed:consumer fixed in 1.4.2", "job.Discarded:event obsolete");
    }

    @Test
    void maintenanceCreatesAheadAndDropsOnlyWhatIsNoLongerNeeded() throws Exception {
        // four expired days of core.outbox_event and an expired inbox month, created as the schema owner
        ADMIN.execute("""
                SET ROLE yhrm_owner;
                CALL sys.create_range_partitions('core.outbox_event', 'day', current_date - 20, 4);
                CALL sys.create_range_partitions('core.inbox_message', 'month',
                                                 (date_trunc('month', current_date) - interval '8 months')::date, 1);
                RESET ROLE""");
        UUID tenant = FIX.tenant("ops-maint");
        UUID unpublished = oldEvent(tenant, 19, false);       // day -19: not relayed yet → kept
        UUID awaited = oldEvent(tenant, 18, true);            // day -18: a DEAD delivery points to it → kept
        oldEvent(tenant, 17, true);                           // day -17: delivered → dropped
        ADMIN.update("""
                insert into saas.job (tenant_id, queue, job_type, payload, state, finished_at)
                select tenant_id, 'events', 'bus.Deliver',
                       jsonb_build_object('source_schema', 'core', 'event_id', id::text,
                                          'event_created_at', created_at::text, 'event_type', event_type,
                                          'consumer', 'core.ItBusProbe'), 'DEAD', now()
                  from core.outbox_event where id = ?""", awaited);
        // finished jobs: an old SUCCEEDED one is purged, an old DEAD one stays
        UUID oldDone = oldJob(tenant, "SUCCEEDED");
        UUID oldDead = oldJob(tenant, "DEAD");

        mvc.perform(post("/api/v1/platform/ops/maintenance").with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errors.length()").value(0))
                .andExpect(jsonPath("$.bus[?(@.parent == 'core.outbox_event')].dropped").value(2))
                .andExpect(jsonPath("$.bus[?(@.parent == 'core.outbox_event')].kept").value(2))
                .andExpect(jsonPath("$.bus[?(@.parent == 'core.inbox_message')].dropped").value(1));

        assertThat(partition("core.outbox_event", "day", -20)).isFalse();
        assertThat(partition("core.outbox_event", "day", -19)).isTrue();
        assertThat(partition("core.outbox_event", "day", -18)).isTrue();
        assertThat(partition("core.outbox_event", "day", -17)).isFalse();
        assertThat(partition("core.inbox_message", "month", -8)).isFalse();
        for (String schema : new String[] {"saas", "core", "hr", "att", "pay", "rec"}) {
            assertThat(partition(schema + ".outbox_event", "day", 8)).as(schema).isTrue();
            assertThat(partition(schema + ".inbox_message", "month", 2)).as(schema).isTrue();
        }
        assertThat(partition("saas.usage_record", "month", 3)).isTrue();
        assertThat(ADMIN.queryForObject("select count(*) from saas.job where id in (?, ?)", Integer.class,
                oldDone, oldDead)).isEqualTo(1);
        assertThat(jobState(oldDead)).isEqualTo("DEAD");
        assertThat(ADMIN.queryForObject("select count(*) from core.outbox_event where id in (?, ?)", Integer.class,
                unpublished, awaited)).isEqualTo(2);

        // once the delivery is discarded and the event relayed, the next run drops both days; a rerun is a no-op
        UUID awaitedJob = ADMIN.queryForObject("select id from saas.job where payload ->> 'event_id' = ?",
                UUID.class, awaited.toString());
        resolve(tenant, awaitedJob, "discard", "test").andExpect(status().isOk());
        ADMIN.update("update core.outbox_event set published_at = now() where id = ?", unpublished);
        mvc.perform(post("/api/v1/platform/ops/maintenance").with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(jsonPath("$.bus[?(@.parent == 'core.outbox_event')].dropped").value(2))
                .andExpect(jsonPath("$.bus[?(@.parent == 'core.outbox_event')].kept").value(0));
        mvc.perform(post("/api/v1/platform/ops/maintenance").with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(jsonPath("$.bus[?(@.parent == 'core.outbox_event')].created").value(0))
                .andExpect(jsonPath("$.bus[?(@.parent == 'core.outbox_event')].dropped").value(0))
                .andExpect(jsonPath("$.usagePartitionsCreated").value(0));
        assertThat(partition("core.outbox_event", "day", -19)).isFalse();
        assertThat(partition("core.outbox_event", "day", -18)).isFalse();
    }

    // ---------------------------------------------------------------- helpers

    ResultActions resolve(UUID tenant, UUID job, String action, String reason) throws Exception {
        return mvc.perform(post("/api/v1/platform/ops/jobs/" + tenant + "/" + job + "/" + action)
                .with(asOperator(ops, PLATFORM_OPS)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"" + reason + "\"}"));
    }

    static String jobState(UUID job) {
        return ADMIN.queryForObject("select state from saas.job where id = ?", String.class, job);
    }

    static UUID oldEvent(UUID tenant, int daysAgo, boolean published) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into core.outbox_event (tenant_id, id, aggregate_type, aggregate_id, event_type, payload,
                       created_at, published_at)
                values (?, ?, 'it', ?, 'core.ItNobodyListens', '{}', (current_date - ?)::timestamptz + interval '12 hours',
                        case when ? then now() end)""", tenant, id, Ids.newId(), daysAgo, published);
        return id;
    }

    static UUID oldJob(UUID tenant, String state) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into saas.job (tenant_id, id, queue, job_type, payload, state, finished_at)
                values (?, ?, 'general', 'it.Old', '{}', ?, now() - interval '40 days')""", tenant, id, state);
        return id;
    }

    /** Does the partition of {@code parent} for today + {@code offset} days / months exist? */
    static boolean partition(String parent, String unit, int offset) {
        Map<String, Object> r = ADMIN.queryForMap("""
                select to_regclass(? || '_p' || to_char(
                         case when ? = 'day' then current_date + ?
                              else (date_trunc('month', current_date) + make_interval(months => ?))::date end,
                         case when ? = 'day' then 'YYYYMMDD' else 'YYYYMM' end)) is not null as present""",
                parent, unit, offset, offset, unit);
        return (Boolean) r.get("present");
    }
}
