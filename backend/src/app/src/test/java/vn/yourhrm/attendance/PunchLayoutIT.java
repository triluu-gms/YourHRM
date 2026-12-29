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
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.schedule.AssignmentProjection;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.LineVersion;
import vn.yourhrm.core.api.DocumentScanResults;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * P2C Dev3 (US-ATT-017, BR-ATT-021 (b) / 025): a tenant-defined layout of the tenant's own export, preview, conversion
 * into the standard template and the import of the converted file through Core's engine (ATT_PUNCH_EXCEL).
 */
class PunchLayoutIT extends IntegrationTest {

    static final String BASE = "/api/v1/attendance";
    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    /** A day of the previous month: its raw_punch partition exists, and it is not in the future. */
    static final LocalDate DAY = LocalDate.now(VN).minusMonths(1).withDayOfMonth(10);

    @Autowired
    AssignmentProjection projection;

    @Autowired
    DocumentScanResults scans;

    record World(UUID tenant, TestUser admin, TestUser importer, UUID le, UUID e1) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        List<String> perms = new ArrayList<>(FIX.allCorePermissions());
        perms.addAll(List.of(AttendancePermissions.DEVICE_VIEW, AttendancePermissions.DEVICE_UPDATE,
                AttendancePermissions.PUNCH_VIEW, AttendancePermissions.PUNCH_IMPORT));
        UUID role = FIX.role(tenant, "TA_ADMIN", false, perms.toArray(String[]::new));
        TestUser admin = FIX.user(tenant, "ta-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID importRole = FIX.role(tenant, "TA_IMPORT", false, AttendancePermissions.PUNCH_IMPORT,
                AttendancePermissions.DEVICE_UPDATE);
        TestUser importer = FIX.user(tenant, "imp-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(importer, importRole, "LEGAL_ENTITY", List.of(le), true, TestFixtures.EPOCH, null);
        World w = new World(tenant, admin, importer, le, Ids.newId());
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

    ResultActions json(TestUser u, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req,
            String body) throws Exception {
        return mvc.perform(req.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    static final String LAYOUT = """
            {"code":"soft-1","nameVi":"Phần mềm chấm công A","headerRow":2,
             "columns":{"enrol_id":"Mã CC","date_time":"Thời gian","direction":"Loại"},
             "dateTimePattern":"dd/MM/yyyy HH:mm","directionIn":["V"],"directionOut":["R"],
             "defaultTerminal":"T-A1"}""";

    @Test
    void aTenantLayoutConvertsItsFileAndTheConvertedFileImportsThroughCore() throws Exception {
        World w = world("att-layout");
        // device + mapping for the default terminal of the layout
        UUID dev = UUID.fromString(JsonPath.read(body(json(w.admin(), post(BASE + "/devices"), """
                {"code":"A1","name":"Máy A1","terminalCode":"T-A1","vendor":"other","legalEntityId":"%s"}"""
                .formatted(w.le())).andExpect(status().isCreated())), "$.id"));
        json(w.admin(), post(BASE + "/enrolment-mappings"), """
                {"deviceId":"%s","enrolId":"101","employmentId":"%s","validFrom":"2020-01-01"}"""
                .formatted(dev, w.e1())).andExpect(status().isCreated());

        // a tenant-wide scope is needed to define a layout; the code is upper-cased
        json(w.importer(), post(BASE + "/punch-layouts"), LAYOUT).andExpect(status().isForbidden());
        String created = body(json(w.admin(), post(BASE + "/punch-layouts"), LAYOUT)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.code").value("SOFT-1"))
                .andExpect(jsonPath("$.status").value("ACTIVE")));
        UUID layout = UUID.fromString(JsonPath.read(created, "$.id"));
        json(w.admin(), post(BASE + "/punch-layouts"), LAYOUT).andExpect(status().isConflict());
        json(w.admin(), post(BASE + "/punch-layouts"), """
                {"code":"BAD","nameVi":"x","columns":{"enrol_id":"A"}}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-layout"));

        String d = DAY.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
        String csv = "Báo cáo chấm công;;;\nSTT;Mã CC;Thời gian;Loại\n1;101;" + d + " 07:58;V\n2;101;" + d
                + " 17:31;R\n3;101;" + d + " 25:00;V\n";
        MockMultipartFile file = new MockMultipartFile("file", "cham-cong.csv", "text/csv",
                csv.getBytes(StandardCharsets.UTF_8));
        mvc.perform(multipart(BASE + "/punch-layouts/" + layout + "/preview").file(file).with(as(w.importer())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.convertedRows").value(2))
                .andExpect(jsonPath("$.errors[0].row").value(5))
                .andExpect(jsonPath("$.unmappedHeaders[0]").value("STT"))
                .andExpect(jsonPath("$.targetImportType").value("ATT_PUNCH_EXCEL"));
        byte[] converted = mvc.perform(multipart(BASE + "/punch-layouts/" + layout + "/convert").file(file)
                        .with(as(w.importer())))
                .andExpect(status().isOk()).andExpect(header().string("X-Converted-Rows", "2"))
                .andExpect(header().string("X-Row-Errors", "1"))
                .andReturn().getResponse().getContentAsByteArray();

        // the converted workbook is a standard template file for Core's engine
        String job = body(mvc.perform(multipart("/api/v1/core/imports/jobs")
                        .file(new MockMultipartFile("file", "cham-cong-SOFT-1.xlsx", "application/octet-stream",
                                converted))
                        .param("importType", "ATT_PUNCH_EXCEL").with(as(w.admin())))
                .andExpect(status().isAccepted()));
        UUID jobId = UUID.fromString(JsonPath.read(job, "$.id"));
        UUID doc = UUID.fromString(JsonPath.read(job, "$.fileDocumentId"));
        String key = ADMIN.queryForObject("select object_key from core.document_version where tenant_id = ?"
                + " and document_id = ? and version_no = 1", String.class, w.tenant(), doc);
        scans.report(w.tenant(), key, "CLEAN");
        await(w.admin(), jobId, "VALIDATED");
        mvc.perform(post("/api/v1/core/imports/jobs/" + jobId + "/commit").with(as(w.admin())))
                .andExpect(status().isAccepted());
        await(w.admin(), jobId, "COMMITTED");
        assertThat(ADMIN.queryForList("""
                select terminal_code || ' ' || enrol_id || ' ' || to_char(local_ts, 'HH24:MI') || ' ' || direction
                       || ' ' || validation_status
                  from att.raw_punch where tenant_id = ? order by local_ts""", String.class, w.tenant()))
                .containsExactly("T-A1 101 07:58 IN VALID", "T-A1 101 17:31 OUT VALID");

        // an inactive layout converts nothing
        json(w.admin(), put(BASE + "/punch-layouts/" + layout), """
                {"version":0,"nameVi":"Phần mềm chấm công A","headerRow":2,
                 "columns":{"enrol_id":"Mã CC","date_time":"Thời gian","direction":"Loại"},
                 "dateTimePattern":"dd/MM/yyyy HH:mm","status":"INACTIVE"}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        mvc.perform(multipart(BASE + "/punch-layouts/" + layout + "/convert").file(file).with(as(w.importer())))
                .andExpect(status().isConflict());
        mvc.perform(get(BASE + "/punch-layouts").with(as(w.importer()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("INACTIVE"));
    }

    String await(TestUser user, UUID job, String expected) throws Exception {
        String last = null;
        for (int i = 0; i < 300; i++) {
            String b = body(mvc.perform(get("/api/v1/core/imports/jobs/" + job).with(as(user))));
            last = JsonPath.read(b, "$.status");
            if (expected.equals(last)) {
                return b;
            }
            if ("FAILED".equals(last)) {
                throw new AssertionError("Job failed: " + JsonPath.read(b, "$.failureReason"));
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Job " + job + " stayed " + last + ", expected " + expected);
    }
}
