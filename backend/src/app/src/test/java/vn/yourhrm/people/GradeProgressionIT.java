package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Dev1 ppl-p2, BR-PPL-042: periodic grade step. Eligibility from the start of the current grade plus the rule's
 * interval and the extensions; the due list; the proposal as a mass change that moves the employee to the next grade
 * with a GRADE_STEP decision.
 */
class GradeProgressionIT extends AssignmentTestSupport {

    @Test
    void anEmployeeBecomesDueAfterTheIntervalPlusExtensionsAndTheProposalMovesThemUp() throws Exception {
        World w = world("grade-step");
        UUID structure = Ids.newId();
        UUID g1 = Ids.newId();
        UUID g2 = Ids.newId();
        ADMIN.update("insert into core.grade_structure (tenant_id, id, code, name) values (?, ?, 'CV', 'Chuyên viên')",
                w.tenant(), structure);
        ADMIN.update("""
                insert into core.grade (tenant_id, id, grade_structure_id, code, name, rank_order) values
                  (?, ?, ?, 'B1', 'Bậc 1', 1), (?, ?, ?, 'B2', 'Bậc 2', 2)""",
                w.tenant(), g1, structure, w.tenant(), g2, structure);
        UUID primary = ADMIN.queryForObject("""
                select id from hr.assignment where employment_id = ? and superseded_at is null""", UUID.class,
                w.emp().employmentId());
        postJson(w.hr(), "/api/v1/people/employments/" + w.emp().employmentId() + "/assignments/" + primary
                + "/corrections", """
                {"reason":"Bổ sung bậc","attributes":{"orgUnitId":"%s","gradeId":"%s","managerEmploymentId":"%s"}}"""
                .formatted(w.unit().id(), g1, w.manager().employmentId())).andExpect(status().isOk());

        postJson(w.hr(), "/api/v1/people/grade-progression/rules", """
                {"gradeId":"%s","intervalMonths":12,"nextGradeId":"%s","validFrom":"2000-01-01"}"""
                .formatted(g1, g2)).andExpect(status().isCreated());
        postJson(w.hr(), "/api/v1/people/grade-progression/rules", """
                {"gradeId":"%s","intervalMonths":12,"validFrom":"2000-01-01"}""".formatted(g1))
                .andExpect(status().isConflict());

        LocalDate eligible = HIRE.plusMonths(12);
        String one = "/api/v1/people/employments/" + w.emp().employmentId() + "/grade-progression";
        mvc.perform(get(one).with(as(w.hr())))
                .andExpect(jsonPath("$.gradeId").value(g1.toString()))
                .andExpect(jsonPath("$.gradeStart").value(HIRE.toString()))
                .andExpect(jsonPath("$.eligibleOn").value(eligible.toString()))
                .andExpect(jsonPath("$.nextGradeId").value(g2.toString()))
                .andExpect(jsonPath("$.due").value(true));
        mvc.perform(get("/api/v1/people/grade-progression/due").with(as(w.hr())).param("withinDays", "0"))
                .andExpect(jsonPath("$", hasSize(1)));   // the manager has no grade

        // a 3-month extension moves the date; cancelling it restores it
        String ext = read(postJson(w.hr(), one + "/extensions", """
                {"months":3,"effectiveDate":"%s","reason":"Kỷ luật khiển trách"}""".formatted(HIRE.plusMonths(2)))
                .andExpect(status().isCreated()), "$.id");
        mvc.perform(get(one).with(as(w.hr())))
                .andExpect(jsonPath("$.extensionMonths").value(3))
                .andExpect(jsonPath("$.eligibleOn").value(eligible.plusMonths(3).toString()));
        mvc.perform(get("/api/v1/people/grade-progression/due").with(as(w.hr())).param("withinDays", "0"))
                .andExpect(jsonPath("$", hasSize(0)));
        postJson(w.hr(), "/api/v1/people/grade-progression/extensions/" + ext + "/cancel", "{}")
                .andExpect(status().isNoContent());

        // the proposal is a DRAFT mass change; approved, it moves the employee to B2 from the eligibility date
        UUID batch = UUID.fromString(read(postJson(w.hr(), "/api/v1/people/grade-progression/proposals",
                "{\"withinDays\":0}").andExpect(status().isCreated()), "$[0].id"));
        mvc.perform(get("/api/v1/people/mass-changes/" + batch + "/items").with(as(w.hr())))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].target.gradeId").value(g2.toString()))
                .andExpect(jsonPath("$[0].target.effectiveDate").value(eligible.toString()));
        postJson(w.hr(), "/api/v1/people/mass-changes/" + batch + "/submit", "{}").andExpect(status().isOk());
        decide(w.approver(), batch, "APPROVE");
        String status = null;
        for (int i = 0; i < 300 && (status == null || !status.startsWith("COMPLETED")); i++) {
            Thread.sleep(100);
            status = read(mvc.perform(get("/api/v1/people/mass-changes/" + batch).with(as(w.hr()))), "$.status");
        }
        assertThat(status).isEqualTo("COMPLETED");
        assertThat(ADMIN.queryForObject("""
                select grade_id from hr.assignment where employment_id = ? and assignment_type = 'PRIMARY'
                   and superseded_at is null and valid_during @> ?::date""", UUID.class, w.emp().employmentId(),
                eligible)).isEqualTo(g2);
        assertThat(ADMIN.queryForObject("select count(*) from hr.decision where employment_id = ? "
                + "and decision_type_code = 'GRADE_STEP'", Integer.class, w.emp().employmentId())).isEqualTo(1);
        mvc.perform(get(one).with(as(w.hr())))
                .andExpect(jsonPath("$.gradeId").value(g2.toString()))
                .andExpect(jsonPath("$.gradeStart").value(eligible.toString()))
                .andExpect(jsonPath("$.due").value(false));
    }
}
