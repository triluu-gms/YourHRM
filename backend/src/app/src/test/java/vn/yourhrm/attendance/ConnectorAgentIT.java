package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.capture.TenantRateLimiter;
import vn.yourhrm.attendance.internal.application.schedule.AssignmentProjection;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.LineVersion;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * P2C Dev3 (BR-ATT-021, NFR-ATT-004 / 010): the Hikvision ISAPI adapter through the connector port (JSON and
 * multipart pushes) and the on-premise agent API authenticated by a device credential: issue (token shown once),
 * push, replay, revoke, wrong secret / other tenant / other device refused alike.
 */
class ConnectorAgentIT extends IntegrationTest {

    static final String BASE = "/api/v1/attendance";
    static final String AGENT = BASE + "/agent/v1";
    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    /** Yesterday: its partition exists (current or previous month) and it is not in the future. */
    static final LocalDate DAY = LocalDate.now(VN).minusDays(1);

    @Autowired
    AssignmentProjection projection;

    @Autowired
    TenantRateLimiter limiter;

    @AfterEach
    void resetLimits() {
        limiter.reset();
    }

    record World(UUID tenant, TestUser admin, TestUser agent, UUID le, UUID e1) {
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
        World w = new World(tenant, admin, agent, le, Ids.newId());
        ADMIN.update("""
                insert into att.ext_hr_employment (tenant_id, employment_id, person_id, legal_entity_id, hire_date,
                       status, worker_category_code, source_event_id, source_version)
                values (?, ?, ?, ?, date '2020-01-01', 'ACTIVE', 'EMPLOYEE', ?, 1)""",
                w.tenant(), w.e1(), Ids.newId(), w.le(), Ids.newId());
        TenantContext ctx = new TenantContext(w.tenant(), w.admin().userId(), w.admin().identityId().toString(),
                "it", "vi");
        TenantContext.runWith(ctx, () -> projection.apply(new LineVersion(Ids.newId(), Ids.newId(), w.e1(),
                Ids.newId(), "PRIMARY", w.le(), Ids.newId(), null, null, null, null, null, "STAFF", "FULL_TIME",
                BigDecimal.ONE, LocalDate.of(2020, 1, 1), null), false));
        return w;
    }

