package vn.yourhrm.recruitment.candidates;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.pipeline.ApplicationStages;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Bilingual candidate communications logged on the timeline (BR-REC-030/031) and the pipeline reports R-03 / R-04 /
 * R-09; the hire step goes through the {@link ApplicationStages} contract other slices use.
 */
class MessagesAndReportsIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";

    @Autowired
    ApplicationStages stages;

    record World(UUID tenant, TestUser user, UUID requisition, UUID opening) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID le = FIX.legalEntity(tenant, "LE1");
        OrgUnit unit = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        UUID role = FIX.role(tenant, "REC_ALL", false, RecruitmentPermissions.CANDIDATE_VIEW,
                RecruitmentPermissions.CANDIDATE_MANAGE, RecruitmentPermissions.APPLICATION_VIEW,
                RecruitmentPermissions.APPLICATION_MANAGE, RecruitmentPermissions.CANDIDATE_MESSAGE_SEND,
                RecruitmentPermissions.PIPELINE_CONFIG_MANAGE, RecruitmentPermissions.PIPELINE_REPORT_VIEW);
        TestUser u = FIX.user(tenant, "msg-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(u, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID req = RecFixtures.requisition(ADMIN, tenant, le, unit.id(), null);
        ADMIN.update("update rec.requisition set approved_at = now() - interval '20 days' where id = ?", req);
        UUID opening = RecFixtures.opening(ADMIN, tenant, req, "Chuyên viên tuyển dụng", null);
        ADMIN.update("update rec.job_opening set title_en = 'Recruiter' where id = ?", opening);
        return new World(tenant, u, req, opening);
    }

    ResultActions postJson(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    @Test
    void messagesAreRenderedPerLocaleAndLoggedOnTheTimeline() throws Exception {
        World w = world("rec-msg");
        String a = body(postJson(w.user(), "/applications", """
                {"openingId":"%s","candidate":{"fullName":"Cao Văn Long","email":"long@example.com"}}"""
                .formatted(w.opening())).andExpect(status().isCreated()));
        UUID cand = UUID.fromString(JsonPath.read(a, "$.candidateId"));
        UUID app = UUID.fromString(JsonPath.read(a, "$.applicationId"));
        String b = body(postJson(w.user(), "/applications", """
                {"openingId":"%s","candidate":{"fullName":"Không Email"}}""".formatted(w.opening()))
                .andExpect(status().isCreated()));
        UUID app2 = UUID.fromString(JsonPath.read(b, "$.applicationId"));

        // the built-in templates are listed; an unknown placeholder is refused; a tenant template is saved
        mvc.perform(get(BASE + "/message-templates").with(as(w.user()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.code == 'ACK_DEFAULT')].builtIn").value(true));
        mvc.perform(put(BASE + "/message-templates").with(as(w.user())).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"code":"INVITE_HR","purpose":"INVITATION","subjectVi":"Mời {{salary}}","bodyVi":"x"}"""))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("unknown-placeholder"));
        mvc.perform(put(BASE + "/message-templates").with(as(w.user())).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"code":"INVITE_HR","purpose":"INVITATION","subjectVi":"Mời phỏng vấn {{openingTitle}}",
                         "bodyVi":"Chào {{candidateName}}","subjectEn":"Interview {{openingTitle}}",
                         "bodyEn":"Dear {{candidateName}}"}""")).andExpect(status().isOk())
                .andExpect(jsonPath("$.builtIn").value(false));

        postJson(w.user(), "/candidates/" + cand + "/messages", """
                {"templateCode":"INVITE_HR","applicationId":"%s","locale":"en-US"}""".formatted(app))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.locale").value("en-US"));
        // bulk: the candidate without e-mail is logged as SKIPPED
        String bulk = body(postJson(w.user(), "/applications/bulk-message", """
                {"templateCode":"ACK_DEFAULT","applicationIds":["%s","%s"]}""".formatted(app, app2))
                .andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(bulk, "$[*].status")).containsExactly("QUEUED", "SKIPPED");
        assertThat(ADMIN.queryForObject("select count(*) from rec.candidate_message where candidate_id = ? and is_bulk",
                Integer.class, cand)).isEqualTo(1);

        String timeline = body(mvc.perform(get(BASE + "/candidates/" + cand + "/timeline").with(as(w.user())))
                .andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(timeline, "$[*].kind")).contains("STAGE", "MESSAGE");
        assertThat(JsonPath.<List<String>>read(timeline, "$[?(@.kind == 'MESSAGE')].detail"))
                .contains("INVITE_HR (EMAIL, en-US)", "ACK_DEFAULT (EMAIL, vi-VN)");
    }

    @Test
    void funnelTimeToFillAndRejectionReasons() throws Exception {
        World w = world("rec-reports");
        UUID[] apps = new UUID[4];
        for (int i = 0; i < 4; i++) {
            apps[i] = UUID.fromString(JsonPath.read(body(postJson(w.user(), "/applications", """
                    {"openingId":"%s","sourceChannel":"%s","candidate":{"fullName":"Ứng viên %d"}}"""
                    .formatted(w.opening(), i < 2 ? "TOPCV" : "CAREER_SITE", i)).andExpect(status().isCreated())),
                    "$.applicationId"));
        }
        String pipeline = body(mvc.perform(get(BASE + "/openings/" + w.opening() + "/pipeline").with(as(w.user()))));
        String screening = JsonPath.<List<String>>read(pipeline, "$[?(@.code == 'SCREENING')].id").getFirst();
        String interview = JsonPath.<List<String>>read(pipeline, "$[?(@.code == 'INTERVIEW')].id").getFirst();
        for (int i = 0; i < 3; i++) {
            postJson(w.user(), "/applications/" + apps[i] + "/move", "{\"stageId\":\"" + screening + "\"}")
                    .andExpect(status().isOk());
        }
        postJson(w.user(), "/applications/" + apps[0] + "/move", "{\"stageId\":\"" + interview + "\"}")
                .andExpect(status().isOk());
        postJson(w.user(), "/applications/" + apps[1] + "/reject", "{\"reasonCode\":\"SKILLS\"}")
                .andExpect(status().isOk());
        postJson(w.user(), "/applications/" + apps[3] + "/reject", "{\"reasonCode\":\"EXPERIENCE\"}")
                .andExpect(status().isOk());
        // Dev3 / Dev4 steps through the lifecycle contract
        TenantContext ctx = new TenantContext(w.tenant(), w.user().userId(), null, "test", null);
        TenantContext.callWith(ctx, () -> stages.markOffered(apps[0], w.user().userId()));
        TenantContext.callWith(ctx, () -> stages.markReadyToHire(apps[0], w.user().userId()));
        TenantContext.callWith(ctx, () -> stages.markHired(apps[0], Instant.now(), null));
        assertThat(ADMIN.queryForObject("select status from rec.application where id = ?", String.class, apps[0]))
                .isEqualTo("HIRED");

        String funnel = body(mvc.perform(get(BASE + "/reports/funnel").param("openingId", w.opening().toString())
                .with(as(w.user()))).andExpect(status().isOk()));
        assertThat((Integer) JsonPath.read(funnel, "$.applications")).isEqualTo(4);
        assertThat(JsonPath.<List<String>>read(funnel, "$.stages[*].stageType"))
                .containsExactly("NEW", "SCREENING", "INTERVIEW", "OFFER", "PREBOARDING", "HIRED");
        assertThat(JsonPath.<List<Integer>>read(funnel, "$.stages[*].reached")).containsExactly(4, 3, 1, 1, 1, 1);
        assertThat(JsonPath.<List<Double>>read(funnel, "$.stages[?(@.stageType == 'SCREENING')].conversionPct"))
                .containsExactly(75.0);
        assertThat(JsonPath.<List<Integer>>read(funnel, "$.bySource[?(@.sourceChannel == 'TOPCV')].hired"))
                .containsExactly(1);

        String ttf = body(mvc.perform(get(BASE + "/reports/time-to-fill").with(as(w.user())))
                .andExpect(status().isOk()));
        assertThat((Integer) JsonPath.read(ttf, "$.hires")).isEqualTo(1);
        assertThat(JsonPath.<Double>read(ttf, "$.avgDaysToFill")).isBetween(19.9, 20.1);
        assertThat(JsonPath.<List<String>>read(ttf, "$.timeInStage[*].stageType")).startsWith("NEW", "SCREENING");

        String rej = body(mvc.perform(get(BASE + "/reports/rejection-reasons").with(as(w.user())))
                .andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(rej, "$[*].reasonCode")).containsExactlyInAnyOrder("SKILLS", "EXPERIENCE");
        assertThat(JsonPath.<List<String>>read(rej, "$[?(@.reasonCode == 'SKILLS')].fromStageType"))
                .containsExactly("SCREENING");
        // without the report permission: 403
        TestUser other = FIX.user(w.tenant(), "noperm-" + UUID.randomUUID().toString().substring(0, 6) + "@t.local");
        mvc.perform(get(BASE + "/reports/funnel").with(as(other))).andExpect(status().isForbidden());
    }
}
