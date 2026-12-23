package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.publicapi.PublicApiService;
import vn.yourhrm.attendance.internal.application.schedule.AssignmentProjection;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.LineVersion;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Public API v1 (Dev2 ta-p2: BR-ATT-085): punches pushed by employment, idempotent by batch id and per punch, data
 * scope of the API account, per-tenant rate limit, timesheet and leave balance reads.
 */
class PublicApiIT extends IntegrationTest {

    static final String BASE = "/api/v1/attendance/public/v1";
    static final LocalDate DAY = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).minusDays(1);

    @Autowired
    AssignmentProjection projection;

    @Autowired
    PublicApiService api;

    @AfterEach
    void reset() {
        api.resetLimits();
    }

    record World(UUID tenant, TestUser client, UUID le, UUID le2, UUID e1, UUID eOther) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        UUID role = FIX.role(tenant, "API_CLIENT", false, AttendancePermissions.DEVICE_INGEST,
                AttendancePermissions.TIMESHEET_VIEW, AttendancePermissions.LEAVE_BALANCE_VIEW);
        TestUser client = FIX.user(tenant, "api-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(client, role, "LEGAL_ENTITY", List.of(le), true, TestFixtures.EPOCH, null);
        World w = new World(tenant, client, le, le2, Ids.newId(), Ids.newId());
        employment(w, w.e1(), le);
        employment(w, w.eOther(), le2);
        return w;
    }

    void employment(World w, UUID employment, UUID le) {
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, date '2020-01-01', 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                w.tenant(), employment, Ids.newId(), le, Ids.newId());
        TenantContext ctx = new TenantContext(w.tenant(), w.client().userId(), w.client().identityId().toString(),
                "it", "vi");
        TenantContext.runWith(ctx, () -> projection.apply(new LineVersion(Ids.newId(), Ids.newId(), employment,
                Ids.newId(), "PRIMARY", le, Ids.newId(), null, null, null, null, null, "STAFF", "FULL_TIME",
                BigDecimal.ONE, LocalDate.of(2020, 1, 1), null), false));
    }

    ResultActions push(World w, String body) throws Exception {
        return mvc.perform(post(BASE + "/punches").with(as(w.client())).contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    @Test
    void punchesArePushedByEmploymentIdempotentlyAndWithinTheScope() throws Exception {
        World w = world("att-papi-push");
        String body = """
                {"batchId":"erp-1","punches":[
                  {"employmentId":"%s","time":"%sT08:01:00","direction":"IN"},
                  {"employmentId":"%s","time":"%sT17:30:00","direction":"OUT"},
                  {"employmentId":"%s","time":"%sT08:00:00","direction":"IN"},
                  {"employmentId":"%s","time":"%sT08:00:00","direction":"IN"}]}"""
                .formatted(w.e1(), DAY, w.e1(), DAY, w.eOther(), DAY, Ids.newId(), DAY);
        push(w, body).andExpect(status().isOk()).andExpect(jsonPath("$.replay").value(false))
                .andExpect(jsonPath("$.inserted").value(2)).andExpect(jsonPath("$.rejected").value(2))
                .andExpect(jsonPath("$.errors[0].code").value("employment-not-in-scope"))
                .andExpect(jsonPath("$.errors[1].code").value("unknown-employment"));
        push(w, body).andExpect(status().isOk()).andExpect(jsonPath("$.replay").value(true));
        // same punches under another batch id: per-punch dedup
        push(w, """
                {"punches":[{"employmentId":"%s","time":"%sT08:01:00","direction":"IN"}]}""".formatted(w.e1(), DAY))
                .andExpect(status().isOk()).andExpect(jsonPath("$.duplicates").value(1));
        assertThat(ADMIN.queryForList("""
                select source || ' ' || validation_status || ' ' || enrol_id from att.raw_punch where tenant_id = ?
                 order by local_ts""", String.class, w.tenant()))
                .containsExactly("API VALID EMP:" + w.e1(), "API VALID EMP:" + w.e1());
        assertThat(ADMIN.queryForObject("""
                select client_ref from att.device_ingest_batch where tenant_id = ? and batch_key = 'erp-1'""",
                String.class, w.tenant())).isEqualTo("user:" + w.client().userId());

        // reads: own legal entity only
        mvc.perform(get(BASE + "/employments/" + w.e1() + "/timesheet?from=" + DAY + "&to=" + DAY)
                .with(as(w.client()))).andExpect(status().isOk());
        mvc.perform(get(BASE + "/employments/" + w.eOther() + "/timesheet?from=" + DAY + "&to=" + DAY)
                .with(as(w.client()))).andExpect(status().isForbidden());
        mvc.perform(get(BASE + "/employments/" + w.e1() + "/leave-balances").with(as(w.client())))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isArray());
    }

    @Test
    void theTenantIsRateLimited() throws Exception {
        World w = world("att-papi-rate");
        // 50 punches/s with a 10 s burst = 500 punches; the next batch of 300 is refused
        String items = IntStream.range(0, 300).mapToObj(i -> """
                {"employmentId":"%s","time":"%sT%02d:%02d:00","direction":"IN"}"""
                .formatted(w.e1(), DAY, 6 + i / 60, i % 60)).collect(Collectors.joining(","));
        push(w, "{\"batchId\":\"r1\",\"punches\":[" + items + "]}").andExpect(status().isOk());
        String r = push(w, "{\"batchId\":\"r2\",\"punches\":[" + items + "]}").andExpect(status().isTooManyRequests())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(r).contains("rate-limited");
    }
}