    ResultActions json(TestUser u, MockHttpServletRequestBuilder req, String body) throws Exception {
        return mvc.perform(req.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    UUID onlineDevice(World w, String code, String adapter) throws Exception {
        UUID id = UUID.fromString(JsonPath.read(body(json(w.admin(), post(BASE + "/devices"), """
                {"code":"%s","name":"Máy %s","terminalCode":"T-%s","vendor":"hikvision","legalEntityId":"%s"}"""
                .formatted(code, code, code, w.le())).andExpect(status().isCreated())), "$.id"));
        json(w.admin(), put(BASE + "/devices/" + id + "/connector"), """
                {"version":0,"connectorType":"AGENT_PUSH","adapterCode":"%s","applyClockCorrection":false}"""
                .formatted(adapter)).andExpect(status().isOk()).andExpect(jsonPath("$.adapterCode").value(adapter));
        json(w.admin(), post(BASE + "/enrolment-mappings"), """
                {"deviceId":"%s","enrolId":"101","employmentId":"%s","validFrom":"2020-01-01"}"""
                .formatted(id, w.e1())).andExpect(status().isCreated());
        return id;
    }

    String hikEvents(String... times) {
        StringBuilder b = new StringBuilder("{\"AcsEvent\":{\"InfoList\":[");
        for (int i = 0; i < times.length; i++) {
            b.append(i == 0 ? "" : ",").append("""
                    {"major":5,"minor":75,"time":"%sT%s+07:00","employeeNoString":"101",
                     "attendanceStatus":"%s","currentVerifyMode":"face"}""".formatted(DAY, times[i],
                    i % 2 == 0 ? "checkIn" : "checkOut"));
        }
        return b.append("]}}").toString();
    }

    List<String> punches(UUID tenant) {
        return ADMIN.queryForList("""
                select to_char(local_ts, 'HH24:MI:SS') || ' ' || validation_status || ' ' || direction || ' '
                       || coalesce(verify_method, '-')
                  from att.raw_punch where tenant_id = ? order by local_ts""", String.class, tenant);
    }

    @Test
    void hikvisionEventsArePushedAsJsonOrMultipartThroughTheSamePort() throws Exception {
        World w = world("att-hik-json");
        onlineDevice(w, "HK1", "HIKVISION_ISAPI");
        mvc.perform(post(BASE + "/connector/devices/HK1/payload").with(as(w.agent()))
                        .contentType(MediaType.APPLICATION_JSON).content(hikEvents("07:55:00", "17:02:00")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.inserted").value(2))
                .andExpect(jsonPath("$.rejected").value(0));
        // the terminal's multipart notification: one JSON part, a picture that is never read
        MockMultipartFile picture = new MockMultipartFile("Picture", "face.jpg", "image/jpeg", new byte[] {1, 2, 3});
        mvc.perform(multipart(BASE + "/connector/devices/HK1/payload").file(picture)
                        .param("event_log", """
                                {"dateTime":"%sT12:00:00+07:00","eventType":"AccessControllerEvent",
                                 "AccessControllerEvent":{"employeeNoString":"101","attendanceStatus":"breakOut",
                                 "currentVerifyMode":"fp"}}""".formatted(DAY))
                        .with(as(w.agent())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.inserted").value(1));
        assertThat(punches(w.tenant())).containsExactly("07:55:00 VALID IN FACE", "12:00:00 VALID OUT FINGERPRINT",
                "17:02:00 VALID OUT FACE");
        // a ZKTeco text payload is refused by a Hikvision device (its adapter reads JSON)
        mvc.perform(post(BASE + "/connector/devices/HK1/payload").with(as(w.agent()))
                        .contentType(MediaType.TEXT_PLAIN).content("101\t" + DAY + " 08:00:00\t0\t1"))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("invalid-json-payload"));
    }

    @Test
    void theAgentPushesWithItsDeviceCredentialOnly() throws Exception {
        World w = world("att-agent-cred");
        UUID dev = onlineDevice(w, "HK2", "HIKVISION_ISAPI");
        String issued = body(json(w.admin(), post(BASE + "/devices/" + dev + "/agent-credentials"),
                "{\"label\":\"Agent nhà máy 1\"}").andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.credential.active").value(true)));
        String token = JsonPath.read(issued, "$.token");
        UUID credentialId = UUID.fromString(JsonPath.read(issued, "$.credential.id"));
        assertThat(token).startsWith("yda1." + w.tenant().toString().replace("-", ""));
        // only the hash is kept, and the list never shows the token
        assertThat(ADMIN.queryForObject("select length(secret_sha256) from att.device_agent_credential where id = ?",
                Integer.class, credentialId)).isEqualTo(32);
        assertThat(body(mvc.perform(get(BASE + "/devices/" + dev + "/agent-credentials").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].secretHint")
                        .value(token.substring(token.length() - 4))))).doesNotContain(token);

        // heartbeat and a vendor payload, without any user JWT
        mvc.perform(post(AGENT + "/heartbeat").header("X-Device-Credential", token)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"agentVersion":"yhrm-agent 0.1","bufferedCount":3}"""))
                .andExpect(status().isOk()).andExpect(jsonPath("$.maxBackfillDays")
                        .value(org.hamcrest.Matchers.greaterThanOrEqualTo(7)));
        mvc.perform(post(AGENT + "/payload").header("X-Device-Credential", token).param("batchId", "buf-1")
                        .contentType(MediaType.APPLICATION_JSON).content(hikEvents("08:01:00")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.inserted").value(1))
                .andExpect(jsonPath("$.replay").value(false));
        // the buffer re-sent after a lost receipt: a replay (NFR-ATT-004)
        mvc.perform(post(AGENT + "/payload").header("X-Device-Credential", token).param("batchId", "buf-1")
                        .contentType(MediaType.APPLICATION_JSON).content(hikEvents("08:01:00")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.replay").value(true));
        mvc.perform(post(AGENT + "/batches").header("X-Device-Credential", token)
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"batchId":"buf-2","punches":[{"enrolId":"101","time":"%sT17:30:00",
                                 "direction":"OUT"}]}""".formatted(DAY)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.inserted").value(1));
        assertThat(punches(w.tenant())).hasSize(2);
        assertThat(ADMIN.queryForObject("""
                select last_used_at is not null from att.device_agent_credential where id = ?""", Boolean.class,
                credentialId)).isTrue();

        // no header, garbage, a wrong secret, the token under another tenant: the same 401
        String wrongSecret = token.substring(0, token.lastIndexOf('.') + 1) + "A".repeat(43);
        UUID other = FIX.tenant("att-agent-other");
        String otherTenant = "yda1." + other.toString().replace("-", "") + token.substring(token.indexOf('.', 5));
        for (String bad : new String[] {null, "Bearer abc", wrongSecret, otherTenant}) {
            MockHttpServletRequestBuilder req = post(AGENT + "/heartbeat").contentType(MediaType.APPLICATION_JSON)
                    .content("{}");
            if (bad != null) {
                req.header("X-Device-Credential", bad);
            }
            mvc.perform(req).andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value("invalid-device-credential"));
        }
        assertThat(ADMIN.queryForObject("select count(*) from att.raw_punch where tenant_id = ?", Integer.class,
                other)).isZero();

        // revoke: needs a reason, then the token stops working
        json(w.admin(), post(BASE + "/devices/" + dev + "/agent-credentials/" + credentialId + "/revoke"),
                "{\"reason\":\" \"}").andExpect(status().is4xxClientError());
        json(w.admin(), post(BASE + "/devices/" + dev + "/agent-credentials/" + credentialId + "/revoke"),
                "{\"reason\":\"Máy chủ agent thay mới\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));
        mvc.perform(post(AGENT + "/heartbeat").header("X-Device-Credential", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action in
                       ('ISSUE_AGENT_CREDENTIAL', 'REVOKE_AGENT_CREDENTIAL')""", Integer.class, w.tenant()))
                .isEqualTo(2);
    }

    @Test
    void aCredentialIsIssuedOnlyForAnOnlineDeviceInScope() throws Exception {
        World w = world("att-agent-file");
        UUID fileDevice = UUID.fromString(JsonPath.read(body(json(w.admin(), post(BASE + "/devices"), """
                {"code":"F1","name":"Máy file","terminalCode":"T-F1","vendor":"zkteco","legalEntityId":"%s"}"""
                .formatted(w.le())).andExpect(status().isCreated())), "$.id"));
        json(w.admin(), post(BASE + "/devices/" + fileDevice + "/agent-credentials"), "{\"label\":\"x\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("device-not-online"));
        // the agent user (att.device.ingest only) cannot issue credentials
        json(w.agent(), post(BASE + "/devices/" + fileDevice + "/agent-credentials"), "{\"label\":\"x\"}")
                .andExpect(status().isForbidden());
    }

    @Test
    void aCredentialExpiresAfterTwelveMonthsByDefaultAndAtMostTwentyFour() throws Exception {
        // ATT-P2C-05: default +365 days, at most +730 days, in the future, never without expiry
        World w = world("att-agent-expiry");
        UUID dev = onlineDevice(w, "HK3", "HIKVISION_ISAPI");
        String path = BASE + "/devices/" + dev + "/agent-credentials";
        Instant before = Instant.now();
        UUID byDefault = UUID.fromString(JsonPath.read(body(json(w.admin(), post(path), "{\"label\":\"mặc định\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.credential.noExpiry").value(false))
                .andExpect(jsonPath("$.credential.expiringSoon").value(false))), "$.credential.id"));
        Instant stored = ADMIN.queryForObject("select expires_at from att.device_agent_credential where id = ?",
                OffsetDateTime.class, byDefault).toInstant();
        assertThat(stored).isBetween(before.plus(Duration.ofDays(365)).minusSeconds(5),
                Instant.now().plus(Duration.ofDays(365)).plusSeconds(5));

        for (Instant bad : new Instant[] {Instant.now().plus(Duration.ofDays(731)), Instant.now().minusSeconds(60)}) {
            json(w.admin(), post(path), "{\"label\":\"x\",\"expiresAt\":\"%s\"}".formatted(bad))
                    .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("invalid-expiry"));
        }
        json(w.admin(), post(path), "{\"label\":\"24 tháng\",\"expiresAt\":\"%s\"}"
                .formatted(Instant.now().plus(Duration.ofDays(730)).minusSeconds(60)))
                .andExpect(status().isCreated());
        json(w.admin(), post(path), "{\"label\":\"sắp hết\",\"expiresAt\":\"%s\"}"
                .formatted(Instant.now().plus(Duration.ofDays(10))))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.credential.expiringSoon").value(true));
        // a credential issued before the decision without expiry is kept (no automatic migration) and flagged
        UUID legacy = Ids.newId();
        ADMIN.update("""
                insert into att.device_agent_credential (tenant_id, id, device_id, label, secret_sha256, secret_hint)
                values (?, ?, ?, 'cũ', decode(repeat('ab', 32), 'hex'), 'abcd')""", w.tenant(), legacy, dev);
        mvc.perform(get(path).with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '%s')].noExpiry".formatted(legacy)).value(true))
                .andExpect(jsonPath("$[?(@.id == '%s')].active".formatted(legacy)).value(true))
                .andExpect(jsonPath("$[?(@.id == '%s')].noExpiry".formatted(byDefault)).value(false));
    }
}
