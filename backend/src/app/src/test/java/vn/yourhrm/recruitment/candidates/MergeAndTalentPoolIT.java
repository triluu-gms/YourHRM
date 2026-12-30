package vn.yourhrm.recruitment.candidates;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/** Human-confirmed, reversible merge (BR-REC-023, RK-06) and consent-gated talent pools (BR-REC-024). */
class MergeAndTalentPoolIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";

    record World(UUID tenant, TestUser user, UUID opening, UUID opening2) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID le = FIX.legalEntity(tenant, "LE1");
        OrgUnit unit = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        UUID role = FIX.role(tenant, "REC_ALL", false, RecruitmentPermissions.CANDIDATE_VIEW,
                RecruitmentPermissions.CANDIDATE_MANAGE, RecruitmentPermissions.CANDIDATE_MERGE,
                RecruitmentPermissions.APPLICATION_VIEW, RecruitmentPermissions.APPLICATION_MANAGE,
                RecruitmentPermissions.TALENT_POOL_VIEW, RecruitmentPermissions.TALENT_POOL_MANAGE);
        TestUser u = FIX.user(tenant, "m-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(u, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID req = RecFixtures.requisition(ADMIN, tenant, le, unit.id(), null);
        return new World(tenant, u, RecFixtures.opening(ADMIN, tenant, req, "Lập trình viên", null),
                RecFixtures.opening(ADMIN, tenant, req, "Kiểm thử", null));
    }

    ResultActions postJson(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    void consent(UUID tenant, UUID candidate) {
        ADMIN.update("""
                insert into saas.consent_record (tenant_id, subject_type, subject_id, purpose_code, notice_version,
                       status, channel, given_at)
                values (?, 'CANDIDATE', ?, 'rec.talent_pool', '1', 'GIVEN', 'WEB', now() - interval '1 hour')""",
                tenant, candidate);
    }

    @Test
    void aMergeMovesTheApplicationsAndCanBeReverted() throws Exception {
        World w = world("rec-merge");
        String a = body(postJson(w.user(), "/applications", """
                {"openingId":"%s","candidate":{"fullName":"Bùi Quang Huy","birthDate":"1990-01-02","phone":"0901111222"}}"""
                .formatted(w.opening())).andExpect(status().isCreated()));
        UUID survivor = UUID.fromString(JsonPath.read(a, "$.candidateId"));
        String b = body(postJson(w.user(), "/applications", """
                {"openingId":"%s","candidate":{"fullName":"Bui Quang Huy","birthDate":"1990-01-02","email":"huy@example.com"}}"""
                .formatted(w.opening2())).andExpect(status().isCreated()));
        UUID dup = UUID.fromString(JsonPath.read(b, "$.candidateId"));
        UUID dupApp = UUID.fromString(JsonPath.read(b, "$.applicationId"));
        assertThat(JsonPath.<List<String>>read(b, "$.possibleDuplicates[*].candidateId")).contains(survivor.toString());

        String merged = body(postJson(w.user(), "/candidates/" + survivor + "/merge", """
                {"mergedId":"%s"}""".formatted(dup)).andExpect(status().isOk()));
        UUID mergeId = UUID.fromString(JsonPath.read(merged, "$.id"));
        assertThat(JsonPath.<List<String>>read(merged, "$.movedApplicationIds")).containsExactly(dupApp.toString());
        assertThat(JsonPath.<List<String>>read(merged, "$.matchReasons")).containsExactly("NAME_DOB");
        assertThat(ADMIN.queryForObject("select candidate_id from rec.application where id = ?", UUID.class, dupApp))
                .isEqualTo(survivor);
        mvc.perform(get(BASE + "/candidates/" + dup).with(as(w.user()))).andExpect(jsonPath("$.status").value("MERGED"))
                .andExpect(jsonPath("$.mergedIntoId").value(survivor.toString()));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'MERGE' and object_id = ?""",
                Integer.class, w.tenant(), survivor)).isEqualTo(1);
        // a merged profile cannot be merged again
        postJson(w.user(), "/candidates/" + survivor + "/merge", """
                {"mergedId":"%s"}""".formatted(dup)).andExpect(status().isConflict());

        postJson(w.user(), "/candidates/merges/" + mergeId + "/revert", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.revertedBy").value(w.user().userId().toString()));
        assertThat(ADMIN.queryForObject("select candidate_id from rec.application where id = ?", UUID.class, dupApp))
                .isEqualTo(dup);
        assertThat(ADMIN.queryForObject("select status from rec.candidate where id = ?", String.class, dup))
                .isEqualTo("ACTIVE");

        // both applied to the same opening: refused
        postJson(w.user(), "/applications", """
                {"openingId":"%s","candidateId":"%s"}""".formatted(w.opening(), dup)).andExpect(status().isCreated());
        postJson(w.user(), "/candidates/" + survivor + "/merge", """
                {"mergedId":"%s"}""".formatted(dup)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("conflicting-applications"));
    }

    @Test
    void talentPoolsNeedAValidTalentPoolConsent() throws Exception {
        World w = world("rec-pool");
        UUID c1 = UUID.fromString(JsonPath.read(body(postJson(w.user(), "/candidates", """
                {"fullName":"Ngô Thanh Tâm","skills":["java"]}""").andExpect(status().isCreated())), "$.candidate.id"));
        UUID c2 = UUID.fromString(JsonPath.read(body(postJson(w.user(), "/candidates", """
                {"fullName":"Đinh Mai Lan","skills":["sql"]}""").andExpect(status().isCreated())), "$.candidate.id"));
        UUID pool = UUID.fromString(JsonPath.read(body(postJson(w.user(), "/talent-pools", """
                {"code":"JAVA","nameVi":"Ứng viên Java"}""").andExpect(status().isCreated())), "$.id"));

        postJson(w.user(), "/talent-pools/" + pool + "/members", """
                {"candidateId":"%s"}""".formatted(c1)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("talent-pool-consent-required"));
        consent(w.tenant(), c1);
        consent(w.tenant(), c2);
        postJson(w.user(), "/talent-pools/" + pool + "/members", """
                {"candidateId":"%s","tags":["senior"]}""".formatted(c1)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.consentValid").value(true));
        postJson(w.user(), "/talent-pools/" + pool + "/members", """
                {"candidateId":"%s"}""".formatted(c2)).andExpect(status().isCreated());
        String bySkill = body(mvc.perform(get(BASE + "/talent-pools/" + pool + "/members").param("skills", "java")
                .with(as(w.user()))).andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(bySkill, "$[*].candidateId")).containsExactly(c1.toString());

        // c2 withdraws: hidden from the pool, cannot be invited
        ADMIN.update("""
                update saas.consent_record set status = 'WITHDRAWN', withdrawn_at = now() - interval '1 minute'
                 where subject_id = ?""", c2);
        String visible = body(mvc.perform(get(BASE + "/talent-pools/" + pool + "/members").with(as(w.user())))
                .andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(visible, "$[*].candidateId")).containsExactly(c1.toString());
        String lapsed = body(mvc.perform(get(BASE + "/talent-pools/" + pool + "/members")
                .param("includeLapsed", "true").with(as(w.user()))).andExpect(status().isOk()));
        assertThat(JsonPath.<List<Boolean>>read(lapsed, "$[*].consentValid")).containsExactlyInAnyOrder(true, false);
        postJson(w.user(), "/applications", """
                {"openingId":"%s","candidateId":"%s","sourceChannel":"TALENT_POOL"}""".formatted(w.opening(), c2))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("talent-pool-consent-required"));
        postJson(w.user(), "/applications", """
                {"openingId":"%s","candidateId":"%s","sourceChannel":"TALENT_POOL"}""".formatted(w.opening(), c1))
                .andExpect(status().isCreated());
        mvc.perform(delete(BASE + "/talent-pools/" + pool + "/members/" + c2).with(as(w.user())))
                .andExpect(status().isNoContent());
        mvc.perform(get(BASE + "/talent-pools").with(as(w.user()))).andExpect(jsonPath("$[0].memberCount").value(1));
    }
}
