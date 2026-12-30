package vn.yourhrm.recruitment.selection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * D-rec-dev3-02: the candidate picks an interview slot and answers a sent offer through the candidate portal (magic
 * link of purpose INTERVIEW / OFFER), scoped to the link's own application; the offer answer keeps its evidence.
 */
class CandidatePortalSelectionIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";

    ResultActions portal(String path, String json) throws Exception {
        return mvc.perform(post(BASE + "/portal" + path).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions postAs(TestUser u, String path, String json) throws Exception {
        var req = post(BASE + path).with(as(u));
        if (json != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return mvc.perform(req);
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    static String token(String t) {
        return "{\"token\":\"" + t + "\"}";
    }

    UUID proposed(SelectionWorld w, SelectionWorld.App app, TestUser panelist, Instant... starts) throws Exception {
        StringBuilder slots = new StringBuilder();
        for (Instant s : starts) {
            slots.append(slots.isEmpty() ? "" : ",").append("{\"start\":\"").append(s).append("\",\"end\":\"")
                    .append(s.plusSeconds(3600)).append("\"}");
        }
        String json = body(postAs(w.recruiter, "/applications/" + app.application() + "/interviews", """
                {"interviewType":"PHONE","panel":[{"userAccountId":"%s"}],"proposedSlots":[%s]}"""
                .formatted(panelist.userId(), slots)).andExpect(status().isCreated()));
        return UUID.fromString(JsonPath.read(json, "$.interview.id"));
    }

    int messages(SelectionWorld w, SelectionWorld.App app, String templateCode) {
        return ADMIN.queryForObject("""
                select count(*) from rec.candidate_message where tenant_id = ? and candidate_id = ?
                   and template_code = ?""", Integer.class, w.tenant, app.candidate(), templateCode);
    }

    /** D-rec-r2-dev3-06: a confirmation template alone does not invite the candidate to pick a slot. */
    @Test
    void confirmationTemplateAloneSendsNoSlotInvitation() throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, "rec-ps3");
        ADMIN.update("""
                insert into rec.candidate_message_template (tenant_id, code, purpose, channel, subject_vi, body_vi)
                values (?, 'INTERVIEW_SCHEDULED', 'INVITATION', 'EMAIL', 'Xác nhận lịch phỏng vấn',
                        'Chào {{candidateName}}, lịch phỏng vấn của bạn đã được xác nhận')""", w.tenant);
        TestUser a = w.employee("a");
        SelectionWorld.App app = w.application();
        proposed(w, app, a, InterviewIT.slot(1));
        assertThat(messages(w, app, "INTERVIEW_SCHEDULED")).isZero();
        assertThat(ADMIN.queryForObject("""
                select count(*) from rec.candidate_portal_token where tenant_id = ? and candidate_id = ?""",
                Integer.class, w.tenant, app.candidate())).isZero();
    }

    @Test
    void candidatePicksAnInterviewSlotThroughThePortal() throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, "rec-ps1");
        ADMIN.update("""
                insert into rec.candidate_message_template (tenant_id, code, purpose, channel, subject_vi, body_vi)
                values (?, 'INTERVIEW_SLOTS_PROPOSED', 'INVITATION', 'EMAIL', 'Mời chọn giờ phỏng vấn',
                        'Chào {{candidateName}}, chọn giờ phỏng vấn tại {{portalLink}}'),
                       (?, 'INTERVIEW_SCHEDULED', 'INVITATION', 'EMAIL', 'Xác nhận lịch phỏng vấn',
                        'Chào {{candidateName}}, lịch phỏng vấn của bạn đã được xác nhận')""", w.tenant, w.tenant);
        TestUser a = w.employee("a");
        SelectionWorld.App app = w.application();
        SelectionWorld.App other = w.application();

        // proposing slots sends the slot-choice invitation with a portal link (purpose INTERVIEW), not the
        // confirmation (D-rec-r2-dev3-06)
        UUID mine = proposed(w, app, a, InterviewIT.slot(1), InterviewIT.slot(2));
        assertThat(messages(w, app, "INTERVIEW_SLOTS_PROPOSED")).isEqualTo(1);
        assertThat(messages(w, app, "INTERVIEW_SCHEDULED")).isZero();
        assertThat(ADMIN.queryForObject("""
                select count(*) from rec.candidate_portal_token where tenant_id = ? and candidate_id = ?
                   and application_id = ? and purpose = 'INTERVIEW'""", Integer.class, w.tenant, app.candidate(),
                app.application())).isEqualTo(1);
        String link = JsonPath.read(body(postAs(w.recruiter, "/interviews/" + mine + "/portal-link", null)
                .andExpect(status().isOk())), "$.link");
        UUID theirs = proposed(w, other, a, InterviewIT.slot(3));
        String otherLink = JsonPath.read(body(postAs(w.recruiter, "/interviews/" + theirs + "/portal-link", null)
                .andExpect(status().isOk())), "$.link");

        // the candidate sees only their own interview, with the proposed slots
        String session = JsonPath.read(body(portal("/interviews", token(link)).andExpect(status().isOk())
                .andExpect(jsonPath("$.interviews.length()").value(1))
                .andExpect(jsonPath("$.interviews[0].id").value(mine.toString()))
                .andExpect(jsonPath("$.interviews[0].status").value("PROPOSED"))
                .andExpect(jsonPath("$.interviews[0].proposedSlots.length()").value(2))
                .andExpect(jsonPath("$.interviews[0].panel").doesNotExist())), "$.session");

        // another candidate's link cannot reach this interview; nothing changes
        portal("/interviews/" + mine + "/select-slot", """
                {"token":"%s","start":"%s"}""".formatted(otherLink, InterviewIT.slot(1)))
                .andExpect(status().isNotFound());
        portal("/interviews", token(otherLink)).andExpect(status().isOk())
                .andExpect(jsonPath("$.interviews.length()").value(1))
                .andExpect(jsonPath("$.interviews[0].id").value(theirs.toString()));
        assertThat(ADMIN.queryForObject("select status from rec.interview where id = ?", String.class, mine))
                .isEqualTo("PROPOSED");
        // a tampered or unknown token is refused
        portal("/interviews", token(link.substring(0, link.length() - 3) + "abc")).andExpect(status().isUnauthorized());
        // an INTERVIEW link does not open the offer part of the portal
        portal("/offers", token(link)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("portal-purpose"));

        // a slot that was not proposed is refused; a proposed one schedules the interview
        portal("/interviews/" + mine + "/select-slot", """
                {"token":"%s","start":"%s"}""".formatted(session, InterviewIT.slot(3)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("slot-not-proposed"));
        portal("/interviews/" + mine + "/select-slot", """
                {"token":"%s","start":"%s"}""".formatted(session, InterviewIT.slot(2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.interview.status").value("SCHEDULED"))
                .andExpect(jsonPath("$.interview.scheduledStartAt").value(InterviewIT.slot(2).toString()))
                .andExpect(jsonPath("$.session").isNotEmpty());
        assertThat(ADMIN.queryForObject("select status from rec.interview where id = ?", String.class, mine))
                .isEqualTo("SCHEDULED");
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and event_code = 'rec.InterviewScheduled'
                   and source_ref_id = ?""", Integer.class, w.tenant, mine)).isEqualTo(1);
        // the confirmed schedule sends the confirmation; the invitation is not sent again
        assertThat(messages(w, app, "INTERVIEW_SCHEDULED")).isEqualTo(1);
        assertThat(messages(w, app, "INTERVIEW_SLOTS_PROPOSED")).isEqualTo(1);
        portal("/interviews/" + mine + "/select-slot", """
                {"token":"%s","start":"%s"}""".formatted(link, InterviewIT.slot(1)))
                .andExpect(status().isConflict());

        // the other candidate picks their own slot with their own link
        portal("/interviews/" + theirs + "/select-slot", """
                {"token":"%s","start":"%s"}""".formatted(otherLink, InterviewIT.slot(3)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.interview.status").value("SCHEDULED"));
    }

    /** A SENT offer of {@code app} (admin SQL: the portal reads and answers stored offers). */
    UUID sentOffer(SelectionWorld w, SelectionWorld.App app) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into rec.offer (tenant_id, id, application_id, offer_version, legal_entity_id, org_unit_id,
                       start_date, contract_type_code, salary_basis, base_salary_amount, sim_legal_pack_id,
                       sim_override_version, simulated_at, status, expires_on, sent_at)
                select ?, ?, ?, 1, ?, r.org_unit_id, current_date + 30, 'INDEFINITE', 'GROSS', 20000000,
                       gen_random_uuid(), 0, now(), 'SENT', current_date + 5, now()
                  from rec.requisition r where r.id = ?""",
                w.tenant, id, app.application(), w.le, app.requisition());
        return id;
    }

    @Test
    void candidateAnswersTheirOfferThroughThePortalWithEvidence() throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, "rec-ps2");
        SelectionWorld.App app = w.application();
        SelectionWorld.App other = w.application();
        SelectionWorld.App byPhone = w.application();
        UUID offer = sentOffer(w, app);
        UUID otherOffer = sentOffer(w, other);
        UUID phoneOffer = sentOffer(w, byPhone);
        String link = JsonPath.read(body(postAs(w.recruiter, "/offers/" + offer + "/portal-link", null)
                .andExpect(status().isOk())), "$.link");
        String otherLink = JsonPath.read(body(postAs(w.recruiter, "/offers/" + otherOffer + "/portal-link", null)
                .andExpect(status().isOk())), "$.link");
        UUID linkId = UUID.fromString(link.split("\\.")[1]);

        // the candidate sees their own sent offer
        String session = JsonPath.read(body(portal("/offers", token(link)).andExpect(status().isOk())
                .andExpect(jsonPath("$.offer.id").value(offer.toString()))
                .andExpect(jsonPath("$.offer.status").value("SENT"))
                .andExpect(jsonPath("$.offer.baseSalaryAmount").value(20000000))
                .andExpect(jsonPath("$.offer.openingTitle").value("Kỹ sư phần mềm"))), "$.session");

        // another candidate's link cannot answer it; an OFFER link does not open the interviews
        portal("/offers/" + offer + "/response", """
                {"token":"%s","response":"ACCEPT"}""".formatted(otherLink)).andExpect(status().isNotFound());
        assertThat(ADMIN.queryForObject("select status from rec.offer where id = ?", String.class, offer))
                .isEqualTo("SENT");
        portal("/interviews", token(link)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("portal-purpose"));

        // a decline needs a reason; the acceptance is recorded with its evidence and reserves the vacancy
        portal("/offers/" + offer + "/response", """
                {"token":"%s","response":"DECLINE"}""".formatted(session))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("decline-reason-required"));
        // REC-P2C-05: five fixed codes; OTHER needs a comment of 1..500 characters
        portal("/offers/" + offer + "/response", """
                {"token":"%s","response":"DECLINE","declineReasonCode":"TOO_FAR"}""".formatted(session))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("invalid-decline-reason"));
        portal("/offers/" + offer + "/response", """
                {"token":"%s","response":"DECLINE","declineReasonCode":"OTHER","comment":"  "}""".formatted(session))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("decline-note-required"));
        portal("/offers/" + offer + "/response", """
                {"token":"%s","response":"DECLINE","declineReasonCode":"OTHER","comment":"%s"}"""
                .formatted(session, "x".repeat(501)))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("decline-note-required"));
        portal("/offers/" + offer + "/response", """
                {"token":"%s","response":"ACCEPT"}""".formatted(session)).andExpect(status().isOk())
                .andExpect(jsonPath("$.offer.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.offer.responseChannel").value("PORTAL"))
                .andExpect(jsonPath("$.offer.respondedAt").isNotEmpty());
        var evidence = ADMIN.queryForMap("""
                select response_channel, response_client_ip, response_portal_link_id, responded_at
                  from rec.offer where id = ?""", offer);
        assertThat(evidence.get("response_channel")).isEqualTo("PORTAL");
        assertThat(evidence.get("response_portal_link_id")).isEqualTo(linkId);
        assertThat((String) evidence.get("response_client_ip")).isNotBlank();
        assertThat(evidence.get("responded_at")).isNotNull();
        assertThat(ADMIN.queryForObject("select reserved_count from rec.requisition where id = ?", Integer.class,
                app.requisition())).isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'OFFER_RESPONSE'
                   and object_id = ? and client_ip is not null""", Integer.class, w.tenant, offer)).isEqualTo(1);
        // answered once only
        portal("/offers/" + offer + "/response", """
                {"token":"%s","response":"DECLINE","declineReasonCode":"SALARY"}""".formatted(link))
                .andExpect(status().isConflict());

        // the other candidate asks for a change through their own link
        portal("/offers/" + otherOffer + "/response", """
                {"token":"%s","response":"REQUEST_CHANGE","comment":"Xin thêm phụ cấp"}""".formatted(otherLink))
                .andExpect(status().isOk()).andExpect(jsonPath("$.offer.status").value("CHANGE_REQUESTED"));

        // a recruiter still records an answer given by phone (rec.offer.respond): channel RECRUITER, no link
        postAs(w.recruiter, "/offers/" + phoneOffer + "/response", "{\"response\":\"ACCEPT\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.responseChannel").value("RECRUITER"))
                .andExpect(jsonPath("$.responsePortalLinkId").doesNotExist());
        assertThat(ADMIN.queryForObject("select response_portal_link_id from rec.offer where id = ?", UUID.class,
                phoneOffer)).isNull();
    }
}
