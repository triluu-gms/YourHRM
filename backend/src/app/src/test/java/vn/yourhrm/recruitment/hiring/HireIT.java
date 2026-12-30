package vn.yourhrm.recruitment.hiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.people.api.EmploymentEvents.HireCancelled;
import vn.yourhrm.recruitment.api.HireHandoffs;
import vn.yourhrm.recruitment.api.HireHandoffs.HandoffPackage;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Hire hand-off (BR-REC-050..054, NFR-REC-005, D7): CandidateHired without P3 or salary, idempotent by hire_id,
 * guards, People's answers by contract (simulated {@code people.HireHandoffProcessed}) and by People's real
 * {@code HireCancelled} event, re-send, withdraw and the pull package.
 */
class HireIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";
    final HiringFixtures rec = new HiringFixtures(ADMIN, FIX);

    @Autowired
    List<BusConsumer> consumers;
    @Autowired
    ApplicationEventPublisher events;
    @Autowired
    HireHandoffs handoffs;

    HiringFixtures.World world(String slug) {
        return rec.world(slug, RecruitmentPermissions.HIRE_VIEW, RecruitmentPermissions.HIRE_EXECUTE,
                RecruitmentPermissions.HIRE_OVERRIDE, RecruitmentPermissions.HIRE_HANDOFF_PULL,
                RecruitmentPermissions.PREBOARDING_VIEW, RecruitmentPermissions.PREBOARDING_VERIFY);
    }

    void ready(HiringFixtures.World w, UUID application) {
        ADMIN.update("""
                update rec.application set status = 'READY_TO_HIRE', preboarding_status = 'READY'
                 where tenant_id = ? and id = ?""", w.tenant(), application);
    }

    @Test
    void hireWritesAMinimalCandidateHiredOnceAndPeoplesAnswerFillsTheVacancy() throws Exception {
        HiringFixtures.World w = world("rec-hire-ok");
        HiringFixtures.Hiring h = rec.accepted(w, "Phạm Thị Dung");

        hire(w.hr(), h.application(), null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("not-ready-to-hire"));
        ready(w, h.application());
        String first = body(hire(w.hr(), h.application(), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.peopleStatus").value("PENDING"))
                .andExpect(jsonPath("$.handoffType").value("NEW_HIRE")));
        String hireId = JsonPath.read(first, "$.id");
        hire(w.hr(), h.application(), null).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(hireId));

        List<Map<String, Object>> out = ADMIN.queryForList("""
                select event_type, payload::text as payload from rec.outbox_event
                 where tenant_id = ? and aggregate_id = ?""", w.tenant(), UUID.fromString(hireId));
        assertThat(out).hasSize(1);
        assertThat(out.getFirst().get("event_type")).isEqualTo("rec.CandidateHired");
        String payload = (String) out.getFirst().get("payload");
        assertThat(payload).contains(hireId).contains("PERSON_P3").contains("BANK")
                .doesNotContain("25000000").doesNotContain("baseSalary");

        // People accepts (contract event, GAP-019); a duplicate delivery changes nothing
        UUID person = UUID.randomUUID();
        UUID employment = UUID.randomUUID();
        BusEvent accepted = processed(w, hireId, "{\"hireId\":\"" + hireId + "\",\"status\":\"ACCEPTED\","
                + "\"personId\":\"" + person + "\",\"employmentId\":\"" + employment + "\"}");
        deliver(w, accepted);
        deliver(w, accepted);
        mvc.perform(get(BASE + "/hire-handoffs/" + hireId).with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.peopleStatus").value("ACCEPTED"))
                .andExpect(jsonPath("$.employmentId").value(employment.toString()));
        assertThat(rec.applicationStatus(w, h.application())).isEqualTo("HIRED");
        assertThat(ADMIN.queryForMap("""
                select filled_count, reserved_count, status from rec.requisition where tenant_id = ? and id = ?""",
                w.tenant(), h.requisition()))
                .containsEntry("filled_count", 1).containsEntry("reserved_count", 0).containsEntry("status", "FILLED");

        // no-show: People's HireCancelled reopens the vacancy and closes the application
        TenantContext.runWith(new TenantContext(w.tenant(), null, null, "t", null), () -> events.publishEvent(
                new HireCancelled(w.tenant(), w.le(), person, employment, LocalDate.of(2027, 2, 1), "E001",
                        LocalDate.of(2027, 2, 1), "NO_SHOW", "NO_SHOW", null, true)));
        mvc.perform(get(BASE + "/hire-handoffs/" + hireId).with(as(w.hr())))
                .andExpect(jsonPath("$.peopleStatus").value("CANCELLED"));
        assertThat(rec.applicationStatus(w, h.application())).isEqualTo("WITHDRAWN");
        assertThat(ADMIN.queryForMap("""
                select filled_count, status from rec.requisition where tenant_id = ? and id = ?""",
                w.tenant(), h.requisition())).containsEntry("filled_count", 0).containsEntry("status", "APPROVED");
    }

    @Test
    void guardsWorkPermitRejectionResendAndWithdraw() throws Exception {
        HiringFixtures.World w = world("rec-hire-guard");
        UUID[] ro = rec.requisition(w, 2);
        HiringFixtures.Hiring foreign = rec.acceptedFor(w, ro[0], ro[1], rec.candidate(w, "John Smith"), "GB");
        ready(w, foreign.application());
        hire(w.hr(), foreign.application(), null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("work-permit-status-required"));
        String hireId = JsonPath.read(body(hire(w.hr(), foreign.application(),
                "{\"workPermitStatusCode\":\"APPLIED\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.workPermitRequired").value(true))), "$.id");

        // People rejects -> FAILED on the retry dashboard -> re-send the same hire_id
        deliver(w, processed(w, hireId, "{\"hireId\":\"" + hireId
                + "\",\"status\":\"REJECTED\",\"reasonCode\":\"PERSON_MATCH_CONFLICT\",\"reason\":\"duplicate\"}"));
        String failed = body(mvc.perform(get(BASE + "/hire-handoffs?status=FAILED").with(as(w.hr())))
                .andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(failed, "$[*].id")).containsExactly(hireId);
        mvc.perform(post(BASE + "/hire-handoffs/" + hireId + "/resend").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.peopleStatus").value("PENDING"))
                .andExpect(jsonPath("$.resendCount").value(1));

        // the candidate reneges before starting
        mvc.perform(post(BASE + "/hire-handoffs/" + hireId + "/withdraw").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"reasonCode\":\"CANDIDATE_RENEGED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.peopleStatus").value("WITHDRAWN"));
        assertThat(rec.applicationStatus(w, foreign.application())).isEqualTo("WITHDRAWN");
        assertThat(ADMIN.queryForObject("""
                select count(*) from rec.outbox_event where tenant_id = ? and aggregate_id = ?
                   and event_type = 'rec.HireWithdrawn'""", Long.class, w.tenant(), UUID.fromString(hireId)))
                .isEqualTo(1L);
        assertThat(ADMIN.queryForObject("select reserved_count from rec.requisition where tenant_id = ? and id = ?",
                Integer.class, w.tenant(), ro[0])).isZero();

        // an HR override hires before pre-boarding is complete
        HiringFixtures.Hiring early = rec.acceptedFor(w, ro[0], ro[1], rec.candidate(w, "Võ Văn Em"), "VN");
        hire(w.hr(), early.application(), "{\"overrideReason\":\"Bắt đầu gấp, bổ sung giấy tờ sau\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.hrOverrideReason").exists());
    }

    @Test
    void peoplePullsTheP3PackageByHireIdUnderItsServiceIdentity() throws Exception {
        HiringFixtures.World w = world("rec-hire-pull");
        HiringFixtures.Hiring h = rec.accepted(w, "Đỗ Thị Giang");
        mvc.perform(post(BASE + "/applications/" + h.application() + "/preboarding/open").with(as(w.hr())))
                .andExpect(status().isOk());
        String checklist = body(mvc.perform(put(BASE + "/applications/" + h.application()
                        + "/preboarding/items/TAX_CODE").with(as(w.hr())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"value\":\"8123456789\"}")).andExpect(status().isOk()));
        List<String> ids = JsonPath.read(checklist, "$.items[?(@.itemTypeCode == 'TAX_CODE')].id");
        mvc.perform(post(BASE + "/preboarding-items/" + ids.getFirst() + "/verify").with(as(w.hr())))
                .andExpect(status().isOk());
        String hireId = JsonPath.read(body(hire(w.hr(), h.application(), "{\"overrideReason\":\"test\"}")
                .andExpect(status().isOk())), "$.id");

        HandoffPackage pkg = TenantContext.callWith(new TenantContext(w.tenant(), null, null, "people", null),
                () -> handoffs.pull(UUID.fromString(hireId)).orElseThrow());
        assertThat(pkg.statutory().taxCode()).isEqualTo("8123456789");
        assertThat(pkg.compensation().baseSalaryAmount()).isEqualByComparingTo("25000000");
        assertThat(pkg.compensation().salaryBasis()).isEqualTo("GROSS");

        mvc.perform(get(BASE + "/hire-handoffs/" + hireId + "/package").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.statutory.taxCode").value("8123456789"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'HANDOFF_PULL'
                   and object_id = ?""", Long.class, w.tenant(), UUID.fromString(hireId))).isEqualTo(2L);

        HiringFixtures.World other = world("rec-hire-pull2");
        mvc.perform(get(BASE + "/hire-handoffs/" + hireId + "/package").with(as(other.hr())))
                .andExpect(status().isNotFound());
    }

    void deliver(HiringFixtures.World w, BusEvent e) throws Exception {
        TenantContext.callWith(new TenantContext(w.tenant(), null, null, "bus", null), () -> {
            bus("rec.HireHandoffResults").handle(e);
            return null;
        });
    }

    BusConsumer bus(String name) {
        return consumers.stream().filter(c -> c.name().equals(name) && c.eventTypes().contains(
                "people.HireHandoffProcessed")).findFirst().orElseThrow();
    }

    static BusEvent processed(HiringFixtures.World w, String hireId, String payload) {
        return new BusEvent(UUID.randomUUID(), "people.HireHandoffProcessed", 1, "hr", w.tenant(), w.le(),
                "employment", UUID.fromString(hireId), Instant.now(), null, "t", false, false, payload);
    }

    ResultActions hire(TestUser user, UUID application, String json) throws Exception {
        var req = post(BASE + "/applications/" + application + "/hire").with(as(user));
        if (json != null) {
            req = req.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return mvc.perform(req);
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }
}
