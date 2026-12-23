package vn.yourhrm.people;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestPositionDirectory;

/**
 * Dev1 ppl-p2, BR-PPL-038: who holds which position on a date, vacancy / filled / over budget against Core's budget
 * (fake directory until Core P2 is integrated), concurrent lines holding a seat with their FTE, and position control
 * (STRICT blocks a full seat, SOFT warns).
 */
class PositionIncumbencyIT extends AssignmentTestSupport {

    String occupancy(UUID orgUnit) {
        return "/api/v1/people/positions/occupancy?orgUnitId=" + orgUnit;
    }

    @Test
    void incumbentsAndVacanciesFollowTheAssignmentsAndTheBudget() throws Exception {
        World w = world("pos-occupancy");
        UUID full = UUID.randomUUID();
        UUID vacant = UUID.randomUUID();
        TestPositionDirectory.define(w.tenant(), full, "KT01", w.le(), w.unit2().id(), BigDecimal.ONE, "ACTIVE",
                "STRICT");
        TestPositionDirectory.define(w.tenant(), vacant, "KT02", w.le(), w.unit2().id(), new BigDecimal("2"),
                "ACTIVE", "SOFT");
        LocalDate d = TODAY.minusDays(3);
        // the employee moves into the KT01 seat (no approval: MANAGER_CHANGE is applied directly)
        postJson(w.hr(), "/api/v1/people/employments/" + w.emp().employmentId() + "/assignments/changes", """
                {"reasonCode":"MANAGER_CHANGE","effectiveDate":"%s","attributes":{"orgUnitId":"%s","positionId":"%s"}}"""
                .formatted(d, w.unit2().id(), full)).andExpect(jsonPath("$.status").value("APPLIED"));

        mvc.perform(get(occupancy(w.unit2().id())).with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[?(@.code=='KT01')].state").value("FILLED"))
                .andExpect(jsonPath("$[?(@.code=='KT01')].holders[0].employmentId")
                        .value(w.emp().employmentId().toString()))
                .andExpect(jsonPath("$[?(@.code=='KT02')].state").value("VACANT"))
                .andExpect(jsonPath("$[?(@.code=='KT02')].vacantFte").value(2));
        // before the move the seat was vacant
        mvc.perform(get(occupancy(w.unit2().id())).param("asOf", d.minusDays(1).toString()).with(as(w.hr())))
                .andExpect(jsonPath("$[?(@.code=='KT01')].state").value("VACANT"));

        // STRICT: the manager cannot take the full seat
        postJson(w.hr(), "/api/v1/people/employments/" + w.manager().employmentId() + "/assignments/changes", """
                {"reasonCode":"MANAGER_CHANGE","effectiveDate":"%s","attributes":{"orgUnitId":"%s","positionId":"%s"}}"""
                .formatted(TODAY, w.unit2().id(), full))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("position-full"));
        // SOFT: a concurrent 0.5 line in KT02 plus a full holder over budget is only a warning
        Employee third = PPL.employee(w.tenant(), w.le(), w.unit(), "Lê", "Ba", HIRE);
        postJson(w.hr(), "/api/v1/people/employments/" + third.employmentId() + "/assignments/changes", """
                {"reasonCode":"MANAGER_CHANGE","effectiveDate":"%s","attributes":{"orgUnitId":"%s","positionId":"%s"}}"""
                .formatted(d, w.unit2().id(), vacant)).andExpect(jsonPath("$.status").value("APPLIED"));
        postJson(w.hr(), "/api/v1/people/employments/" + w.manager().employmentId() + "/assignments/changes", """
                {"reasonCode":"MANAGER_CHANGE","effectiveDate":"%s","attributes":{"orgUnitId":"%s","positionId":"%s"}}"""
                .formatted(d, w.unit2().id(), vacant)).andExpect(jsonPath("$.status").value("APPLIED"));
        var r = postJson(w.hr(), "/api/v1/people/employments/" + w.emp().employmentId() + "/assignments/concurrent", """
                {"effectiveDate":"%s","attributes":{"orgUnitId":"%s","positionId":"%s","fte":0.5}}"""
                .formatted(TODAY, w.unit2().id(), vacant))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warnings[?(@.code=='position-full')]").exists());
        decide(w.approver(), UUID.fromString(read(r, "$.requestId")), "APPROVE");
        mvc.perform(get("/api/v1/people/positions/" + vacant + "/holders").with(as(w.hr())))
                .andExpect(jsonPath("$.state").value("OVER_BUDGET"))
                .andExpect(jsonPath("$.filledFte").value(2.5))
                .andExpect(jsonPath("$.headcount").value(3));

        // a user scoped to another org unit sees the counts, not the holders
        TestUser other = PPL.userWith(w.tenant(), "ORG_UNIT", List.of(w.unit().id()),
                PeoplePermissions.POSITION_INCUMBENCY_VIEW);
        mvc.perform(get("/api/v1/people/positions/" + full + "/holders").with(as(other)))
                .andExpect(jsonPath("$.headcount").value(1))
                .andExpect(jsonPath("$.holders", hasSize(0)));
        // without the permission: 403
        TestUser none = PPL.userWith(w.tenant(), "TENANT", List.of(), PeoplePermissions.EMPLOYEE_VIEW);
        mvc.perform(get(occupancy(w.unit2().id())).with(as(none))).andExpect(status().isForbidden());
    }
}
