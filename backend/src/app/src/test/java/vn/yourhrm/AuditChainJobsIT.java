package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import vn.yourhrm.core.internal.application.AuditAnchorExporter;
import vn.yourhrm.core.internal.application.AuditChainVerifier;
import vn.yourhrm.core.internal.application.AuditChainVerifier.Break;
import vn.yourhrm.core.internal.application.AuditRetentionService;
import vn.yourhrm.core.internal.application.AuditSealer;
import vn.yourhrm.saas.internal.application.scheduling.PlatformTaskScheduler;
import vn.yourhrm.saas.internal.application.scheduling.PlatformTaskScheduler.Outcome;
import vn.yourhrm.saas.internal.infra.SchedulerLockDb;
import vn.yourhrm.shared.common.scheduling.ScheduledTask;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PostgresTestDatabase;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;
import vn.yourhrm.support.TestObjectStorage;

/**
 * Phase-1 audit gaps and BR-CORE-094 (Dev4 core-p2): the sealer on the SaaS scheduler (single runner), WORM export of
 * the chain anchors, the verification job that flags every break, partitions ahead, retention purge with legal floors.
 */
class AuditChainJobsIT extends IntegrationTest {

    @Autowired
    AuditSealer sealer;

    @Autowired
    AuditAnchorExporter exporter;

    @Autowired
    AuditChainVerifier verifier;

    @Autowired
    AuditRetentionService retention;

    @Autowired
    SchedulerLockDb schedulerLockDb;

    private static JdbcTemplate sealerConnection() {
        var c = PostgresTestDatabase.container();
        JdbcTemplate t = new JdbcTemplate(new SingleConnectionDataSource(c.getJdbcUrl(), c.getUsername(),
                c.getPassword(), true));
        t.execute("set role yhrm_audit_sealer");
        return t;
    }

    private static JdbcTemplate rogue() {
        var c = PostgresTestDatabase.container();
        JdbcTemplate t = new JdbcTemplate(new SingleConnectionDataSource(c.getJdbcUrl(), c.getUsername(),
                c.getPassword(), true));
        t.execute("set session_replication_role = replica");
        return t;
    }

    private static void events(UUID tenant, int n, String schema, String type, String occurredAt) {
        for (int i = 0; i < n; i++) {
            ADMIN.update("""
                    insert into audit.audit_event (tenant_id, actor_type, action, object_schema, object_type, object_id,
                           change, channel, occurred_at)
                    values (?, 'SYSTEM', 'UPDATE', ?, ?, ?, cast(? as jsonb), 'SYSTEM',
                            coalesce(cast(? as timestamptz), now() - interval '5 seconds'))""",
                    tenant, schema, type, UUID.randomUUID(), "{\"n\": " + i + "}", occurredAt);
        }
    }

    // ------------------------------------------------------------------------------------------------ scheduler

    /** A task that waits until released, counting its runs. */
    private static final class BlockingTask implements ScheduledTask {
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final AtomicInteger runs = new AtomicInteger();

        @Override
        public String name() {
            return "test.Blocking" + Integer.toHexString(System.identityHashCode(this));
        }

        @Override
        public Duration fixedDelay() {
            return Duration.ofHours(1);
        }

