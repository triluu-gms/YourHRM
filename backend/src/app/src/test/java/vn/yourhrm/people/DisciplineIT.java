package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.people.internal.application.discipline.DisciplineService;
import vn.yourhrm.people.internal.domain.discipline.DisciplineRules;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Labour discipline (BR-PPL-080/081/084) and work suspension (BR-PPL-082): case, hearing with the union
 * representative, fine ban, limitation, Core approval, DisciplineDecided, expungement; suspension limits and events.
 */
class DisciplineIT extends SeparationTestBase {

    @Autowired
    BusinessClock clock;
    @Autowired
    DisciplineService discipline;

    @BeforeAll
    static void disciplineRules() {
        TestLegalParameters.define(DisciplineRules.LEGAL_KEY, Map.of(
                "months", Map.of("GENERAL", 6, "FINANCE_ASSET_SECRET", 12),
                "extension_days", 60,
                "max_extend_raise_months", 6,
                "expunge_months", Map.of("REPRIMAND", 3, "EXTEND_RAISE", 6, "DEMOTION", 36),
                "max_days", Map.of("STANDARD", 15, "SPECIAL", 90),
                "advance_pct", 50));
    }

    private String openCase(World w, LocalDate violation) throws Exception {
        return body(postJson(w.hr(), "/api/v1/people/discipline-cases", "{\"employmentId\":\""
                + w.emp().employmentId() + "\",\"violationDate\":\"" + violation + "\",\"ruleReference\":\"NQLĐ Đ.12\","
                + "\"description\":\"Đi muộn nhiều lần\"}").andExpect(status().isCreated()));
    }

    private void hearing(World w, String id, int version) throws Exception {
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + id + "/hearing",
                "{\"hearingDate\":\"" + clock.today() + "\",\"version\":" + version + ",\"attendees\":["
                        + "{\"role\":\"EMPLOYEE\",\"fullName\":\"Nguyễn An\",\"attended\":true}]}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("union-representative-required"));
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + id + "/hearing",
                "{\"hearingDate\":\"" + clock.today() + "\",\"version\":" + version + ",\"attendees\":["
                        + "{\"role\":\"EMPLOYEE\",\"fullName\":\"Nguyễn An\",\"attended\":true},"
                        + "{\"role\":\"UNION_REP\",\"fullName\":\"Trần Bình\",\"attended\":true}]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("HEARING"))
                .andExpect(jsonPath("$.attendees.length()").value(2));
    }

