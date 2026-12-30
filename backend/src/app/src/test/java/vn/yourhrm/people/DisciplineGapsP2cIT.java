package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.domain.discipline.DisciplineRules;
import vn.yourhrm.people.internal.domain.discipline.LiabilityRules;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * P2C Dev8: the People backend gaps found while building the P2 screens (report 2026-12-29-p2c-dev2 §2) - tenant-wide
 * lists of work suspensions and material liabilities (BR-PPL-082/083), the cancellation reason of a suspension, the
 * hearing minutes upload and the CLOSED state of a discipline case (BR-PPL-080).
 */
class DisciplineGapsP2cIT extends SeparationTestBase {

    @Autowired
    BusinessClock clock;

    @BeforeAll
    static void rules() {
        TestLegalParameters.define(DisciplineRules.LEGAL_KEY, Map.of(
                "months", Map.of("GENERAL", 6, "FINANCE_ASSET_SECRET", 12),
                "extension_days", 60,
                "max_extend_raise_months", 6,
                "expunge_months", Map.of("REPRIMAND", 3, "EXTEND_RAISE", 6, "DEMOTION", 36),
                "max_days", Map.of("STANDARD", 15, "SPECIAL", 90),
                "advance_pct", 50));
        TestLegalParameters.define(LiabilityRules.CAP_KEY, 30);
    }

    private String suspend(World w, LocalDate from, LocalDate to) throws Exception {
        return body(postJson(w.hr(), "/api/v1/people/work-suspensions", "{\"employmentId\":\""
                + w.emp().employmentId() + "\",\"fromDate\":\"" + from + "\",\"toDate\":\"" + to
                + "\",\"reason\":\"Xác minh thất thoát\"}").andExpect(status().isCreated()));
    }

    private String liability(World w) throws Exception {
        return body(postJson(w.hr(), "/api/v1/people/liabilities", "{\"employmentId\":\"" + w.emp().employmentId()
                + "\",\"incidentDate\":\"" + clock.today().minusDays(5) + "\",\"description\":\"Làm hỏng máy in\","
                + "\"damageAmount\":7000000,\"compensationAmount\":6000000,\"monthlyAmount\":3000000,"
                + "\"firstPayMonth\":\"" + clock.today().plusMonths(1).withDayOfMonth(1) + "\"}")
                .andExpect(status().isCreated()));
    }

    /** A user holding {@code permission} on one org unit only. */
    private TestUser scoped(World w, String permission, UUID orgUnit) {
        UUID role = FIX.role(w.tenant(), "SCOPED_" + Ids.newId().toString().substring(28), false, permission);
        TestUser u = FIX.user(w.tenant(), "sc-" + Ids.newId().toString().substring(28) + "@test.local");
        FIX.assign(u, role, "ORG_UNIT", List.of(orgUnit), true, TestFixtures.EPOCH, null);
        return u;
    }

    @Test
    void suspensionsAndLiabilitiesAreListedTenantWideInScope() throws Exception {
        World w = world("gap1-lists");
        LocalDate today = clock.today();
        suspend(w, today, today.plusDays(4));
        liability(w);

        mvc.perform(get("/api/v1/people/work-suspensions").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].employeeNo").value(employeeNo(w)))
                .andExpect(jsonPath("$.items[0].employeeName").isNotEmpty())
                .andExpect(jsonPath("$.items[0].status").value("ACTIVE"));
        mvc.perform(get("/api/v1/people/work-suspensions").param("status", "ENDED").with(as(w.hr())))
                .andExpect(jsonPath("$.total").value(0));
        mvc.perform(get("/api/v1/people/work-suspensions").param("status", "BOGUS").with(as(w.hr())))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(get("/api/v1/people/work-suspensions").param("q", employeeNo(w)).with(as(w.hr())))
                .andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/v1/people/work-suspensions").param("q", "ZZZ-nobody").with(as(w.hr())))
                .andExpect(jsonPath("$.total").value(0));

        mvc.perform(get("/api/v1/people/liabilities").param("status", "DRAFT").param("size", "10")
                        .with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.items[0].employeeNo").value(employeeNo(w)))
                .andExpect(jsonPath("$.items[0].plan.length()").value(2));
        mvc.perform(get("/api/v1/people/liabilities").param("from", today.toString()).with(as(w.hr())))
                .andExpect(jsonPath("$.total").value(0));

        // data scope: a viewer of another org unit sees nothing; of the employee's unit, the rows
        var other = FIX.orgUnit(w.tenant(), "OTHER", null, w.le(), null, TestFixtures.EPOCH, null);
        TestUser outsider = scoped(w, PeoplePermissions.DISCIPLINE_VIEW, other.id());
        mvc.perform(get("/api/v1/people/work-suspensions").with(as(outsider)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0));
        TestUser insider = scoped(w, PeoplePermissions.LIABILITY_VIEW, w.unit().id());
        mvc.perform(get("/api/v1/people/liabilities").with(as(insider)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get("/api/v1/people/liabilities").with(as(outsider))).andExpect(status().isForbidden());
    }

    @Test
    void aCancelledSuspensionKeepsItsReason() throws Exception {
        World w = world("gap2-cancel");
        LocalDate today = clock.today();
        String sid = id(suspend(w, today, today.plusDays(2)));
        postJson(w.hr(), "/api/v1/people/work-suspensions/" + sid + "/cancel", "{\"version\":0}")
                .andExpect(status().isBadRequest());
        postJson(w.hr(), "/api/v1/people/work-suspensions/" + sid + "/cancel",
                "{\"reason\":\"Mở nhầm hồ sơ\",\"version\":0}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelReason").value("Mở nhầm hồ sơ"));
        assertThat(ADMIN.queryForObject(
                "select cancel_reason from hr.work_suspension where id = ?", String.class, UUID.fromString(sid)))
                .isEqualTo("Mở nhầm hồ sơ");
    }

    private String openCase(World w) throws Exception {
        return id(body(postJson(w.hr(), "/api/v1/people/discipline-cases", "{\"employmentId\":\""
                + w.emp().employmentId() + "\",\"violationDate\":\"" + clock.today().minusDays(3)
                + "\",\"description\":\"Đi muộn nhiều lần\"}").andExpect(status().isCreated())));
    }

    private void hearing(World w, String id) throws Exception {
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + id + "/hearing",
                "{\"hearingDate\":\"" + clock.today() + "\",\"version\":0,\"attendees\":["
                        + "{\"role\":\"EMPLOYEE\",\"fullName\":\"Nguyễn An\",\"attended\":true},"
                        + "{\"role\":\"UNION_REP\",\"fullName\":\"Trần Bình\",\"attended\":true}]}")
                .andExpect(status().isOk());
    }