        @Override
        public void run(Run run) {
            runs.incrementAndGet();
            started.countDown();
            try {
                release.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void theSchedulerRunsATaskOnOneInstanceAtATime() throws Exception {
        BlockingTask task = new BlockingTask();
        // two scheduler instances (two application nodes) over the same database
        DefaultListableBeanFactory bf = new DefaultListableBeanFactory();
        bf.registerSingleton("task", task);
        // CORE-P2-21: node A locks on the application's scheduler lock pool (the SaaS pool: no URL set in tests),
        // node B on a dedicated direct pool of its own, as yhrm.scheduler.datasource.* configures in production
        assertThat(schedulerLockDb.dedicated()).isFalse();
        var c = PostgresTestDatabase.container();
        com.zaxxer.hikari.HikariDataSource direct = new com.zaxxer.hikari.HikariDataSource();
        direct.setJdbcUrl(c.getJdbcUrl());
        direct.setUsername(c.getUsername());
        direct.setPassword(c.getPassword());
        direct.setMaximumPoolSize(2);
        PlatformTaskScheduler nodeA = new PlatformTaskScheduler(bf.getBeanProvider(ScheduledTask.class),
                schedulerLockDb, false, 1);
        PlatformTaskScheduler nodeB = new PlatformTaskScheduler(bf.getBeanProvider(ScheduledTask.class),
                SchedulerLockDb.of(direct), false, 1);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<Outcome> first = pool.submit(() -> nodeA.runNow(task.name()));
        assertThat(task.started.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(nodeB.runNow(task.name())).isEqualTo(Outcome.SKIPPED_LOCKED);
        task.release.countDown();
        assertThat(first.get(20, TimeUnit.SECONDS)).isEqualTo(Outcome.SUCCEEDED);
        pool.shutdown();
        assertThat(task.runs.get()).isEqualTo(1);
        // the lock is released after the run
        assertThat(nodeB.runNow(task.name())).isEqualTo(Outcome.SUCCEEDED);
        assertThat(nodeB.tasks()).singleElement().satisfies(v -> {
            assertThat(v.lastOutcome()).isEqualTo(Outcome.SUCCEEDED);
            assertThat(v.runs()).isEqualTo(1);
        });
        // and the other way round: B holds it, A skips
        BlockingTask second = new BlockingTask();
        DefaultListableBeanFactory bf2 = new DefaultListableBeanFactory();
        bf2.registerSingleton("task", second);
        PlatformTaskScheduler a2 = new PlatformTaskScheduler(bf2.getBeanProvider(ScheduledTask.class),
                schedulerLockDb, false, 1);
        PlatformTaskScheduler b2 = new PlatformTaskScheduler(bf2.getBeanProvider(ScheduledTask.class),
                SchedulerLockDb.of(direct), false, 1);
        ExecutorService pool2 = Executors.newSingleThreadExecutor();
        Future<Outcome> heldByB = pool2.submit(() -> b2.runNow(second.name()));
        assertThat(second.started.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(a2.runNow(second.name())).isEqualTo(Outcome.SKIPPED_LOCKED);
        second.release.countDown();
        assertThat(heldByB.get(20, TimeUnit.SECONDS)).isEqualTo(Outcome.SUCCEEDED);
        pool2.shutdown();
        assertThat(second.runs.get()).isEqualTo(1);
        direct.close();
        // bad declarations fail at start-up
        DefaultListableBeanFactory bad = new DefaultListableBeanFactory();
        bad.registerSingleton("bad", new ScheduledTask() {
            @Override
            public String name() {
                return "bad name";
            }

            @Override
            public void run(Run run) {
            }
        });
        assertThatThrownBy(() -> new PlatformTaskScheduler(bad.getBeanProvider(ScheduledTask.class), schedulerLockDb,
                false, 1))
                .isInstanceOf(IllegalStateException.class);
    }

    /** CORE-P2-22: audit.purge_partition is owned by yhrm_owner and callable only by the retention job's role. */
    @Test
    void onlyTheRetentionJobRoleMayCallPurgePartition() {
        Map<String, Object> fn = ADMIN.queryForMap("""
                select pg_get_userbyid(p.proowner) as owner, p.prosecdef as definer,
                       has_function_privilege('public', p.oid, 'EXECUTE') as public_exec
                  from pg_proc p where p.oid = 'audit.purge_partition(text, jsonb)'::regprocedure""");
        assertThat(fn).containsEntry("owner", "yhrm_owner").containsEntry("definer", true)
                .containsEntry("public_exec", false);
        assertThat(ADMIN.queryForObject("select rolbypassrls from pg_roles where rolname = 'yhrm_owner'",
                Boolean.class)).isTrue();
        String can = "select has_function_privilege(?, 'audit.purge_partition(text, jsonb)', 'EXECUTE')";
        assertThat(ADMIN.queryForObject(can, Boolean.class, "yhrm_audit_sealer")).isTrue();
        for (String role : List.of("yhrm_app_core", "yhrm_app_saas", "yhrm_app_hr", "yhrm_app_att", "yhrm_app_pay",
                "yhrm_app_rec", "yhrm_platform", "yhrm_relay")) {
            assertThat(ADMIN.queryForObject(can, Boolean.class, role)).as(role).isFalse();
        }
        // the application's role is refused at call time; the sealer gets past the privilege check (and the
        // function then refuses an unknown partition)
        var c = PostgresTestDatabase.container();
        JdbcTemplate app = new JdbcTemplate(new SingleConnectionDataSource(c.getJdbcUrl(), c.getUsername(),
                c.getPassword(), true));
        app.execute("set role yhrm_app_core");
        assertThatThrownBy(() -> app.queryForObject("select audit.purge_partition('audit_event_x', '{}')", Long.class))
                .rootCause().hasMessageContaining("permission denied for function purge_partition");
        JdbcTemplate sealer = sealerConnection();
        assertThatThrownBy(() -> sealer.queryForObject("select audit.purge_partition('audit_event_x', '{}')",
                Long.class)).rootCause().hasMessageContaining("is not a partition of audit.audit_event");
    }

    @Test
    void theSchedulerRefusesAnUnknownTaskForOperators() throws Exception {
        mvc.perform(get("/api/v1/platform/ops/scheduled-tasks").with(asOperator(UUID.randomUUID(), "PLATFORM_OPS")))
                .andExpect(status().isOk());
        mvc.perform(post("/api/v1/platform/ops/scheduled-tasks/core.Nope/run")
                        .with(asOperator(UUID.randomUUID(), "PLATFORM_OPS")))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/platform/ops/scheduled-tasks").with(asOperator(UUID.randomUUID(), "LEGAL_AUTHOR")))
                .andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------------------- WORM export + verification

    @Test
    void anchorsGoToWormStorageAndTheVerificationFlagsEveryBreak() throws Exception {
        UUID tenant = FIX.tenant("au-worm");
        TestUser owner = FIX.owner(tenant);
        events(tenant, 10, "core", "cost_centre", null);
        JdbcTemplate sealerDb = sealerConnection();
        sealer.sealPending(sealerDb);
        LocalDate day = LocalDate.now().minusDays(1);
        sealer.anchor(sealerDb, day);

        List<AuditAnchorExporter.Exported> exported = exporter.exportPending(sealerDb);
        String key = AuditAnchorExporter.objectKey(tenant, day);
        assertThat(exported).anySatisfy(e -> assertThat(e.objectKey()).isEqualTo(key));
        assertThat(TestObjectStorage.lockedUntil(key)).isAfter(day.plusYears(10));
        Map<String, Object> anchor = ADMIN.queryForMap(
                "select exported_uri, exported_sha256, worm_retain_until from audit.chain_anchor where tenant_id = ?",
                tenant);
        assertThat(anchor.get("exported_uri")).isEqualTo("worm:" + key);
        assertThat((String) anchor.get("exported_sha256")).hasSize(64);
        // a second run exports nothing again; the WORM object cannot be overwritten
        assertThat(exporter.exportPending(sealerDb)).noneMatch(e -> e.tenantId().equals(tenant));
        assertThatThrownBy(() -> new TestObjectStorage().put(tenant, key, "application/json", new byte[] {1}, false))
                .hasMessageContaining("locked");
        assertThatThrownBy(() -> new TestObjectStorage().delete(tenant, key)).hasMessageContaining("locked");

        AuditChainVerifier.Report ok = verifier.verify(sealerDb, tenant,
                new AuditChainVerifier.Request(AuditChainVerifier.SCHEDULED, AuditChainVerifier.FULL, null, null, null));
        assertThat(ok.intact()).isTrue();
        assertThat(ok.wormChecked()).isEqualTo(1);
        assertThat(ok.anchorsChecked()).isEqualTo(1);

        // tampering: two edited rows and a deleted one, all reported (not only the first)
        JdbcTemplate rogue = rogue();
        rogue.update("update audit.audit_event set change = '{\"n\": 99}' where tenant_id = ? and chain_seq in (3, 8)",
                tenant);
        rogue.update("delete from audit.audit_event where tenant_id = ? and chain_seq = 5", tenant);
        // CORE-P2-25: a weekday run is incremental (after the last intact report) and does not see the old edits
        LocalDate sunday = LocalDate.now().with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SUNDAY));
        AuditChainVerifier.Report weekday = verifier.verifyAll(sealerDb, sunday.minusDays(3)).stream()
                .filter(r -> r.tenantId().equals(tenant)).findFirst().orElseThrow();
        assertThat(weekday.mode()).isEqualTo(AuditChainVerifier.INCREMENTAL);
        assertThat(weekday.breaks()).isEmpty();
        // the Sunday run is FULL and finds them
        List<AuditChainVerifier.Report> all = verifier.verifyAll(sealerDb, sunday);
        AuditChainVerifier.Report broken = all.stream().filter(r -> r.tenantId().equals(tenant)).findFirst().orElseThrow();
        assertThat(broken.mode()).isEqualTo(AuditChainVerifier.FULL);
        assertThat(broken.intact()).isFalse();
        assertThat(broken.breaks()).containsExactly(new Break(3, "CONTENT", 3), new Break(5, "GAP", 5),
                new Break(8, "CONTENT", 8));
        // the scheduled run alerted: a security event in the tenant's audit
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'AUDIT_CHAIN_BROKEN'
                   and change ->> 'reportId' = ?""", Integer.class, tenant, broken.id().toString())).isEqualTo(1);

        // someone rewrites the anchor's WORM copy at storage level: the comparison sees it
        TestObjectStorage.tamper(key, "{}".getBytes());
        AuditChainVerifier.Report worm = verifier.verify(sealerDb, tenant,
                new AuditChainVerifier.Request(AuditChainVerifier.SCHEDULED, AuditChainVerifier.FULL, null, null, null));
        assertThat(worm.wormMismatches()).singleElement()
                .satisfies(m -> assertThat(m.reason()).isEqualTo("WORM_CONTENT"));

        // the reports are listed for the tenant's auditors, newest first
        mvc.perform(get("/api/v1/core/audit/chain/verifications").with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(worm.id().toString()))
                .andExpect(jsonPath("$[0].intact").value(false))
                .andExpect(jsonPath("$[1].breaks.length()").value(3));
        mvc.perform(get("/api/v1/core/audit/chain/verifications/" + broken.id()).with(as(owner)))
                .andExpect(jsonPath("$.breaks[1].kind").value("GAP"));
        // the manual check lists every break too and stores a MANUAL report
        mvc.perform(post("/api/v1/core/audit/chain/verify").with(as(owner)))
                .andExpect(jsonPath("$.intact").value(false))
                .andExpect(jsonPath("$.firstBrokenSeq").value(3))
                .andExpect(jsonPath("$.breaks.length()").value(3))
                .andExpect(jsonPath("$.wormMismatches.length()").value(1));
        assertThat(ADMIN.queryForObject(
                "select count(*) from audit.chain_verification where tenant_id = ? and trigger_type = 'MANUAL'",
                Integer.class, tenant)).isEqualTo(1);
    }

    @Test
    void partitionsAreCreatedAheadByTheSealer() {
        Integer created = sealerConnection().queryForObject("select audit.maintain_partitions(6)", Integer.class);
        assertThat(created).isNotNull();
        String name = "audit_event_p" + LocalDate.now().plusMonths(6).withDayOfMonth(1).toString().substring(0, 7)
                .replace("-", "");
        assertThat(ADMIN.queryForObject("select to_regclass('audit.' || ?) is not null", Boolean.class, name)).isTrue();
    }

    // --------------------------------------------------------------------------------------- BR-CORE-094 retention

    @Test
    void retentionHasLegalFloorsAndOldPartitionsArePurgedWithALog() throws Exception {
        UUID tenant = FIX.tenant("au-ret");
        TestUser owner = FIX.owner(tenant);
        UUID role = FIX.role(tenant, "AUDITOR", false, "core.audit_retention.view");
        TestUser viewer = FIX.user(tenant, "viewer@test.local");
        FIX.assign(viewer, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        ADMIN.execute("call sys.create_range_partitions('audit.audit_event', 'month', '2012-01-01', 1)");
        // the oldest events first, so they are the start of the chain
        events(tenant, 3, "core", "cost_centre", "2012-01-15T10:00:00Z");
        events(tenant, 2, "core", "security", "2012-01-16T10:00:00Z");
        events(tenant, 2, "pay", "payroll_run", "2012-01-17T10:00:00Z");
        JdbcTemplate sealerDb = sealerConnection();
        sealer.sealPending(sealerDb);
        events(tenant, 4, "core", "cost_centre", null);
        sealer.sealPending(sealerDb);

        // floors not in the legal pack: unresolved, nothing may be set or purged
        mvc.perform(get("/api/v1/core/audit/retention").with(as(viewer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].category").value("SECURITY"))
                .andExpect(jsonPath("$[0].resolved").value(false));
        mvc.perform(put("/api/v1/core/audit/retention/GENERAL").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"years\": 5}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("legal-floor-unavailable"));
        assertThat(retention.purgeExpired(sealerDb)).filteredOn(d -> d.partition().equals("audit_event_p201201"))
                .singleElement().satisfies(d -> assertThat(d.outcome()).isEqualTo("RETAINED"));

        TestLegalParameters.define(tenant, "RETENTION.AUDIT_SECURITY_YEARS", 2);
        TestLegalParameters.define(tenant, "RETENTION.ACCOUNTING_DOCUMENT_YEARS", 10);
        TestLegalParameters.define(tenant, "RETENTION.AUDIT_GENERAL_YEARS", 5);
        // a tenant can lengthen, never shorten below the floor
        mvc.perform(put("/api/v1/core/audit/retention/PAYROLL_ACCOUNTING").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"years\": 9}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("below-legal-floor"));
        mvc.perform(put("/api/v1/core/audit/retention/GENERAL").with(as(viewer)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"years\": 30}"))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/core/audit/retention/GENERAL").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"years\": 30}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.effectiveYears").value(30))
                .andExpect(jsonPath("$.floorYears").value(5));
        assertThat(retention.purgeExpired(sealerDb)).filteredOn(d -> d.partition().equals("audit_event_p201201"))
                .singleElement().satisfies(d -> {
                    assertThat(d.outcome()).isEqualTo("RETAINED");
                    assertThat(d.reason()).contains("GENERAL kept 30 years");
                });
        // the database guard refuses an incomplete plan whatever the caller computed
        assertThatThrownBy(() -> sealerDb.queryForObject("select audit.purge_partition('audit_event_p201201', '{}')",
                Long.class)).hasMessageContaining("no retention period");
        assertThatThrownBy(() -> sealerDb.queryForObject("select audit.purge_partition('chain_anchor', '{}')",
                Long.class)).hasMessageContaining("not a partition");

        mvc.perform(put("/api/v1/core/audit/retention/GENERAL").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"years\": 6}"))
                .andExpect(status().isOk());
        assertThat(retention.purgeExpired(sealerDb)).filteredOn(d -> d.partition().equals("audit_event_p201201"))
                .singleElement().satisfies(d -> {
                    assertThat(d.outcome()).isEqualTo("PURGED");
                    assertThat(d.purgedEvents()).isEqualTo(7);
                });
        assertThat(ADMIN.queryForObject("select to_regclass('audit.audit_event_p201201') is null", Boolean.class))
                .isTrue();
        Map<String, Object> logRow = ADMIN.queryForMap("""
                select event_count, min_seq, max_seq, categories::text as categories
                  from audit.retention_purge_log where tenant_id = ?""", tenant);
        assertThat(logRow).containsEntry("event_count", 7L);
        // the seq range depends on what the fixtures sealed before the back-dated events (shared test context)
        long maxSeq = ((Number) logRow.get("max_seq")).longValue();
        assertThat(maxSeq - ((Number) logRow.get("min_seq")).longValue()).isEqualTo(6L);
        assertThat((String) logRow.get("categories")).contains("\"SECURITY\": {\"years\": 2, \"events\": 2}");
        assertThat(ADMIN.queryForObject(
                "select count(*) from audit.audit_event where tenant_id = ? and action = 'AUDIT_RETENTION_PURGED'",
                Integer.class, tenant)).isEqualTo(1);
        // the log is append-only, and the chain still verifies from the purge boundary
        assertThatThrownBy(() -> ADMIN.update("delete from audit.retention_purge_log where tenant_id = ?", tenant))
                .hasMessageContaining("append-only");
        Thread.sleep(2_100);
        sealer.sealPending(sealerDb);
        AuditChainVerifier.Report r = verifier.verify(sealerDb, tenant,
                new AuditChainVerifier.Request(AuditChainVerifier.SCHEDULED, AuditChainVerifier.FULL, null, null, null));
        assertThat(r.intact()).isTrue();
        assertThat(r.purgedThroughSeq()).isEqualTo(maxSeq);
        assertThat(r.fromSeq()).isEqualTo(maxSeq + 1);
        mvc.perform(get("/api/v1/core/audit/retention/purges").with(as(viewer)))
                .andExpect(jsonPath("$[0].eventCount").value(7));
    }
}
