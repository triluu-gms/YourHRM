package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.capture.CaptureRecomputeQueue;
import vn.yourhrm.attendance.internal.application.capture.ConnectorService;
import vn.yourhrm.attendance.internal.application.capture.TenantRateLimiter;
import vn.yourhrm.attendance.internal.application.schedule.AssignmentProjection;
import vn.yourhrm.attendance.internal.domain.capture.ConnectorBuffer;
import vn.yourhrm.attendance.internal.domain.capture.DevicePayloads.DevicePunch;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.LineVersion;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Online device connector (Dev2 ta-p2: BR-ATT-021, BR-ATT-026, BR-ATT-085 push, NFR-ATT-001 idempotency, NFR-ATT-004
 * offline buffer): connector set-up, ZKTeco ADMS payload and JSON batches, batch replay, punch dedup across batches,
 * merge window, quarantine, clock drift alert and correction, backfill of a 7-day buffer, API push by employment.
 */
class ConnectorIT extends IntegrationTest {

    static final String BASE = "/api/v1/attendance";
    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    /** Yesterday: its partition exists (current or previous month) and it is not in the future. */
    static final LocalDate DAY = LocalDate.now(VN).minusDays(1);

    @Autowired
    AssignmentProjection projection;

    @Autowired
    CaptureRecomputeQueue recompute;

    @Autowired
    TenantRateLimiter limiter;

    @AfterEach
    void resetLimits() {
        limiter.reset();
    }

    record World(UUID tenant, TestUser admin, TestUser agent, UUID le, UUID e1, UUID e2) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        List<String> perms = new ArrayList<>(FIX.allCorePermissions());
        perms.addAll(List.of(AttendancePermissions.DEVICE_VIEW, AttendancePermissions.DEVICE_UPDATE,
                AttendancePermissions.PUNCH_VIEW));
        UUID role = FIX.role(tenant, "TA_ADMIN", false, perms.toArray(String[]::new));
        TestUser admin = FIX.user(tenant, "ta-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID agentRole = FIX.role(tenant, "TA_CONNECTOR", false, AttendancePermissions.DEVICE_INGEST);
        TestUser agent = FIX.user(tenant, "agent-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(agent, agentRole, "LEGAL_ENTITY", List.of(le), true, TestFixtures.EPOCH, null);
        World w = new World(tenant, admin, agent, le, Ids.newId(), Ids.newId());
        employment(w, w.e1());
        employment(w, w.e2());
        return w;
    }

    void employment(World w, UUID employment) {
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, date '2020-01-01', 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                w.tenant(), employment, Ids.newId(), w.le(), Ids.newId());
        TenantContext ctx = new TenantContext(w.tenant(), w.admin().userId(), w.admin().identityId().toString(),
                "it", "vi");
        TenantContext.runWith(ctx, () -> projection.apply(new LineVersion(Ids.newId(), Ids.newId(), employment,
                Ids.newId(), "PRIMARY", w.le(), Ids.newId(), null, null, null, null, null, "STAFF", "FULL_TIME",
                BigDecimal.ONE, LocalDate.of(2020, 1, 1), null), false));
    }

