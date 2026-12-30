package vn.yourhrm.recruitment.hiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.people.api.ContractEvents.ProbationCompleted;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Referrals (BR-REC-055..057, BR-REC-059, REC-P9): programme, ESS submission under SELF scope with a pending consent,
 * HR opens the application only with consent, the referrer sees a coarse stage, qualification after probation sends
 * the bonus instruction to Payroll with a cost row, and {@code pay.ReferralBonusPaid} closes it.
 */
class ReferralIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";
    final HiringFixtures rec = new HiringFixtures(ADMIN, FIX);
    final PeopleFixtures ppl = new PeopleFixtures(ADMIN, FIX);

    @Autowired
    List<BusConsumer> consumers;
    @Autowired
    ApplicationEventPublisher events;

    @Test
    void referralFromSubmissionToPaidBonus() throws Exception {
        HiringFixtures.World w = rec.world("rec-ref", RecruitmentPermissions.REFERRAL_PROGRAM_VIEW,
                RecruitmentPermissions.REFERRAL_PROGRAM_UPDATE, RecruitmentPermissions.REFERRAL_VIEW,
                RecruitmentPermissions.REFERRAL_UPDATE, RecruitmentPermissions.HIRE_VIEW,
                RecruitmentPermissions.HIRE_EXECUTE);
        UUID[] ro = rec.requisition(w, 1);

        json(put(BASE + "/referral-programs/REF_X"), w.hr(), """
                {"name":"Sai","bonusAmount":1000000,"qualifyingCondition":"DAYS_AFTER_START","validFrom":"2026-01-01"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("qualifying-days-required"));
        json(put(BASE + "/referral-programs/REF_STD"), w.hr(), """
                {"name":"Giới thiệu 2027","bonusAmount":5000000,"componentCode":"REFERRAL_BONUS",
                 "qualifyingCondition":"PASSED_PROBATION","validFrom":"2026-01-01"}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));

        // ESS: an employee refers a friend
        PeopleFixtures.Employee emp = ppl.employee(w.tenant(), w.le(), w.unit(), "Lý", "Minh", LocalDate.of(2024, 1, 1));
        TestUser referrer = ppl.userWith(w.tenant(), "SELF", List.of(), RecruitmentPermissions.REFERRAL_SUBMIT);
        ppl.link(referrer, emp);
        TestUser other = ppl.userWith(w.tenant(), "SELF", List.of(), RecruitmentPermissions.REFERRAL_SUBMIT);
        ppl.link(other, ppl.employee(w.tenant(), w.le(), w.unit(), "Hà", "Lan", LocalDate.of(2024, 1, 1)));
        String body = """
                {"jobOpeningId":"%s","familyName":"Trịnh","givenName":"Hoa","fullName":"Trịnh Thu Hoa",
                 "email":"Hoa.Trinh@example.vn","phone":"0912 345 678","relationshipCode":"FRIEND"}"""
                .formatted(ro[1]);
        String submitted = body(json(post(BASE + "/referrals"), referrer, body).andExpect(status().isOk())
                .andExpect(jsonPath("$.stage").value("SUBMITTED")));
        UUID referral = UUID.fromString(JsonPath.read(submitted, "$.id"));
        json(post(BASE + "/referrals"), referrer, body).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already-referred"));
        mvc.perform(get(BASE + "/referrals/mine").with(as(other))).andExpect(jsonPath("$.length()").value(0));

        UUID candidate = ADMIN.queryForObject("select candidate_id from rec.referral where tenant_id = ? and id = ?",
                UUID.class, w.tenant(), referral);
        byte[] email = ADMIN.queryForObject("select email_enc from rec.candidate where tenant_id = ? and id = ?",
                byte[].class, w.tenant(), candidate);
        assertThat(new String(email, StandardCharsets.ISO_8859_1)).doesNotContain("example.vn");
        assertThat(ADMIN.queryForObject("""
                select cached_status from rec.candidate_consent_ref where tenant_id = ? and candidate_id = ?
                   and purpose_code = 'REFERRAL_CONTACT'""", String.class, w.tenant(), candidate)).isEqualTo("PENDING");

        // no consent in the registry -> nothing is processed (BR-REC-059)
        mvc.perform(post(BASE + "/referrals/" + referral + "/accept").with(as(w.hr())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("consent-missing"));
        ADMIN.update("""
                insert into saas.consent_record (tenant_id, subject_type, subject_id, purpose_code, notice_version,
                       status, channel, given_at)
                values (?, 'CANDIDATE', ?, 'rec.referral_contact', '1', 'GIVEN', 'WEB', now() - interval '1 minute')""",
                w.tenant(), candidate);
        String accepted = body(mvc.perform(post(BASE + "/referrals/" + referral + "/accept").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_PROCESS"))
                .andExpect(jsonPath("$.applicationStatus").value("ACTIVE")));
        UUID app = UUID.fromString(JsonPath.read(accepted, "$.applicationId"));
        mvc.perform(get(BASE + "/referrals/mine").with(as(referrer)))
                .andExpect(jsonPath("$[0].stage").value("IN_PROCESS"));

        // hired, People accepts, probation passed -> bonus instruction to Payroll
        rec.readyWithOffer(w, app, ro[0]);
        String hireId = JsonPath.read(body(mvc.perform(post(BASE + "/applications/" + app + "/hire")
                .with(as(w.hr()))).andExpect(status().isOk())), "$.id");
        UUID employment = UUID.randomUUID();
        deliver(w, "rec.HireHandoffResults", "people.HireHandoffProcessed", "{\"hireId\":\"" + hireId
                + "\",\"status\":\"ACCEPTED\",\"personId\":\"" + UUID.randomUUID() + "\",\"employmentId\":\""
                + employment + "\"}");
        mvc.perform(get(BASE + "/referrals/mine").with(as(referrer))).andExpect(jsonPath("$[0].stage").value("HIRED"));

        TenantContext.runWith(new TenantContext(w.tenant(), null, null, "t", null), () -> events.publishEvent(
                new ProbationCompleted(w.tenant(), w.le(), UUID.randomUUID(), employment, LocalDate.of(2027, 4, 1),
                        UUID.randomUUID(), "HD-1", "PASS", LocalDate.of(2027, 4, 1), LocalDate.of(2027, 4, 1), null,
                        null)));
        String instructed = body(mvc.perform(get(BASE + "/referrals/" + referral).with(as(w.hr())))
                .andExpect(jsonPath("$.status").value("BONUS_INSTRUCTED")));
        assertThat(new BigDecimal(JsonPath.read(instructed, "$.bonusAmount").toString()))
                .isEqualByComparingTo("5000000");
        String payload = ADMIN.queryForObject("""
                select payload::text from rec.outbox_event where tenant_id = ? and aggregate_id = ?
                   and event_type = 'rec.ReferralBonusInstructed'""", String.class, w.tenant(), referral);
        assertThat(payload).contains(emp.employmentId().toString()).contains("REFERRAL_BONUS")
                .doesNotContain("Trịnh").doesNotContain(candidate.toString());
        assertThat(ADMIN.queryForObject("""
                select amount from rec.recruitment_cost where tenant_id = ? and referral_id = ?
                   and category = 'REFERRAL_BONUS' and status = 'ACTIVE'""", BigDecimal.class, w.tenant(), referral))
                .isEqualByComparingTo("5000000");
        mvc.perform(get(BASE + "/referrals/mine").with(as(referrer)))
                .andExpect(jsonPath("$[0].stage").value("BONUS_PENDING"));

        deliver(w, "rec.ReferralBonusPaid", "pay.ReferralBonusPaid",
                "{\"referralId\":\"" + referral + "\",\"paidOn\":\"2027-04-30\"}");
        mvc.perform(get(BASE + "/referrals/mine").with(as(referrer)))
                .andExpect(jsonPath("$[0].stage").value("BONUS_PAID"));
    }

    void deliver(HiringFixtures.World w, String consumer, String type, String payload) throws Exception {
        BusConsumer c = consumers.stream().filter(b -> b.name().equals(consumer) && b.eventTypes().contains(type))
                .findFirst().orElseThrow();
        BusEvent e = new BusEvent(UUID.randomUUID(), type, 1, "x", w.tenant(), w.le(), "x", UUID.randomUUID(),
                Instant.now(), null, "t", false, false, payload);
        TenantContext.callWith(new TenantContext(w.tenant(), null, null, "bus", null), () -> {
            c.handle(e);
            return null;
        });
    }

    ResultActions json(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req, TestUser u,
            String body) throws Exception {
        return mvc.perform(req.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }
}
