package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.capture.ConnectorService;
import vn.yourhrm.attendance.internal.application.capture.TenantRateLimiter;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * NFR-ATT-001 (Dev2 ta-p2): a shift change of a large factory — 2,000 employees, 10,000 punches pushed by 8 connector
 * agents at once in batches of 250 — is ingested at ≥ 500 punches/s with no punch lost, and the whole load re-sent
 * (lost receipts) stores nothing twice. Measured in-process on the Testcontainers database: an indicative number
 * for the build machine, not a production benchmark (the report records the measured rate).
 */
class PunchIngestLoadIT extends IntegrationTest {

    static final String BASE = "/api/v1/attendance";
    static final LocalDate DAY = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).minusDays(1);
    static final int EMPLOYEES = 2000;
    static final int PER_EMPLOYEE = 5;
    static final int BATCH = 250;
    static final int AGENTS = 8;

    @Autowired
    TenantRateLimiter limiter;

    @AfterEach
    void resetLimits() {
        limiter.reset();
    }

    @Test
    void tenThousandPunchesAreIngestedAtFiveHundredPerSecondWithoutLossOrDuplicates() throws Exception {
        UUID tenant = FIX.tenant("att-load");
        // platform throughput is measured on one tenant: its own 50/s connector limit (D-ta-dev2-07) is lifted here
        limiter.overrideRate(ConnectorService.CONNECTOR_KIND, 0);
        UUID le = FIX.legalEntity(tenant, "LE1");
        List<String> perms = new ArrayList<>(FIX.allCorePermissions());
        perms.addAll(List.of(AttendancePermissions.DEVICE_VIEW, AttendancePermissions.DEVICE_UPDATE));
        UUID role = FIX.role(tenant, "TA_ADMIN", false, perms.toArray(String[]::new));
        TestUser admin = FIX.user(tenant, "ta-load@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID agentRole = FIX.role(tenant, "TA_CONNECTOR", false, AttendancePermissions.DEVICE_INGEST);
        TestUser agent = FIX.user(tenant, "agent-load@test.local");
        FIX.assign(agent, agentRole, "LEGAL_ENTITY", List.of(le), true, TestFixtures.EPOCH, null);

        List<String> codes = new ArrayList<>();
        for (int a = 0; a < AGENTS; a++) {
            String code = "GATE" + a;
            String created = mvc.perform(post(BASE + "/devices").with(as(admin))
                    .contentType(MediaType.APPLICATION_JSON).content("""
                            {"code":"%s","name":"Cổng %s","terminalCode":"T-%s","vendor":"zkteco","legalEntityId":"%s"}"""
                            .formatted(code, code, code, le)))
                    .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
            UUID id = UUID.fromString(JsonPath.read(created, "$.id"));
            mvc.perform(put(BASE + "/devices/" + id + "/connector").with(as(admin))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"version\":0,\"connectorType\":\"AGENT_PUSH\",\"adapterCode\":\"GENERIC_JSON\"}"))
                    .andExpect(status().isOk());
            codes.add(code);
        }
        // 2,000 employees, enrol id valid on every device of the tenant
        for (int i = 0; i < EMPLOYEES; i++) {
            UUID emp = Ids.newId();
            ADMIN.update("""
                    insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                           status, worker_category_code, source_event_id, source_version)
                    values (?, ?, ?, ?, date '2020-01-01', 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                    tenant, emp, Ids.newId(), le, Ids.newId());
            ADMIN.update("""
                    insert into att.enrolment_mapping (tenant_id, enrol_id, employment_id, valid_from)
                    values (?, ?, ?, date '2020-01-01')""", tenant, String.valueOf(10000 + i), emp);
        }
        // batches: employee i punches at 06:00 + 2 min * k on the gate (i % AGENTS)
        List<String[]> batches = new ArrayList<>();
        for (int a = 0; a < AGENTS; a++) {
            List<String> items = new ArrayList<>();
            for (int i = a; i < EMPLOYEES; i += AGENTS) {
                for (int k = 0; k < PER_EMPLOYEE; k++) {
                    int minute = 360 + 2 * k + (i % 7);
                    items.add("{\"enrolId\":\"%d\",\"time\":\"%sT%02d:%02d:%02d\",\"direction\":\"%s\"}"
                            .formatted(10000 + i, DAY, minute / 60, minute % 60, i % 60, k % 2 == 0 ? "IN" : "OUT"));
                }
            }
            for (int from = 0; from < items.size(); from += BATCH) {
                List<String> part = items.subList(from, Math.min(items.size(), from + BATCH));
                batches.add(new String[] {codes.get(a), "{\"batchId\":\"%s-%d\",\"punches\":[%s]}"
                        .formatted(codes.get(a), from / BATCH, String.join(",", part))});
            }
        }
        int total = EMPLOYEES * PER_EMPLOYEE;

        AtomicInteger inserted = new AtomicInteger();
        long ms = run(agent, batches, inserted, "$.inserted");
        double rate = total * 1000.0 / ms;
        System.out.printf("NFR-ATT-001: %d punches in %d ms = %.0f punches/s (%d agents, batches of %d)%n", total, ms,
                rate, AGENTS, BATCH);
        assertThat(inserted.get()).isEqualTo(total);
        assertThat(ADMIN.queryForObject("""
                select count(*) from att.raw_punch where tenant_id = ? and validation_status = 'VALID'""",
                Integer.class, tenant)).isEqualTo(total);
        assertThat(rate).isGreaterThanOrEqualTo(500);

        // every agent lost its receipts and re-sends everything: replays only, nothing stored twice
        AtomicInteger replayed = new AtomicInteger();
        long ms2 = run(agent, batches, replayed, "$.items");
        System.out.printf("NFR-ATT-001 replay: %d punches in %d ms%n", total, ms2);
        assertThat(replayed.get()).isEqualTo(total);
        assertThat(ADMIN.queryForObject("select count(*) from att.raw_punch where tenant_id = ?", Integer.class,
                tenant)).isEqualTo(total);
    }

    private long run(TestUser agent, List<String[]> batches, AtomicInteger counter, String field) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(AGENTS);
        long t0 = System.nanoTime();
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (String[] b : batches) {
                fs.add(pool.submit(() -> {
                    String r = mvc.perform(post(BASE + "/connector/devices/" + b[0] + "/batches").with(as(agent))
                            .contentType(MediaType.APPLICATION_JSON).content(b[1]))
                            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
                    counter.addAndGet(JsonPath.<Integer>read(r, field));
                    return null;
                }));
            }
            for (Future<?> f : fs) {
                f.get();
            }
        } finally {
            pool.shutdown();
        }
        return (System.nanoTime() - t0) / 1_000_000;
    }
}
