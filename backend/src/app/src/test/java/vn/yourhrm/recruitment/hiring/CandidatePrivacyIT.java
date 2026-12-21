package vn.yourhrm.recruitment.hiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.privacy.CandidateCipher;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler.Request;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestSubjectKeys;

/**
 * Candidate privacy (BR-REC-059..063, NFR-REC-009): DSR export with decrypted values, legal hold blocks erasure,
 * erasure crypto-shreds and nulls every P3 column, the retention run, the consent-changed consumer and the sensitive
 * document guard.
 */
class CandidatePrivacyIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";
    final HiringFixtures rec = new HiringFixtures(ADMIN, FIX);

    @Autowired
    List<DataSubjectRequestHandler> handlers;
    @Autowired
    List<BusConsumer> consumers;
    @Autowired
    CandidateCipher cipher;

    @Test
    void exportHoldEraseAndRetention() throws Exception {
        HiringFixtures.World w = rec.world("rec-priv", RecruitmentPermissions.PRIVACY_VIEW,
                RecruitmentPermissions.PRIVACY_UPDATE, RecruitmentPermissions.LEGAL_HOLD_UPDATE,
                RecruitmentPermissions.PREBOARDING_VIEW, RecruitmentPermissions.PREBOARDING_VERIFY,
                RecruitmentPermissions.CANDIDATE_DOCUMENT_VIEW);
        HiringFixtures.Hiring h = rec.accepted(w, "Bùi Thị Hạnh");
        UUID c = h.candidate();
        sealEmail(w, c, "hanh.bui@example.vn");
        mvc.perform(post(BASE + "/applications/" + h.application() + "/preboarding/open").with(as(w.hr())))
                .andExpect(status().isOk());
        mvc.perform(put(BASE + "/applications/" + h.application() + "/preboarding/items/TAX_CODE").with(as(w.hr()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"value\":\"8123456789\"}"))
                .andExpect(status().isOk());

        DataSubjectRequestHandler dsr = handlers.stream().filter(x -> x.module().equals("rec")).findFirst()
                .orElseThrow();
        Request req = new Request(UUID.randomUUID(), "DSR-1", "CANDIDATE", c);
        var export = inTenant(w, () -> dsr.export(req));
        assertThat(export.status()).isEqualTo("DONE");
        assertThat(export.data().get("rec.candidate").getFirst()).containsEntry("email", "hanh.bui@example.vn");
        assertThat(export.data().get("rec.preboarding_item").toString()).contains("8123456789");

        // legal hold: no erasure, no anonymisation
        String hold = body(json(post(BASE + "/candidates/" + c + "/legal-holds"), w.hr(),
                "{\"reason\":\"Tranh chấp lao động\"}").andExpect(status().isOk()));
        String holdId = JsonPath.read(hold, "$.id");
        mvc.perform(post(BASE + "/candidates/" + c + "/anonymise").with(as(w.hr())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("legal-hold"));
        var held = inTenant(w, () -> dsr.erase(req));
        assertThat(held.status()).isEqualTo("RETAINED_LEGAL");
        assertThat(held.retainedUntil()).isNotNull();

        json(post(BASE + "/legal-holds/" + holdId + "/release"), w.hr(), "{\"reason\":\"Đã giải quyết\"}")
                .andExpect(status().isOk());
        var done = inTenant(w, () -> dsr.erase(req));
        assertThat(done.status()).isEqualTo("DONE");
        Map<String, Object> row = ADMIN.queryForMap("""
                select status, full_name, email_enc, email_bidx, birth_date, anonymised_at from rec.candidate
                 where tenant_id = ? and id = ?""", w.tenant(), c);
        assertThat(row).containsEntry("status", "ANONYMISED").containsEntry("full_name", "ANONYMISED")
                .containsEntry("email_enc", null).containsEntry("email_bidx", null).containsEntry("birth_date", null);
        assertThat(TestSubjectKeys.isDestroyed(w.tenant(), "CANDIDATE", c)).isTrue();
        assertThat(ADMIN.queryForObject("""
                select count(*) from rec.preboarding_item where tenant_id = ? and application_id = ?
                   and value_enc is not null""", Long.class, w.tenant(), h.application())).isZero();
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'ANONYMISE'
                   and object_id = ?""", Long.class, w.tenant(), c)).isEqualTo(1L);

        // retention: an applicant rejected two years ago goes; one with an open application stays
        UUID old = rec.candidate(w, "Cũ");
        UUID[] ro = rec.requisition(w, 1);
        ADMIN.update("update rec.candidate set created_at = now() - interval '3 years' where tenant_id = ? and id = ?",
                w.tenant(), old);
        ADMIN.update("""
                insert into rec.application (tenant_id, candidate_id, job_opening_id, source_channel, status,
                       rejection_reason_code, decided_by, applied_at, closed_at)
                values (?, ?, ?, 'CAREER_SITE', 'REJECTED', 'NOT_FIT', ?, now() - interval '2 years',
                        now() - interval '2 years')""", w.tenant(), old, ro[1], w.hr().userId());
        UUID open = rec.candidate(w, "Đang ứng tuyển");
        ADMIN.update("""
                insert into rec.application (tenant_id, candidate_id, job_opening_id, source_channel)
                values (?, ?, ?, 'CAREER_SITE')""", w.tenant(), open, ro[1]);
        mvc.perform(post(BASE + "/privacy/retention/run").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.dryRun").value(true))
                .andExpect(jsonPath("$.candidates[0]").value(old.toString()))
                .andExpect(jsonPath("$.candidates.length()").value(1));
        mvc.perform(post(BASE + "/privacy/retention/run").param("dryRun", "false").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(1));
        assertThat(ADMIN.queryForObject("select status from rec.candidate where tenant_id = ? and id = ?",
                String.class, w.tenant(), old)).isEqualTo("ANONYMISED");
        assertThat(ADMIN.queryForObject("select status from rec.candidate where tenant_id = ? and id = ?",
                String.class, w.tenant(), open)).isEqualTo("ACTIVE");
    }

    @Test
    void consentChangesAndSensitiveDocuments() throws Exception {
        HiringFixtures.World w = rec.world("rec-priv2", RecruitmentPermissions.PRIVACY_VIEW,
                RecruitmentPermissions.CANDIDATE_DOCUMENT_VIEW);
        UUID c = rec.candidate(w, "Ngô Văn Khoa");
        UUID consentId = UUID.randomUUID();
        BusConsumer consumer = consumers.stream().filter(b -> b.name().equals("rec.ConsentChanged")).findFirst()
                .orElseThrow();
        BusEvent e = new BusEvent(UUID.randomUUID(), "saas.ConsentChanged", 1, "saas", w.tenant(), null,
                "consent_record", consentId, Instant.now(), null, "t", false, false, """
                {"tenantId":"%s","consentId":"%s","subjectType":"CANDIDATE","subjectId":"%s",
                 "purposeCode":"rec.talent_pool","noticeVersion":"1","status":"GIVEN","channel":"WEB",
                 "changedAt":"2026-12-20T03:00:00Z"}""".formatted(w.tenant(), consentId, c));
        try {
            inTenant(w, () -> {
                consumer.handle(e);
                consumer.handle(e);
                return null;
            });
        } catch (IllegalStateException ex) {
            throw new AssertionError(ADMIN.queryForList("select last_error from rec.inbox_message where event_id = ?",
                    e.eventId()).toString(), ex);
        }
        assertThat(ADMIN.queryForMap("""
                select cached_status, consent_record_id from rec.candidate_consent_ref
                 where tenant_id = ? and candidate_id = ? and purpose_code = 'TALENT_POOL'""", w.tenant(), c))
                .containsEntry("cached_status", "GIVEN").containsEntry("consent_record_id", consentId);
        // the cache is a hint: the registry has no record, so the live answer is no
        mvc.perform(get(BASE + "/candidates/" + c + "/consents").with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.TALENT_POOL").value(false));

        UUID file = UUID.randomUUID();
        ADMIN.update("""
                insert into rec.candidate_file (tenant_id, id, candidate_id, file_type, document_id, is_sensitive)
                values (?, ?, ?, 'HEALTH_CERT', ?, true)""", w.tenant(), file, c, FIX.document(w.tenant(), "GKSK"));
        mvc.perform(get(BASE + "/candidates/" + c + "/files/" + file + "/link").with(as(w.hr())))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("sensitive-document"));
    }

    void sealEmail(HiringFixtures.World w, UUID candidate, String email) throws Exception {
        CandidateCipher.Sealed s = inTenant(w, () -> cipher.encrypt(w.tenant(), candidate, "candidate.email_enc",
                email));
        ADMIN.update("""
                update rec.candidate set email_enc = ?, email_bidx = ?, subject_key_version = ?
                 where tenant_id = ? and id = ?""", s.ciphertext(), new byte[] {1, 2, 3}, s.keyVersion(), w.tenant(),
                candidate);
    }

    <T> T inTenant(HiringFixtures.World w, java.util.concurrent.Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(w.tenant(), null, null, "dsr", null), op);
    }

    ResultActions json(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req, TestUser u,
            String body) throws Exception {
        return mvc.perform(req.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }
}
