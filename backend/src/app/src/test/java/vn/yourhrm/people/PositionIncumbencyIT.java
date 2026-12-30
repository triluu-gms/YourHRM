package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.core.api.OrgUnitMembers;
import vn.yourhrm.core.api.PositionHolders;
import vn.yourhrm.core.api.Positions;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Dev1 ppl-p2, BR-PPL-038: who holds which position on a date, vacancy / filled / over budget against Core's real
 * positions ({@code core.api.Positions}, budget and {@code core.position_control}), concurrent lines holding a seat
 * with their FTE, position control (STRICT blocks a full seat, SOFT warns), and People answering Core's
 * {@code PositionHolders} / {@code OrgUnitMembers} SPIs (Core's occupancy and position control count People's holders).
 */
class PositionIncumbencyIT extends AssignmentTestSupport {

    @Autowired
    PositionHolders positionHolders;

    @Autowired
    OrgUnitMembers orgUnitMembers;

    @Autowired
    Positions positions;

    UUID corePosition(TestUser owner, UUID jobTitle, String code, UUID unit, String fte) throws Exception {
        return UUID.fromString(read(postJson(owner, "/api/v1/core/positions", """
                {"code":"%s","validFrom":"%s","attributes":{"jobTitleId":"%s","orgUnitId":"%s","fteBudget":%s,
                 "status":"ACTIVE"}}""".formatted(code, HIRE, jobTitle, unit, fte)).andExpect(status().isCreated()),
                "$.id"));
    }

    void positionControl(TestUser owner, UUID le, String mode) throws Exception {
        mvc.perform(put("/api/v1/core/settings/core.position_control").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"level\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + le + "\",\"value\":\"" + mode + "\"}"))
                .andExpect(status().isOk());
    }

    String occupancy(UUID orgUnit) {
        return "/api/v1/people/positions/occupancy?orgUnitId=" + orgUnit;
    }

    @Test
    void incumbentsAndVacanciesFollowTheAssignmentsAndTheBudget() throws Exception {
        World w = world("pos-occupancy");
        TestUser owner = FIX.owner(w.tenant());
        UUID job = Ids.newId();
        ADMIN.update("insert into core.job_title (tenant_id, id, code, name_vi) values (?, ?, 'KT', 'Kế toán')",
                w.tenant(), job);
        UUID full = corePosition(owner, job, "KT01", w.unit2().id(), "1");
        UUID vacant = corePosition(owner, job, "KT02", w.unit2().id(), "2");
        positionControl(owner, w.le(), "STRICT");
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
                .andExpect(jsonPath("$[?(@.code=='KT02')].vacantFte").value(2.0));
        // before the move the seat was vacant
        mvc.perform(get(occupancy(w.unit2().id())).param("asOf", d.minusDays(1).toString()).with(as(w.hr())))
                .andExpect(jsonPath("$[?(@.code=='KT01')].state").value("VACANT"));

        // STRICT: the manager cannot take the full seat
        postJson(w.hr(), "/api/v1/people/employments/" + w.manager().employmentId() + "/assignments/changes", """
                {"reasonCode":"MANAGER_CHANGE","effectiveDate":"%s","attributes":{"orgUnitId":"%s","positionId":"%s"}}"""
                .formatted(TODAY, w.unit2().id(), full))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("position-full"));

        // Core reads People's holders (SPI) for its own occupancy and position control
        Map<UUID, List<PositionHolders.Holder>> held = as(w.hr(), () -> positionHolders.holders(List.of(full, vacant),
                TODAY));
        assertThat(held.get(full)).extracting(PositionHolders.Holder::employmentId)
                .containsExactly(w.emp().employmentId());
        assertThat(held.get(vacant)).isNull();
        assertThat(as(w.hr(), () -> positions.checkAssignment(w.le(), full, BigDecimal.ONE, TODAY,
                w.manager().employmentId())).decision()).isEqualTo("BLOCK");
        mvc.perform(get("/api/v1/core/positions/" + full + "/holders").with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].employmentId").value(w.emp().employmentId().toString()));
        assertThat(as(w.hr(), () -> orgUnitMembers.activeIn(w.unit2().id(), TODAY)))
                .extracting(OrgUnitMembers.Member::employmentId).containsExactly(w.emp().employmentId());
        assertThat(as(w.hr(), () -> orgUnitMembers.activeIn(w.unit().id(), TODAY)))
                .extracting(OrgUnitMembers.Member::employmentId).containsExactly(w.manager().employmentId());

        // SOFT: a concurrent 0.5 line in KT02 plus a full holder over budget is only a warning
        positionControl(owner, w.le(), "SOFT");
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
