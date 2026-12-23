package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Dev1 ppl-p2, BR-PPL-005: the employment history of a rehired person and the seniority choice (new start, earlier
 * service recognised, or a date of HR's own), published as {@code people.SeniorityRecognised}.
 */
class RehireIT extends AssignmentTestSupport {

    static final LocalDate OLD_HIRE = LocalDate.of(2020, 1, 1);
    static final LocalDate OLD_END = LocalDate.of(2021, 12, 31);

    ResultActions choose(TestUser user, UUID employment, String body) throws Exception {
        return mvc.perform(put("/api/v1/people/employments/" + employment + "/seniority").with(as(user))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void aRehireSeesItsHistoryAndHrChoosesHowSeniorityCounts() throws Exception {
        World w = world("rehire");
        UUID old = UUID.randomUUID();
        ADMIN.update("""
                insert into hr.employment (tenant_id, id, person_id, legal_entity_id, employee_no, hire_date,
                       original_hire_date, seniority_date, end_date, status, worker_category_code, is_rehire_eligible)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, 'TERMINATED', 'EMPLOYEE', true)""",
                w.tenant(), old, w.emp().personId(), w.le(), "OLD-" + w.tenant().toString().substring(30), OLD_HIRE,
                OLD_HIRE, OLD_HIRE, OLD_END);

        mvc.perform(get("/api/v1/people/persons/" + w.emp().personId() + "/employment-history").with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rehireEligible").value(true))
                .andExpect(jsonPath("$.employments", hasSize(2)))
                .andExpect(jsonPath("$.employments[0].employmentId").value(old.toString()))
                .andExpect(jsonPath("$.employments[0].endDate").value(OLD_END.toString()))
                .andExpect(jsonPath("$.employments[1].employmentId").value(w.emp().employmentId().toString()));

        // the service of the earlier employment (2020-01-01..2021-12-31 = 731 days) is added
        choose(w.hr(), w.emp().employmentId(), "{\"mode\":\"RECOGNISE_PRIOR\",\"reason\":\"Chính sách tái tuyển\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recognisedDays").value(731))
                .andExpect(jsonPath("$.seniorityDate").value(HIRE.minusDays(731).toString()))
                .andExpect(jsonPath("$.originalHireDate").value(OLD_HIRE.toString()));
        assertThat(ADMIN.queryForObject("select previous_employment_id from hr.employment where id = ?", UUID.class,
                w.emp().employmentId())).isEqualTo(old);
        List<String> events = events(w.tenant(), "people.SeniorityRecognised");
        assertThat(events).hasSize(1);
        assertThat((String) JsonPath.read(events.getFirst(), "$.mode")).isEqualTo("RECOGNISE_PRIOR");
        assertThat((List<?>) JsonPath.read(events.getFirst(), "$.previousEmploymentIds")).hasSize(1);
        mvc.perform(get("/api/v1/people/employments/" + w.emp().employmentId() + "/timeline").with(as(w.hr()))
                        .param("category", "HIRE"))
                .andExpect(jsonPath("$[0].eventType").value("people.SeniorityRecognised"));

        // a date of HR's own must lie between the first hire and the hire date
        choose(w.hr(), w.emp().employmentId(), """
                {"mode":"CUSTOM","seniorityDate":"%s","reason":"x"}""".formatted(OLD_HIRE.minusDays(1)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-seniority-date"));
        choose(w.hr(), w.emp().employmentId(), "{\"mode\":\"NEW\",\"reason\":\"Tính lại từ đầu\"}")
                .andExpect(jsonPath("$.seniorityDate").value(HIRE.toString()));
        mvc.perform(get("/api/v1/people/employments/" + w.emp().employmentId() + "/seniority").with(as(w.hr())))
                .andExpect(jsonPath("$.seniorityDate").value(HIRE.toString()));

        // nobody to recognise for a first-time employee
        choose(w.hr(), w.manager().employmentId(), "{\"mode\":\"NEW\",\"reason\":\"x\"}")
                .andExpect(jsonPath("$.code").value("no-prior-employment"));

        // an ended employment marked not eligible shows on the history
        ADMIN.update("update hr.employment set is_rehire_eligible = false where id = ?", old);
        mvc.perform(get("/api/v1/people/persons/" + w.emp().personId() + "/employment-history").with(as(w.hr())))
                .andExpect(jsonPath("$.rehireEligible").value(false));
    }
}
