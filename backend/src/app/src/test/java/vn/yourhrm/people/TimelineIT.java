package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Dev1 ppl-p2, BR-PPL-006: the employee timeline is built from People's events (effective date, entry date, actor,
 * source decision), filtered by category, hides salary entries without the compensation permission, never shows
 * amounts, and its entries cannot be changed.
 */
class TimelineIT extends AssignmentTestSupport {

    void outbox(World w, String type, String payload) {
        ADMIN.update("""
                insert into hr.outbox_event (tenant_id, id, legal_entity_id, aggregate_type, aggregate_id, event_type,
                       schema_version, effective_date, is_retro, person_id, employment_id, payload, headers)
                values (?, ?, ?, 'employment', ?, ?, 1, ?, false, ?, ?, cast(? as jsonb), '{}')""",
                w.tenant(), UUID.randomUUID(), w.le(), w.emp().employmentId(), type, TODAY.minusDays(1),
                w.emp().personId(), w.emp().employmentId(), payload);
    }

    @Test
    void changesAppearOnTheTimelineWithTheirDecisionAndSalaryNeedsCompensation() throws Exception {
        World w = world("timeline");
        String emp = "/api/v1/people/employments/" + w.emp().employmentId() + "/timeline";
        var r = postJson(w.hr(), "/api/v1/people/employments/" + w.emp().employmentId() + "/assignments/changes", """
                {"reasonCode":"TRANSFER","effectiveDate":"%s","attributes":{"orgUnitId":"%s"},"signatoryName":"GĐ"}"""
                .formatted(TODAY.minusDays(3), w.unit2().id())).andExpect(status().isOk());
        decide(w.approver(), UUID.fromString(read(r, "$.requestId")), "APPROVE");
        outbox(w, "people.SalaryChanged", "{\"baseAmount\":15000000,\"payBasis\":\"GROSS\",\"decisionId\":null}");
        outbox(w, "people.PersonalDataChanged", "{\"fields\":[\"address\"]}");

        mvc.perform(get(emp).with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(3)))
                .andExpect(jsonPath("$[?(@.category=='ASSIGNMENT')].sourceDocumentKind").value("DECISION"))
                .andExpect(jsonPath("$[?(@.category=='ASSIGNMENT')].sourceDocumentId").exists())
                .andExpect(jsonPath("$[?(@.category=='ASSIGNMENT')].effectiveDate")
                        .value(TODAY.minusDays(3).toString()))
                .andExpect(jsonPath("$[?(@.category=='SALARY')].summary.payBasis").value("GROSS"))
                .andExpect(jsonPath("$[?(@.category=='SALARY')].summary.baseAmount").isEmpty());
        mvc.perform(get(emp).with(as(w.hr())).param("category", "ASSIGNMENT"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].eventType").value("people.AssignmentChanged"))
                .andExpect(jsonPath("$[0].actorUserId").exists());
        mvc.perform(get("/api/v1/people/persons/" + w.emp().personId() + "/timeline").with(as(w.hr())))
                .andExpect(jsonPath("$", hasSize(3)));
        mvc.perform(get(emp).with(as(w.hr())).param("category", "NOPE")).andExpect(status().isUnprocessableContent());

        // without hr.compensation.view the salary entry is not listed
        TestUser viewer = PPL.userWith(w.tenant(), "TENANT", List.of(), PeoplePermissions.TIMELINE_VIEW);
        mvc.perform(get(emp).with(as(viewer)))
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[?(@.category=='SALARY')]").isEmpty());
        // without the timeline permission: forbidden
        TestUser other = PPL.userWith(w.tenant(), "TENANT", List.of(), PeoplePermissions.EMPLOYEE_VIEW);
        mvc.perform(get(emp).with(as(other))).andExpect(status().isForbidden());

        // append-only
        assertThatThrownBy(() -> ADMIN.update("update hr.timeline_entry set category = 'HIRE' where tenant_id = ?",
                w.tenant())).hasMessageContaining("append");
    }
}
