package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Dev1 ppl-p2, BR-PPL-121 / 122: a line manager sees their team (direct / all reports, org chart), initiates a
 * transfer of a report that goes through the normal approval, and delegates their approvals (Core workflow delegation, {@code core.approval_delegation}).
 */
class MssIT extends AssignmentTestSupport {

    static final String MSS = "/api/v1/people/mss";

    @Test
    void aManagerSeesTheTeamInitiatesAChangeAndDelegatesApprovals() throws Exception {
        World w = world("mss");
        Employee grandchild = PPL.employee(w.tenant(), w.le(), w.unit(), w.emp(), "Võ", "Cháu", HIRE);
        Employee stranger = PPL.employee(w.tenant(), w.le(), w.unit(), "Đỗ", "Lạ", HIRE);
        TestUser boss = PPL.userWith(w.tenant(), "SELF", List.of(), PeoplePermissions.ESS_VIEW,
                PeoplePermissions.MSS_TEAM_VIEW, PeoplePermissions.MSS_CHANGE_INITIATE,
                PeoplePermissions.MSS_DELEGATION_MANAGE);
        PPL.link(boss, w.manager());

        mvc.perform(get(MSS + "/team").with(as(boss)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members", hasSize(1)))
                .andExpect(jsonPath("$.members[0].employmentId").value(w.emp().employmentId().toString()))
                .andExpect(jsonPath("$.members[0].direct").value(true));
        mvc.perform(get(MSS + "/team").with(as(boss)).param("all", "true"))
                .andExpect(jsonPath("$.members", hasSize(2)))
                .andExpect(jsonPath("$.members[?(@.employmentId=='%s')].managerEmploymentId"
                        .formatted(grandchild.employmentId())).value(w.emp().employmentId().toString()));

        // a transfer of a report goes through approval
        var r = postJson(boss, MSS + "/team/" + w.emp().employmentId() + "/changes", """
                {"reasonCode":"TRANSFER","effectiveDate":"%s","orgUnitId":"%s","comment":"Cần người ở U2"}"""
                .formatted(TODAY, w.unit2().id()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        decide(w.approver(), UUID.fromString(read(r, "$.requestId")), "APPROVE");
        assertThat(ADMIN.queryForObject("""
                select org_unit_id from hr.assignment where employment_id = ? and assignment_type = 'PRIMARY'
                   and superseded_at is null and valid_during @> ?::date""", UUID.class, w.emp().employmentId(),
                TODAY)).isEqualTo(w.unit2().id());
        // the manager is kept (no position change)
        assertThat(ADMIN.queryForObject("""
                select manager_employment_id from hr.assignment where employment_id = ? and superseded_at is null
                   and valid_during @> ?::date""", UUID.class, w.emp().employmentId(), TODAY))
                .isEqualTo(w.manager().employmentId());

        postJson(boss, MSS + "/team/" + stranger.employmentId() + "/changes", """
                {"reasonCode":"TRANSFER","effectiveDate":"%s","orgUnitId":"%s"}""".formatted(TODAY, w.unit2().id()))
                .andExpect(status().isNotFound());
        postJson(boss, MSS + "/team/" + w.emp().employmentId() + "/changes", """
                {"reasonCode":"SECONDMENT","effectiveDate":"%s"}""".formatted(TODAY))
                .andExpect(jsonPath("$.code").value("reason-not-for-managers"));

        // delegation of my approvals while away
        postJson(boss, MSS + "/delegations", """
                {"delegateUserId":"%s","validFrom":"%s","validTo":"%s","reason":"Nghỉ phép"}"""
                .formatted(w.hr().userId(), TODAY.minusDays(1), TODAY.plusDays(5)))
                .andExpect(jsonPath("$.code").value("invalid-delegation-period"));
        String id = read(postJson(boss, MSS + "/delegations", """
                {"delegateUserId":"%s","processTypeCodes":["hr.JOB_CHANGE"],"validFrom":"%s","validTo":"%s",
                 "reason":"Nghỉ phép"}""".formatted(w.hr().userId(), TODAY.plusDays(1), TODAY.plusDays(5)))
                .andExpect(status().isCreated()), "$.id");
        mvc.perform(get(MSS + "/delegations").with(as(boss)))
                .andExpect(jsonPath("$.available").value(true))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].status").value("SCHEDULED"));
        // stored by Core's workflow delegation (BR-CORE-055)
        assertThat(ADMIN.queryForObject("""
                select delegator_user_id::text || '>' || delegate_user_id::text || ':' || status
                  from core.approval_delegation where id = ?::uuid""", String.class, id))
                .isEqualTo(boss.userId() + ">" + w.hr().userId() + ":ACTIVE");
        // Core's rules apply: no second delegation over the same period and process type
        postJson(boss, MSS + "/delegations", """
                {"delegateUserId":"%s","processTypeCodes":["hr.JOB_CHANGE"],"validFrom":"%s","validTo":"%s",
                 "reason":"Nghỉ phép"}""".formatted(w.hr().userId(), TODAY.plusDays(2), TODAY.plusDays(3)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("delegation-overlap"));
        postJson(boss, MSS + "/delegations/" + id + "/revoke", "{}").andExpect(status().isNoContent());
        mvc.perform(get(MSS + "/delegations").with(as(boss)))
                .andExpect(jsonPath("$.items[0].status").value("REVOKED"));

        // without MSS permission
        TestUser plain = PPL.userWith(w.tenant(), "SELF", List.of(), PeoplePermissions.ESS_VIEW);
        mvc.perform(get(MSS + "/team").with(as(plain))).andExpect(status().isForbidden());
    }
}