    @Test
    void aDisciplineIsHeardApprovedPublishedAndExpunged() throws Exception {
        World w = world("disc-flow");
        LocalDate today = clock.today();
        String created = openCase(w, today.minusDays(10));
        String id = JsonPath.read(created, "$.id");
        assertThat((String) JsonPath.read(created, "$.limitationDeadline"))
                .isEqualTo(today.minusDays(10).plusMonths(6).toString());
        hearing(w, id, 0);

        // a fine instead of a sanction is refused; extend-raise beyond the legal maximum too
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + id + "/proposal",
                "{\"sanctionCode\":\"FINE\",\"version\":1}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("fine-prohibited"));
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + id + "/proposal",
                "{\"sanctionCode\":\"EXTEND_RAISE\",\"sanctionMonths\":7,\"version\":1}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-sanction-months"));
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + id + "/proposal",
                "{\"sanctionCode\":\"EXTEND_RAISE\",\"sanctionMonths\":6,\"version\":1}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.decisionNo").isNotEmpty());
        assertThat(ADMIN.queryForObject("select request_summary ->> 'sanctionCode' from core.workflow_instance "
                + "where subject_id = ?", String.class, UUID.fromString(id))).isEqualTo("EXTEND_RAISE");

        decide(w.approver(), UUID.fromString(id), "APPROVE");
        mvc.perform(get("/api/v1/people/discipline-cases/" + id).with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DECIDED"))
                .andExpect(jsonPath("$.sanctionTo").value(today.plusMonths(6).minusDays(1).toString()))
                .andExpect(jsonPath("$.expungeDate").value(today.plusMonths(6).toString()));
        assertThat(events(w.tenant(), "people.DisciplineDecided")).hasSize(1);
        // BR-PPL-042/081: the sanction extends the grade-step period by its months from the sanction start
        assertThat(ADMIN.queryForObject("""
                select extension_months || ':' || effective_date || ':' || status from hr.grade_progression_extension
                 where source_type = 'DISCIPLINE' and source_ref = ?::uuid""", String.class, id))
                .isEqualTo("6:" + today + ":ACTIVE");
        assertThat((String) events(w.tenant(), "people.DisciplineDecided").getFirst().get("payload"))
                .contains("\"sanctionCode\":\"EXTEND_RAISE\"").doesNotContain("Đi muộn");

        // early expungement only after half of the period; the daily job expunges when due
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + id + "/expunge",
                "{\"reason\":\"tiến bộ\",\"version\":" + version(id) + "}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("early-expunge-not-allowed"));
        Map<String, Object> run = in(w.hr(), () -> discipline.expungeDue(today.plusMonths(6)));
        assertThat(run).containsEntry("expunged", 1);
        assertThat(ADMIN.queryForObject("select status || ':' || expunge_kind from hr.discipline_case where id = ?",
                String.class, UUID.fromString(id))).isEqualTo("EXPUNGED:AUTO");
        assertThat(events(w.tenant(), "people.DisciplineExpunged")).hasSize(1);
    }

    @Test
    void theLimitationAndAReturnedApprovalAreHandled() throws Exception {
        World w = world("disc-limit");
        LocalDate today = clock.today();
        String id = JsonPath.read(openCase(w, today.minusMonths(7)), "$.id");
        hearing(w, id, 0);
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + id + "/proposal",
                "{\"sanctionCode\":\"REPRIMAND\",\"version\":1}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("limitation-expired"));
        // an extension after a forbidden period (e.g. sick leave until 20 days ago) within 60 days is accepted
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + id + "/proposal",
                "{\"sanctionCode\":\"REPRIMAND\",\"forbiddenPeriodEnd\":\"" + today.minusDays(20)
                        + "\",\"limitationExtendedTo\":\"" + today.plusDays(100) + "\",\"limitationExtensionReason\":"
                        + "\"nghỉ ốm\",\"version\":1}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("limitation-extension-too-long"));
        postJson(w.hr(), "/api/v1/people/discipline-cases/" + id + "/proposal",
                "{\"sanctionCode\":\"REPRIMAND\",\"forbiddenPeriodEnd\":\"" + today.minusDays(20)
                        + "\",\"limitationExtendedTo\":\"" + today.plusDays(10) + "\",\"limitationExtensionReason\":"
                        + "\"nghỉ ốm\",\"version\":1}")
                .andExpect(status().isOk());
        decide(w.approver(), UUID.fromString(id), "REJECT");
        mvc.perform(get("/api/v1/people/discipline-cases/" + id).with(as(w.hr())))
                .andExpect(jsonPath("$.status").value("HEARING")).andExpect(jsonPath("$.decisionId").isEmpty());
        assertThat(events(w.tenant(), "people.DisciplineDecided")).isEmpty();
    }

    @Test
    void aWorkSuspensionIsLimitedAndPublishedToPayroll() throws Exception {
        World w = world("disc-susp");
        LocalDate today = clock.today();
        String json = "{\"employmentId\":\"" + w.emp().employmentId() + "\",\"fromDate\":\"" + today
                + "\",\"toDate\":\"" + today.plusDays(15) + "\",\"reason\":\"Xác minh thất thoát\"}";
        postJson(w.hr(), "/api/v1/people/work-suspensions", json)
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("suspension-too-long"));
        String s = body(postJson(w.hr(), "/api/v1/people/work-suspensions",
                json.replace(today.plusDays(15).toString(), today.plusDays(14).toString()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.days").value(15))
                .andExpect(jsonPath("$.advancePct").value(50)));
        postJson(w.hr(), "/api/v1/people/work-suspensions",
                json.replace(today.plusDays(15).toString(), today.plusDays(3).toString()))
                .andExpect(status().isConflict());
        String sid = JsonPath.read(s, "$.id");
        postJson(w.hr(), "/api/v1/people/work-suspensions/" + sid + "/end",
                "{\"endedOn\":\"" + today.plusDays(5) + "\",\"outcome\":\"NOT_DISCIPLINED\",\"version\":0}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ENDED"))
                .andExpect(jsonPath("$.toDate").value(today.plusDays(5).toString()));
        assertThat(events(w.tenant(), "people.WorkSuspensionChanged"))
                .extracting(e -> JsonPath.read((String) e.get("payload"), "$.status") + ":"
                        + JsonPath.read((String) e.get("payload"), "$.fullPayBack"))
                .containsExactly("ACTIVE:false", "ENDED:true");
    }

    private static int version(String caseId) {
        return ADMIN.queryForObject("select version from hr.discipline_case where id = ?", Integer.class,
                UUID.fromString(caseId));
    }
}