    static final byte[] PDF = "%PDF-1.7\n1 0 obj << >> endobj\n%%EOF".getBytes(StandardCharsets.US_ASCII);

    @Test
    void theHearingMinutesAreUploadedAndLinked() throws Exception {
        World w = world("gap3-minutes");
        String id = openCase(w);
        // not before the hearing is scheduled
        mvc.perform(multipart("/api/v1/people/discipline-cases/" + id + "/minutes")
                        .file(new MockMultipartFile("file", "bien-ban.pdf", "application/pdf", PDF))
                        .param("version", "0").with(as(w.hr())))
                .andExpect(status().isConflict());
        hearing(w, id);
        String json = body(mvc.perform(multipart("/api/v1/people/discipline-cases/" + id + "/minutes")
                        .file(new MockMultipartFile("file", "bien-ban.pdf", "application/pdf", PDF))
                        .param("version", "1").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.hearingMinutesDocumentId").isNotEmpty())
                .andExpect(jsonPath("$.version").value(2)));
        String doc = JsonPath.read(json, "$.hearingMinutesDocumentId");
        assertThat(ADMIN.queryForObject("select document_type_code || ':' || owner_entity_id from core.document"
                + " where id = ?", String.class, UUID.fromString(doc))).isEqualTo("HR_DISCIPLINE_RECORD:" + id);
        // a later hearing update without a document id keeps the uploaded minutes
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + id + "/hearing",
                "{\"hearingDate\":\"" + clock.today() + "\",\"version\":2,\"unionRepresentativeNote\":\"x\","
                        + "\"attendees\":[{\"role\":\"EMPLOYEE\",\"fullName\":\"Nguyễn An\"}]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.hearingMinutesDocumentId").value(doc));
    }

    @Test
    void aCaseIsClosedWithoutSanctionOrByADismissal() throws Exception {
        World w = world("gap4-closed");
        // PPL-P2C-18: closed without sanction straight from OPEN (verified, no violation / limitation expired)
        String open = openCase(w);
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + open + "/close", "{\"version\":0}")
                .andExpect(status().isBadRequest());
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + open + "/close",
                "{\"reason\":\"Hết thời hiệu xử lý\",\"version\":0}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.closeReason").value("Hết thời hiệu xử lý"))
                .andExpect(jsonPath("$.decisionId").isEmpty());
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + open + "/cancel", "{\"reason\":\"x\",\"version\":1}")
                .andExpect(status().isConflict());
        String id = openCase(w);
        hearing(w, id);
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + id + "/close", "{\"version\":1}")
                .andExpect(status().isBadRequest());
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + id + "/close",
                "{\"reason\":\"Không đủ căn cứ vi phạm\",\"version\":1}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.closedOn").value(clock.today().toString()))
                .andExpect(jsonPath("$.closeReason").value("Không đủ căn cứ vi phạm"));
        mvc.perform(get("/api/v1/people/discipline-cases").with(as(w.hr())))
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get("/api/v1/people/discipline-cases").param("status", "CLOSED").with(as(w.hr())))
                .andExpect(jsonPath("$.length()").value(2));

        // an approved dismissal is closed at once (never expunged) and still published
        String d = openCase(w);
        hearing(w, d);
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + d + "/proposal",
                "{\"sanctionCode\":\"DISMISSAL\",\"version\":1}").andExpect(status().isOk());
        decide(w.approver(), UUID.fromString(d), "APPROVE");
        mvc.perform(get("/api/v1/people/discipline-cases/" + d).with(as(w.hr())))
                .andExpect(jsonPath("$.status").value("CLOSED")).andExpect(jsonPath("$.expungeDate").isEmpty())
                .andExpect(jsonPath("$.closedOn").value(clock.today().toString()));
        assertThat(events(w.tenant(), "people.DisciplineDecided")).hasSize(1);
        // a decided case cannot be cancelled any more (CANCELLED only before a decision)
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + d + "/cancel",
                "{\"reason\":\"mở nhầm\",\"version\":" + version(d) + "}").andExpect(status().isConflict());
    }

    static int version(String caseId) {
        return ADMIN.queryForObject("select version from hr.discipline_case where id = ?", Integer.class,
                UUID.fromString(caseId));
    }

    static String employeeNo(World w) {
        return ADMIN.queryForObject("select employee_no from hr.employment where id = ?", String.class,
                w.emp().employmentId());
    }

    static String id(String json) {
        return JsonPath.read(json, "$.id");
    }
}
