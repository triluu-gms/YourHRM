package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Dev1 ppl-p2, BR-PPL-036 / NFR-PPL-004: mass change. One approval for the batch, then an asynchronous run that
 * applies each row in its own transaction with its own decision, keeps going past a failing row, reports progress and
 * the per-row error list, and lets HR re-run or skip the failed rows.
 */
class MassChangeIT extends AssignmentTestSupport {

    static final String BASE = "/api/v1/people/mass-changes";

    String awaitFinished(TestUser user, UUID batch) throws Exception {
        for (int i = 0; i < 300; i++) {
            String s = read(mvc.perform(get(BASE + "/" + batch).with(as(user))), "$.status");
            if (s.startsWith("COMPLETED")) {
                return s;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Mass change " + batch + " did not finish");
    }

    UUID primaryUnit(UUID employment, LocalDate on) {
        return ADMIN.queryForObject("""
                select org_unit_id from hr.assignment where employment_id = ? and assignment_type = 'PRIMARY'
                   and superseded_at is null and valid_during @> ?::date""", UUID.class, employment, on);
    }

    @Test
    void anApprovedBatchMovesEveryEmployeeAndKeepsGoingPastAFailingRow() throws Exception {
        World w = world("mass-change");
        LocalDate eff = TODAY.minusDays(3);
        Employee b = PPL.employee(w.tenant(), w.le(), w.unit(), w.manager(), "Lê", "Bình", HIRE);
        // hired after the effective date: no primary assignment on it, so its row fails
        Employee late = PPL.employee(w.tenant(), w.le(), w.unit(), w.manager(), "Phạm", "Muộn", TODAY.minusDays(1));

        var created = postJson(w.hr(), BASE, """
                {"title":"Chuyển phòng Q1","reasonCode":"TRANSFER","effectiveDate":"%s",
                 "template":{"orgUnitId":"%s"},"employmentIds":["%s","%s","%s"],"signatoryName":"Giám đốc"}"""
                .formatted(eff, w.unit2().id(), w.emp().employmentId(), b.employmentId(), late.employmentId()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.legalEntityId").value(w.le().toString()));
        UUID batch = UUID.fromString(read(created, "$.id"));

        postJson(w.hr(), BASE + "/" + batch + "/submit", "{}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        decide(w.approver(), batch, "APPROVE");
        assertThat(callbackStatus(batch)).isEqualTo("ACKED");

        assertThat(awaitFinished(w.hr(), batch)).isEqualTo("COMPLETED_WITH_ERRORS");
        mvc.perform(get(BASE + "/" + batch).with(as(w.hr())))
                .andExpect(jsonPath("$.applied").value(2))
                .andExpect(jsonPath("$.failed").value(1))
                .andExpect(jsonPath("$.pending").value(0))
                .andExpect(jsonPath("$.runCount").value(1));
        mvc.perform(get(BASE + "/" + batch + "/items").with(as(w.hr())).param("status", "FAILED"))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].employmentId").value(late.employmentId().toString()))
                .andExpect(jsonPath("$[0].errorCode").value("no-assignment-at-date"));
        mvc.perform(get(BASE + "/" + batch + "/items").with(as(w.hr())).param("status", "APPLIED"))
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].decisionNo").exists());

        // each moved employee: new primary version in unit2, its own TRANSFER decision, one AssignmentChanged
        assertThat(primaryUnit(w.emp().employmentId(), eff)).isEqualTo(w.unit2().id());
        assertThat(primaryUnit(b.employmentId(), eff)).isEqualTo(w.unit2().id());
        assertThat(primaryUnit(b.employmentId(), eff.minusDays(1))).isEqualTo(w.unit().id());
        assertThat(ADMIN.queryForObject("""
                select count(*) from hr.decision where tenant_id = ? and decision_type_code = 'TRANSFER'""",
                Integer.class, w.tenant())).isEqualTo(2);
        assertThat(events(w.tenant(), "people.AssignmentChanged")).hasSize(2);

        // the failed row is re-run (still failing), then skipped: the batch completes
        UUID failed = UUID.fromString(read(mvc.perform(get(BASE + "/" + batch + "/items").with(as(w.hr()))
                .param("status", "FAILED")), "$[0].id"));
        mvc.perform(put(BASE + "/" + batch + "/items/" + failed + "/target").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"locationId\":\"%s\"}".formatted(w.location())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.target.locationId").value(w.location().toString()));
        postJson(w.hr(), BASE + "/" + batch + "/rerun", "{}").andExpect(status().isOk());
        assertThat(awaitFinished(w.hr(), batch)).isEqualTo("COMPLETED_WITH_ERRORS");
        mvc.perform(get(BASE + "/" + batch + "/items").with(as(w.hr())).param("status", "FAILED"))
                .andExpect(jsonPath("$[0].attempts").value(2));
        assertThat(events(w.tenant(), "people.AssignmentChanged")).hasSize(2);
        postJson(w.hr(), BASE + "/" + batch + "/items/" + failed + "/skip", "{}")
                .andExpect(jsonPath("$.status").value("SKIPPED"));
        mvc.perform(get(BASE + "/" + batch).with(as(w.hr())))
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.skipped").value(1));
    }

    @Test
    void aRejectedBatchChangesNothingAndTheBatchIsValidatedUpFront() throws Exception {
        World w = world("mass-change-reject");
        // only primary-assignment reasons, known template attributes, employees in scope
        postJson(w.hr(), BASE, """
                {"title":"x","reasonCode":"SECONDMENT","effectiveDate":"%s","employmentIds":["%s"]}"""
                .formatted(TODAY, w.emp().employmentId()))
                .andExpect(jsonPath("$.code").value("mass-change-reason"));
        postJson(w.hr(), BASE, """
                {"title":"x","reasonCode":"TRANSFER","effectiveDate":"%s","template":{"salary":"%s"},
                 "employmentIds":["%s"]}""".formatted(TODAY, UUID.randomUUID(), w.emp().employmentId()))
                .andExpect(jsonPath("$.code").value("invalid-template"));
        postJson(w.hr(), BASE, """
                {"title":"x","reasonCode":"TRANSFER","effectiveDate":"%s","employmentIds":["%s"]}"""
                .formatted(TODAY, UUID.randomUUID()))
                .andExpect(jsonPath("$.code").value("employees-out-of-scope"));

        // selection by org unit picks the live employees of the unit (manager + employee)
        UUID batch = UUID.fromString(read(postJson(w.hr(), BASE, """
                {"title":"Đổi nơi làm việc","reasonCode":"LOCATION_CHANGE","effectiveDate":"%s",
                 "template":{"locationId":"%s"},"orgUnitIds":["%s"]}"""
                .formatted(TODAY, w.location(), w.unit().id())).andExpect(status().isCreated()), "$.id"));
        mvc.perform(get(BASE + "/" + batch + "/items").with(as(w.hr()))).andExpect(jsonPath("$", hasSize(2)));
        postJson(w.hr(), BASE + "/" + batch + "/submit", "{}").andExpect(status().isOk());
        decide(w.approver(), batch, "REJECT");
        mvc.perform(get(BASE + "/" + batch).with(as(w.hr())))
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.applied").value(0));
        assertThat(events(w.tenant(), "people.AssignmentChanged")).isEmpty();

        // without the mass-change permission
        TestUser viewer = PPL.userWith(w.tenant(), "TENANT", List.of(), PeoplePermissions.EMPLOYEE_VIEW);
        mvc.perform(get(BASE).with(as(viewer))).andExpect(status().isForbidden());
    }
}
