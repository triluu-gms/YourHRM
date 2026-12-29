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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.people.api.AssignmentJobs;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Dev1 ppl-p2: concurrent positions (kiêm nhiệm, BR-PPL-033) and secondments (biệt phái, BR-PPL-034) as separate
 * assignment lines next to the PRIMARY one: approval, decision, own manager / FTE / allowance, host and paying legal
 * entity, SecondmentChanged STARTED / ENDED / CANCELLED, end of a line, and the allowance behind the compensation
 * permission.
 */
class AssignmentLinesIT extends AssignmentTestSupport {

    @Autowired
    AssignmentJobs jobs;

    String base(UUID employment) {
        return "/api/v1/people/employments/" + employment;
    }

    @Test
    void aConcurrentPositionIsASecondLineWithItsOwnManagerFteAndAllowance() throws Exception {
        World w = world("asg-concurrent");
        LocalDate d = TODAY.minusDays(5);
        var r = postJson(w.hr(), base(w.emp().employmentId()) + "/assignments/concurrent", """
                {"effectiveDate":"%s","attributes":{"orgUnitId":"%s","managerEmploymentId":"%s","fte":0.3},
                 "allowanceComponentCode":"PC_KIEM_NHIEM","allowanceAmount":2000000,"signatoryName":"Giám đốc"}"""
                .formatted(d, w.unit2().id(), w.manager().employmentId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        UUID request = UUID.fromString(read(r, "$.requestId"));
        decide(w.approver(), request, "APPROVE");
        assertThat(callbackStatus(request)).isEqualTo("ACKED");

        // two lines on d: the PRIMARY one unchanged, the concurrent one in unit2
        mvc.perform(get(base(w.emp().employmentId()) + "/assignments").with(as(w.hr())).param("asOf", d.toString()))
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[?(@.assignmentType=='PRIMARY')].orgUnitId").value(w.unit().id().toString()))
                .andExpect(jsonPath("$[?(@.assignmentType=='CONCURRENT')].orgUnitId").value(w.unit2().id().toString()))
                .andExpect(jsonPath("$[?(@.assignmentType=='CONCURRENT')].fte").value(0.3))
                .andExpect(jsonPath("$[?(@.assignmentType=='CONCURRENT')].decisionNo").exists());
        mvc.perform(get(base(w.emp().employmentId()) + "/assignment-lines").with(as(w.hr())))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].assignmentType").value("CONCURRENT"))
                .andExpect(jsonPath("$[0].allowanceAmount").value(2000000))
                .andExpect(jsonPath("$[0].allowanceVisible").value(true));
        assertThat(ADMIN.queryForObject("select decision_type_code from hr.decision where employment_id = ?",
                String.class, w.emp().employmentId())).isEqualTo("CONCURRENT_POSITION");
        List<String> changed = events(w.tenant(), "people.AssignmentChanged");
        assertThat(changed).hasSize(1);
        assertThat((String) JsonPath.read(changed.getFirst(), "$.assignmentType")).isEqualTo("CONCURRENT");
        assertThat((String) JsonPath.read(changed.getFirst(), "$.changeKind")).isEqualTo("CHANGE");
        assertThat(changed.getFirst()).doesNotContain("2000000");

        // the concurrent manager sees the employee as a direct report (own reporting line per position)
        assertThat(ADMIN.queryForList("""
                select employment_id from hr.assignment where manager_employment_id = ? and superseded_at is null""",
                UUID.class, w.manager().employmentId())).contains(w.emp().employmentId());

        // without the compensation permission the allowance is hidden
        TestUser viewer = PPL.userWith(w.tenant(), "TENANT", List.of(), PeoplePermissions.EMPLOYEE_VIEW);
        mvc.perform(get(base(w.emp().employmentId()) + "/assignment-lines").with(as(viewer)))
                .andExpect(jsonPath("$[0].allowanceAmount").doesNotExist())
                .andExpect(jsonPath("$[0].allowanceVisible").value(false));

        UUID key = UUID.fromString(JsonPath.read(body(mvc.perform(get(base(w.emp().employmentId())
                + "/assignment-lines").with(as(w.hr())))), "$[0].assignmentKey"));
        mvc.perform(put(base(w.emp().employmentId()) + "/assignment-lines/" + key + "/allowance").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"componentCode\":\"PC_KN\",\"amount\":2500000}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowanceAmount").value(2500000));

        // ending the line closes it on the last day
        postJson(w.hr(), base(w.emp().employmentId()) + "/assignment-lines/" + key + "/end",
                "{\"lastDay\":\"%s\",\"reason\":\"Hết nhu cầu kiêm nhiệm\"}".formatted(TODAY.minusDays(1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.validTo").value(TODAY.toString()));
        mvc.perform(get(base(w.emp().employmentId()) + "/assignments").with(as(w.hr())).param("asOf", TODAY.toString()))
                .andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    void theConcurrentPositionCannotBeThePrimaryOne() throws Exception {
        World w = world("asg-concurrent-same");
        // CORE-P2-39/44: a real Core position (an unknown id is an integrity error of Core's checkAssignment)
        UUID job = vn.yourhrm.shared.common.id.Ids.newId();
        ADMIN.update("insert into core.job_title (tenant_id, id, code, name_vi) values (?, ?, 'NV', 'Nhân viên')",
                w.tenant(), job);
        UUID position = UUID.fromString(read(postJson(FIX.owner(w.tenant()), "/api/v1/core/positions", """
                {"code":"P-01","validFrom":"%s","attributes":{"jobTitleId":"%s","orgUnitId":"%s","fteBudget":2,
                 "status":"ACTIVE"}}""".formatted(TestFixtures.EPOCH, job, w.unit().id()))
                .andExpect(status().isCreated()), "$.id"));
        UUID primary = ADMIN.queryForObject("""
                select id from hr.assignment where employment_id = ? and superseded_at is null""", UUID.class,
                w.emp().employmentId());
        postJson(w.hr(), base(w.emp().employmentId()) + "/assignments/" + primary + "/corrections", """
                {"reason":"Bổ sung vị trí","attributes":{"orgUnitId":"%s","positionId":"%s"}}"""
                .formatted(w.unit().id(), position)).andExpect(status().isOk());
        postJson(w.hr(), base(w.emp().employmentId()) + "/assignments/concurrent", """
                {"effectiveDate":"%s","attributes":{"orgUnitId":"%s","positionId":"%s"}}"""
                .formatted(TODAY, w.unit2().id(), position))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("concurrent-same-position"));
    }

    @Test
    void aSecondmentRunsInTheHostLegalEntityAndKeepsTheHomeEmployment() throws Exception {
        World w = world("asg-secondment");
        UUID host = FIX.legalEntity(w.tenant(), "HOST");
        OrgUnit hostUnit = FIX.orgUnit(w.tenant(), "H1", null, host, null, TestFixtures.EPOCH, null);
        LocalDate start = TODAY.minusDays(20);
        LocalDate end = TODAY.minusDays(2);
        // the host must differ from the employer
        postJson(w.hr(), base(w.emp().employmentId()) + "/assignments/secondments", """
                {"effectiveDate":"%s","endDate":"%s","hostLegalEntityId":"%s","attributes":{"orgUnitId":"%s"}}"""
                .formatted(start, end, w.le(), w.unit2().id()))
                .andExpect(jsonPath("$.code").value("host-legal-entity-required"));
        var r = postJson(w.hr(), base(w.emp().employmentId()) + "/assignments/secondments", """
                {"effectiveDate":"%s","endDate":"%s","hostLegalEntityId":"%s","payingLegalEntityId":"%s",
                 "costRecharge":true,"attributes":{"orgUnitId":"%s"},"signatoryName":"Giám đốc"}"""
                .formatted(start, end, host, w.le(), hostUnit.id()))
                .andExpect(status().isOk());
        UUID request = UUID.fromString(read(r, "$.requestId"));
        decide(w.approver(), request, "APPROVE");
        assertThat(callbackStatus(request)).isEqualTo("ACKED");

        mvc.perform(get(base(w.emp().employmentId()) + "/assignments").with(as(w.hr()))
                        .param("asOf", start.plusDays(1).toString()))
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[?(@.assignmentType=='SECONDMENT')].legalEntityId").value(host.toString()))
                .andExpect(jsonPath("$[?(@.assignmentType=='SECONDMENT')].payingLegalEntityId").value(w.le().toString()))
                .andExpect(jsonPath("$[?(@.assignmentType=='PRIMARY')].legalEntityId").value(w.le().toString()));
        assertThat(ADMIN.queryForObject("select status from hr.employment where id = ?", String.class,
                w.emp().employmentId())).isEqualTo("ACTIVE");
        List<String> sec = events(w.tenant(), "people.SecondmentChanged");
        // approved after its end: STARTED and ENDED at once
        assertThat(sec).hasSize(2);
        assertThat((String) JsonPath.read(sec.get(0), "$.status")).isEqualTo("STARTED");
        assertThat((String) JsonPath.read(sec.get(0), "$.hostLegalEntityId")).isEqualTo(host.toString());
        assertThat((Boolean) JsonPath.read(sec.get(0), "$.costRecharge")).isTrue();
        assertThat((String) JsonPath.read(sec.get(0), "$.endDate")).isEqualTo(end.toString());
        assertThat((String) JsonPath.read(sec.get(1), "$.status")).isEqualTo("ENDED");
        assertThat((String) JsonPath.read(sec.get(1), "$.effectiveDate")).isEqualTo(end.plusDays(1).toString());
        assertThat(as(w.hr(), () -> jobs.publishDueChanges(TODAY))).isNotNull();
        assertThat(events(w.tenant(), "people.SecondmentChanged")).hasSize(2);   // the job does not repeat it

        // a second, overlapping secondment is refused
        postJson(w.hr(), base(w.emp().employmentId()) + "/assignments/secondments", """
                {"effectiveDate":"%s","endDate":"%s","hostLegalEntityId":"%s","attributes":{"orgUnitId":"%s"}}"""
                .formatted(end.minusDays(3), TODAY.plusDays(30), host, hostUnit.id()))
                .andExpect(jsonPath("$.code").value("secondment-overlap"));
    }

    @Test
    void aFutureSecondmentStartsAndEndsWithTheDailyJobAndCanBeCancelled() throws Exception {
        World w = world("asg-secondment-future");
        UUID host = FIX.legalEntity(w.tenant(), "HOST");
        OrgUnit hostUnit = FIX.orgUnit(w.tenant(), "H1", null, host, null, TestFixtures.EPOCH, null);
        LocalDate start = TODAY.plusDays(5);
        LocalDate end = TODAY.plusDays(15);
        UUID request = UUID.fromString(read(postJson(w.hr(), base(w.emp().employmentId())
                + "/assignments/secondments", """
                {"effectiveDate":"%s","endDate":"%s","hostLegalEntityId":"%s","payingLegalEntityId":"%s",
                 "attributes":{"orgUnitId":"%s"}}""".formatted(start, end, host, host, hostUnit.id())), "$.requestId"));
        decide(w.approver(), request, "APPROVE");
        assertThat(events(w.tenant(), "people.SecondmentChanged")).isEmpty();
        as(w.hr(), () -> jobs.publishDueChanges(start));
        assertThat(events(w.tenant(), "people.SecondmentChanged")).hasSize(1);
        as(w.hr(), () -> jobs.publishDueChanges(end.plusDays(1)));
        List<String> sec = events(w.tenant(), "people.SecondmentChanged");
        assertThat(sec).hasSize(2);
        assertThat((String) JsonPath.read(sec.get(1), "$.status")).isEqualTo("ENDED");
        assertThat((String) JsonPath.read(sec.get(1), "$.payingLegalEntityId")).isEqualTo(host.toString());

        // another one, cancelled before it starts
        LocalDate s2 = TODAY.plusDays(40);
        UUID request2 = UUID.fromString(read(postJson(w.hr(), base(w.emp().employmentId())
                + "/assignments/secondments", """
                {"effectiveDate":"%s","endDate":"%s","hostLegalEntityId":"%s","attributes":{"orgUnitId":"%s"}}"""
                .formatted(s2, s2.plusDays(10), host, hostUnit.id())), "$.requestId"));
        decide(w.approver(), request2, "APPROVE");
        UUID version = ADMIN.queryForObject("""
                select id from hr.assignment where employment_id = ? and assignment_type = 'SECONDMENT'
                   and valid_from = ? and superseded_at is null""", UUID.class, w.emp().employmentId(), s2);
        postJson(w.hr(), base(w.emp().employmentId()) + "/assignments/" + version + "/cancellation",
                "{\"reason\":\"Không biệt phái nữa\"}").andExpect(status().isOk());
        assertThat((String) JsonPath.read(events(w.tenant(), "people.SecondmentChanged").getLast(), "$.status"))
                .isEqualTo("CANCELLED");
    }
}
