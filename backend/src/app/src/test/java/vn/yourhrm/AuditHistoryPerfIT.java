package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * NFR-CORE-008 / US-CORE-093: "querying one record's audit history over 1 year ≤ 3 s". Loads {@code -Dperf.auditEvents}
 * (default 2,000,000) audit events over the last 13 months into monthly partitions (one busy tenant with 200,000
 * records plus three noise tenants), the record under test having several events per day, then times the audit search
 * API for that record over one year, cold and warm, and checks the plan: partitions outside the year pruned, index
 * {@code audit_event_object_ix} (tenant, object type, object id, time) used, no sequential scan of a partition.
 *
 * <p>Tag {@code perf}: excluded from {@code test}; run with
 * {@code ./gradlew :app:perfTest --tests vn.yourhrm.AuditHistoryPerfIT}. {@code -Dperf.enforce=false} only reports.
 */
@Tag("perf")
class AuditHistoryPerfIT extends IntegrationTest {

    private static final Duration BUDGET = Duration.ofSeconds(3); // NFR-CORE-008

    @Test
    void oneRecordsYearOfAuditHistoryIsReturnedWithinThreeSeconds() throws Exception {
        int total = Integer.getInteger("perf.auditEvents", 2_000_000);
        boolean enforce = !"false".equalsIgnoreCase(System.getProperty("perf.enforce", "true"));
        UUID tenant = FIX.tenant("au-perf");
        TestUser owner = FIX.owner(tenant);
        UUID record = UUID.randomUUID();
        LocalDate today = LocalDate.now();
        ADMIN.execute("call sys.create_range_partitions('audit.audit_event', 'month', '"
                + today.minusMonths(13).withDayOfMonth(1) + "', 15)");

        long t0 = System.nanoTime();
        // background: the busy tenant (80 %) on 200k records and three other tenants, spread over 13 months
        List<UUID> noise = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        int busy = total * 8 / 10;
        ADMIN.update("""
                insert into audit.audit_event (tenant_id, actor_type, action, object_schema, object_type, object_id,
                       change, channel, occurred_at)
                select ?, 'USER', 'UPDATE', 'core', 'cost_centre',
                       ('00000000-0000-4000-8000-' || lpad(to_hex(g % 200000), 12, '0'))::uuid,
                       jsonb_build_object('name', jsonb_build_object('old', 'a' || g, 'new', 'b' || g)), 'UI',
                       now() - (random() * interval '395 days')
                  from generate_series(1, ?) g""", tenant, busy);
        int perNoise = (total - busy) / noise.size();
        for (UUID n : noise) {
            ADMIN.update("""
                    insert into audit.audit_event (tenant_id, actor_type, action, object_schema, object_type, object_id,
                           change, channel, occurred_at)
                    select ?, 'USER', 'UPDATE', 'core', 'cost_centre', gen_random_uuid(),
                           '{"x": {"old": 1, "new": 2}}', 'UI', now() - (random() * interval '395 days')
                      from generate_series(1, ?) g""", n, perNoise);
        }
        // the record under test: 3 events a day for 13 months
        ADMIN.update("""
                insert into audit.audit_event (tenant_id, actor_type, action, object_schema, object_type, object_id,
                       change, channel, occurred_at)
                select ?, 'USER', 'UPDATE', 'core', 'cost_centre', ?, '{"name": {"old": "x", "new": "y"}}', 'UI',
                       now() - (g * interval '8 hours')
                  from generate_series(1, 3 * 395) g""", tenant, record);
        ADMIN.execute("analyze audit.audit_event");
        System.out.printf("[perf] audit load: %d events in %d s%n", total + 3 * 395,
                Duration.ofNanos(System.nanoTime() - t0).toSeconds());

        Instant to = Instant.now();
        Instant from = to.minus(365, ChronoUnit.DAYS);
        // plan of the search's predicate: pruned partitions, index on (tenant, object type, object id, time)
        String plan = String.join("\n", ADMIN.queryForList("""
                explain (analyze, buffers off, timing off)
                select * from audit.audit_event
                 where tenant_id = ? and object_type = 'cost_centre' and object_id = ?
                   and occurred_at >= ? and occurred_at < ?
                 order by occurred_at desc, id desc limit 201""", String.class, tenant, record,
                java.sql.Timestamp.from(from), java.sql.Timestamp.from(to)));
        System.out.println("[perf] plan:\n" + plan);
        assertThat(plan).doesNotContain("Seq Scan");
        assertThat(plan).containsIgnoringCase("Index");
        int scanned = plan.split("on audit_event_p", -1).length - 1;
        assertThat(scanned).as("partitions scanned (13 months of data, 12-13 in range)").isLessThanOrEqualTo(14);

        Duration cold = time(owner, record, from, to);
        Duration warm = time(owner, record, from, to);
        System.out.printf("[perf] one record, 1 year of audit history: cold %d ms, warm %d ms (budget %d ms)%n",
                cold.toMillis(), warm.toMillis(), BUDGET.toMillis());
        if (enforce) {
            assertThat(cold).isLessThanOrEqualTo(BUDGET);
            assertThat(warm).isLessThanOrEqualTo(BUDGET);
        }
    }

    private Duration time(TestUser owner, UUID record, Instant from, Instant to) throws Exception {
        long t = System.nanoTime();
        mvc.perform(get("/api/v1/core/audit/events").param("objectType", "cost_centre")
                        .param("objectId", record.toString()).param("from", from.toString()).param("to", to.toString())
                        .param("size", "200").with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(200))
                .andExpect(jsonPath("$.hasMore").value(true));
        return Duration.ofNanos(System.nanoTime() - t);
    }
}