    ResultActions json(TestUser u, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req,
            String body) throws Exception {
        return mvc.perform(req.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    UUID onlineDevice(World w, String code, String adapter, boolean correction) throws Exception {
        UUID id = UUID.fromString(JsonPath.read(body(json(w.admin(), post(BASE + "/devices"), """
                {"code":"%s","name":"Máy %s","terminalCode":"T-%s","vendor":"zkteco","legalEntityId":"%s"}"""
                .formatted(code, code, code, w.le())).andExpect(status().isCreated())), "$.id"));
        json(w.admin(), put(BASE + "/devices/" + id + "/connector"), """
                {"version":0,"connectorType":"AGENT_PUSH","adapterCode":"%s","applyClockCorrection":%s}"""
                .formatted(adapter, correction))
                .andExpect(status().isOk()).andExpect(jsonPath("$.connectorType").value("AGENT_PUSH"));
        return id;
    }

    void mapping(World w, UUID device, String enrol, UUID employment) throws Exception {
        json(w.admin(), post(BASE + "/enrolment-mappings"), """
                {"deviceId":"%s","enrolId":"%s","employmentId":"%s","validFrom":"2020-01-01"}"""
                .formatted(device, enrol, employment)).andExpect(status().isCreated());
    }

    ResultActions payload(World w, String code, String text, String query) throws Exception {
        return mvc.perform(post(BASE + "/connector/devices/" + code + "/payload" + query).with(as(w.agent()))
                .contentType(MediaType.TEXT_PLAIN).content(text.getBytes(StandardCharsets.UTF_8)));
    }

    List<Map<String, Object>> punches(UUID tenant) {
        return ADMIN.queryForList("""
                select source, enrol_id, to_char(local_ts, 'HH24:MI:SS') as local, validation_status,
                       employment_id, merged_into_id, clock_offset_sec, ingest_batch_id,
                       to_char(punch_at at time zone 'Asia/Ho_Chi_Minh', 'HH24:MI:SS') as vn
                  from att.raw_punch where tenant_id = ? order by local_ts, enrol_id, received_at""", tenant);
    }

    static String ts(LocalDate d, String time) {
        return d + " " + time;
    }

    // ============================================================================================ tests

    @Test
    void admsPayloadsAreMatchedMergedQuarantinedAndReplayedIdempotently() throws Exception {
        World w = world("att-conn-adms");
        UUID dev = onlineDevice(w, "ZK1", "ZKTECO_ADMS", false);
        mapping(w, dev, "101", w.e1());
        String text = String.join("\n",
                "101\t" + ts(DAY, "07:58:00") + "\t0\t1",
                "101\t" + ts(DAY, "07:58:40") + "\t0\t1",   // within 60 s: merged
                "999\t" + ts(DAY, "08:00:00") + "\t0\t1",   // unmapped: quarantined
                "FP PIN=101\tFID=1\tTMP=AAAA",              // biometric template: refused
                "101\t" + ts(DAY, "17:05:00") + "\t1\t15");
        String r = body(payload(w, "ZK1", text, "").andExpect(status().isOk())
                .andExpect(jsonPath("$.replay").value(false)).andExpect(jsonPath("$.items").value(5))
                .andExpect(jsonPath("$.inserted").value(4)).andExpect(jsonPath("$.merged").value(1))
                .andExpect(jsonPath("$.quarantined").value(1)).andExpect(jsonPath("$.rejected").value(1))
                .andExpect(jsonPath("$.errors[0].code").value("biometric-data-refused")));
        List<Map<String, Object>> rows = punches(w.tenant());
        assertThat(rows).extracting(m -> m.get("local") + " " + m.get("validation_status") + " " + m.get("source"))
                .containsExactly("07:58:00 VALID DEVICE", "07:58:40 MERGED DEVICE",
                        "08:00:00 QUARANTINED_UNMAPPED DEVICE", "17:05:00 VALID DEVICE");
        assertThat(rows.get(1).get("merged_into_id")).isNotNull();

        // the same payload again (agent lost the receipt): a replay, nothing stored twice
        payload(w, "ZK1", text, "").andExpect(status().isOk()).andExpect(jsonPath("$.replay").value(true))
                .andExpect(jsonPath("$.batchId").value(JsonPath.<String>read(r, "$.batchId")));
        // the same punches re-sent in a JSON batch under another id: per-punch dedup
        json(w.agent(), post(BASE + "/connector/devices/ZK1/batches"), """
                {"batchId":"agent-2","punches":[{"enrolId":"101","time":"%sT07:58:00","direction":"IN"},
                 {"enrolId":"101","time":"%sT12:00:00","direction":"OUT"}]}""".formatted(DAY, DAY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.duplicates").value(1))
                .andExpect(jsonPath("$.inserted").value(1));
        assertThat(punches(w.tenant())).hasSize(5);
        assertThat(ADMIN.queryForObject("select count(*) from att.device_ingest_batch where tenant_id = ?",
                Integer.class, w.tenant())).isEqualTo(2);

        // the recalculation of the days is deferred to the queue (NFR-ATT-001)
        assertThat(recompute.size()).isPositive();
        assertThat(recompute.drain()).isPositive();

        // raw punches stay immutable
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.update(
                "update att.raw_punch set validation_status = 'VALID' where tenant_id = ? and validation_status = 'MERGED'",
                w.tenant())).hasMessageContaining("already resolved");

        mvc.perform(get(BASE + "/devices/" + dev + "/connector").with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.recentBatches.length()").value(2))
                .andExpect(jsonPath("$.state.lastBatchAt").isNotEmpty());
    }

    @Test
    void clockDriftIsAlertedOnceAndCorrectedWhenTheDeviceSaysSo() throws Exception {
        World w = world("att-conn-clock");
        UUID dev = onlineDevice(w, "ZK2", "FAKE", true);
        mapping(w, dev, "7", w.e1());
        LocalDateTime deviceNow = LocalDateTime.now(VN).plusMinutes(10);
        String q = "?batchId=b1&deviceTime=" + deviceNow.withNano(0);
        payload(w, "ZK2", "7," + DAY + "T08:10:00,IN", q).andExpect(status().isOk())
                .andExpect(jsonPath("$.clockDrift").value(true))
                .andExpect(jsonPath("$.clockOffsetSec").value(org.hamcrest.Matchers.greaterThan(590)));
        Map<String, Object> p = punches(w.tenant()).getFirst();
        assertThat(p.get("local")).isEqualTo("08:10:00"); // the device's wall clock is kept as evidence
        assertThat(p.get("vn")).isIn("08:00:00", "08:00:01", "07:59:59", "07:59:58", "08:00:02"); // corrected
        assertThat((Integer) p.get("clock_offset_sec")).isBetween(590, 610);
        payload(w, "ZK2", "7," + DAY + "T17:10:00,OUT", "?batchId=b2&deviceTime=" + deviceNow.withNano(0))
                .andExpect(status().isOk()).andExpect(jsonPath("$.clockDrift").value(true));
        assertThat(ADMIN.queryForObject("""
                select count(*) from att.outbox_event where tenant_id = ? and event_type = 'att.DeviceClockDriftDetected'""",
                Integer.class, w.tenant())).isEqualTo(1); // once a day
        String payloadJson = ADMIN.queryForObject("""
                select payload::text from att.outbox_event where tenant_id = ?
                   and event_type = 'att.DeviceClockDriftDetected'""", String.class, w.tenant());
        assertThat(payloadJson).contains("ZK2").doesNotContain("enrol");

        json(w.agent(), post(BASE + "/connector/devices/ZK2/heartbeat"), """
                {"deviceTime":"%s","agentVersion":"1.0.0","bufferedCount":12,"oldestBufferedAt":"%s"}"""
                .formatted(LocalDateTime.now(VN).withNano(0), Instant.now().minus(Duration.ofDays(2))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.clockDrift").value(false))
                .andExpect(jsonPath("$.maxBackfillDays").value(35)).andExpect(jsonPath("$.mergeWindowSeconds")
                        .value(60));
        mvc.perform(get(BASE + "/devices/" + dev + "/connector").with(as(w.admin())))
                .andExpect(jsonPath("$.state.bufferedCount").value(12))
                .andExpect(jsonPath("$.state.agentVersion").value("1.0.0"));
    }

    @Test
    void anAgentFlushesASevenDayOfflineBufferAndTheServerRefusesOnlyWhatIsTooOld() throws Exception {
        World w = world("att-conn-offline");
        UUID dev = onlineDevice(w, "AG1", "GENERIC_JSON", false);
        mapping(w, dev, "55", w.e2());
        ConnectorBuffer buffer = new ConnectorBuffer(Duration.ofDays(7), 10_000);
        Instant now = Instant.now();
        LocalDate today = LocalDate.now(VN);
        for (int d = 7; d >= 1; d--) {
            LocalDate day = today.minusDays(d);
            buffer.add(new DevicePunch("55", day.atTime(8, 0), "IN", "FACE"), now.minus(Duration.ofDays(d)));
            buffer.add(new DevicePunch("55", day.atTime(17, 0), "OUT", "FACE"), now.minus(Duration.ofDays(d)));
        }
        buffer.expire(now);
        int sent = 0;
        boolean lostOnce = false;
        while (true) {
            var batch = buffer.next(4);
            if (batch.isEmpty()) {
                break;
            }
            StringBuilder items = new StringBuilder();
            for (DevicePunch p : batch.get().punches()) {
                items.append(items.isEmpty() ? "" : ",").append("""
                        {"enrolId":"%s","time":"%s","direction":"%s","verifyMethod":"%s"}""".formatted(p.enrolId(),
                        p.localTime(), p.direction(), p.verifyMethod()));
            }
            String r = body(json(w.agent(), post(BASE + "/connector/devices/AG1/batches"), """
                    {"batchId":"%s","punches":[%s]}""".formatted(batch.get().batchId(), items))
                    .andExpect(status().isOk()));
            if (!lostOnce) {
                lostOnce = true; // the first receipt is lost: the agent sends the same batch again
                assertThat((Boolean) JsonPath.read(r, "$.replay")).isFalse();
                continue;
            }
            sent += (Integer) JsonPath.read(r, "$.inserted");
            buffer.acknowledge(batch.get().batchId());
        }
        assertThat(buffer.size()).isZero();
        // 7 days x 2 punches, partitions permitting (a day of the month before the previous one has none)
        long expected = punches(w.tenant()).size();
        assertThat(expected).isBetween(10L, 14L);
        assertThat(sent).isLessThanOrEqualTo(14);
        assertThat(punches(w.tenant())).allMatch(m -> "VALID".equals(m.get("validation_status")));

        // beyond the backfill window (35 days by default): refused, not stored
        LocalDate old = today.minusDays(36);
        json(w.agent(), post(BASE + "/connector/devices/AG1/batches"), """
                {"batchId":"old","punches":[{"enrolId":"55","time":"%sT08:00:00"}]}""".formatted(old))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rejected").value(1))
                .andExpect(jsonPath("$.errors[0].code").value(org.hamcrest.Matchers.oneOf("punch-too-old",
                        "punch-month-not-open")));
        // in the future
        json(w.agent(), post(BASE + "/connector/devices/AG1/batches"), """
                {"batchId":"future","punches":[{"enrolId":"55","time":"%s"}]}"""
                .formatted(LocalDateTime.now(VN).plusHours(2).withNano(0)))
                .andExpect(jsonPath("$.errors[0].code").value("punch-in-future"));
    }

    static String jsonBatch(String batchId, String enrol, LocalDate day, int n) {
        StringBuilder items = new StringBuilder();
        for (int i = 0; i < n; i++) {
            items.append(i == 0 ? "" : ",").append("{\"enrolId\":\"%s\",\"time\":\"%sT%02d:%02d:00\"}"
                    .formatted(enrol, day, 6 + i * 2 / 60, i * 2 % 60)); // 2 min apart: no merge
        }
        return "{\"batchId\":\"%s\",\"punches\":[%s]}".formatted(batchId, items);
    }

    @Test
    void theConnectorPathIsRateLimitedPerTenantWithItsOwnConfiguration() throws Exception {
        // Dev2 ta-p2-r2, D-ta-dev2-07: 2 punches/s with a 10 s burst = at most 20 punches at once
        World w = world("att-conn-rate");
        World other = world("att-conn-rate2");
        UUID dev = onlineDevice(w, "RL1", "GENERIC_JSON", false);
        mapping(w, dev, "77", w.e1());
        UUID dev2 = onlineDevice(other, "RL2", "GENERIC_JSON", false);
        mapping(other, dev2, "77", other.e1());
        limiter.overrideRate(ConnectorService.CONNECTOR_KIND, 2);

        // the agent learns the limit from the heartbeat
        json(w.agent(), post(BASE + "/connector/devices/RL1/heartbeat"), "{\"agentVersion\":\"1.0.0\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.maxBatchSize").value(20))
                .andExpect(jsonPath("$.maxPunchesPerSecond").value(2.0));
        // a batch above the burst can never pass: 422, not a 429 the agent would retry forever
        json(w.agent(), post(BASE + "/connector/devices/RL1/batches"), jsonBatch("b0", "77", DAY, 21))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("batch-exceeds-rate-limit"));
        json(w.agent(), post(BASE + "/connector/devices/RL1/batches"), jsonBatch("b1", "77", DAY, 20))
                .andExpect(status().isOk()).andExpect(jsonPath("$.inserted").value(20));
        // the bucket is empty: the next batch is refused and nothing of it is stored
        json(w.agent(), post(BASE + "/connector/devices/RL1/batches"), jsonBatch("b2", "77", DAY.minusDays(1), 5))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("rate-limited"));
        assertThat(ADMIN.queryForObject("select count(*) from att.device_ingest_batch where tenant_id = ?",
                Integer.class, w.tenant())).isEqualTo(1);
        // another tenant has its own bucket (noisy neighbour, NFR-ATT-010)
        json(other.agent(), post(BASE + "/connector/devices/RL2/batches"), jsonBatch("c1", "77", DAY, 20))
                .andExpect(status().isOk()).andExpect(jsonPath("$.inserted").value(20));
        // the public API has its own kind and configuration: the connector's empty bucket does not block it
        assertThat(limiter.effective(new TenantRateLimiter.Limit("push", 50, 10)).perSecond()).isEqualTo(50);
        // the vendor payload path counts too (same tenant bucket, another device)
        UUID fake = onlineDevice(w, "RL3", "FAKE", false);
        mapping(w, fake, "78", w.e2());
        payload(w, "RL3", "78," + DAY + "T09:00:00", "").andExpect(status().isTooManyRequests());

        // after the refill (0.5 s per punch) the agent goes on
        Thread.sleep(2600);
        json(w.agent(), post(BASE + "/connector/devices/RL1/batches"), jsonBatch("b2", "77", DAY.minusDays(1), 5))
                .andExpect(status().isOk()).andExpect(jsonPath("$.inserted").value(5));
    }

    @Test
    void connectorsAreScopedAndOnlyOnlineDevicesAcceptPushes() throws Exception {
        World w = world("att-conn-scope");
        // a file-import device cannot be pushed to
        json(w.admin(), post(BASE + "/devices"), """
                {"code":"F1","name":"File","terminalCode":"F1","legalEntityId":"%s"}""".formatted(w.le()))
                .andExpect(status().isCreated());
        payload(w, "F1", "1,2027-01-01T08:00:00", "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("device-not-online"));
        // a device of another legal entity is unknown to the agent of LE1
        UUID le2 = FIX.legalEntity(w.tenant(), "LE2");
        UUID other = UUID.fromString(JsonPath.read(body(json(w.admin(), post(BASE + "/devices"), """
                {"code":"X2","name":"Other","terminalCode":"X2","legalEntityId":"%s"}""".formatted(le2))), "$.id"));
        json(w.admin(), put(BASE + "/devices/" + other + "/connector"), """
                {"version":0,"connectorType":"AGENT_PUSH","adapterCode":"FAKE"}""").andExpect(status().isOk());
        payload(w, "X2", "1," + DAY + "T08:00:00", "").andExpect(status().isNotFound());
        // the admin cannot push without att.device.ingest
        mvc.perform(post(BASE + "/connector/devices/X2/payload").with(as(w.admin())).contentType(MediaType.TEXT_PLAIN)
                .content("1," + DAY + "T08:00:00")).andExpect(status().isForbidden());
        json(w.admin(), put(BASE + "/devices/" + other + "/connector"), """
                {"version":1,"connectorType":"AGENT_PUSH","adapterCode":"NOPE"}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-adapter"));
        mvc.perform(get(BASE + "/connectors").with(as(w.admin()))).andExpect(jsonPath("$.length()").value(1));
    }
}
