package vn.yourhrm.recruitment.candidates;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Candidates, applications and the pipeline (BRD 05 §4.4/§4.5): one profile per person with P3 under the candidate key
 * and blind indexes (BR-REC-020/021/023), intake with knock-out flags (BR-REC-026/028), pipeline templates
 * (BR-REC-027), stage moves with reason codes and bulk (BR-REC-029), stage history (BR-REC-031), visibility and
 * compensation masking (BR-REC-032), accent-insensitive search (NFR-REC-010).
 */
class CandidatePipelineIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";

    static final String[] RECRUITER = {RecruitmentPermissions.CANDIDATE_VIEW, RecruitmentPermissions.CANDIDATE_MANAGE,
            RecruitmentPermissions.APPLICATION_VIEW, RecruitmentPermissions.APPLICATION_MANAGE,
            RecruitmentPermissions.PIPELINE_CONFIG_VIEW, RecruitmentPermissions.PIPELINE_CONFIG_MANAGE};

    record World(UUID tenant, UUID le, OrgUnit unit, TestUser recruiter, UUID requisition, UUID opening) {
    }

    World world(String slug, String questions) {
        UUID tenant = FIX.tenant(slug);
        UUID le = FIX.legalEntity(tenant, "LE1");
        OrgUnit unit = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        UUID role = FIX.role(tenant, "REC_RECRUITER", false, RECRUITER);
        TestUser recruiter = FIX.user(tenant, "rec-" + tenant.toString().substring(24) + "@test.local");
        FIX.assign(recruiter, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID req = RecFixtures.requisition(ADMIN, tenant, le, unit.id(), null);
        UUID opening = RecFixtures.opening(ADMIN, tenant, req, "Kỹ sư phần mềm", questions);
        return new World(tenant, le, unit, recruiter, req, opening);
    }

    TestUser userWith(World w, String code, String scope, List<UUID> scopeIds, String... permissions) {
        UUID role = FIX.role(w.tenant(), code, false, permissions);
        TestUser u = FIX.user(w.tenant(), code.toLowerCase() + "-" + UUID.randomUUID().toString().substring(0, 8)
                + "@test.local");
        FIX.assign(u, role, scope, scopeIds, true, TestFixtures.EPOCH, null);
        return u;
    }

    ResultActions postJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions putJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(put(BASE + path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    String apply(World w, UUID opening, String candidateJson, String answers) throws Exception {
        return body(postJson(w.recruiter(), "/applications", """
                {"openingId":"%s","sourceChannel":"MANUAL","candidate":%s%s}""".formatted(opening, candidateJson,
                answers == null ? "" : ",\"screeningAnswers\":" + answers)).andExpect(status().isCreated()));
    }

    UUID stageId(World w, UUID opening, String code) throws Exception {
        String pipeline = body(mvc.perform(get(BASE + "/openings/" + opening + "/pipeline").with(as(w.recruiter())))
                .andExpect(status().isOk()));
        List<String> ids = JsonPath.read(pipeline, "$[?(@.code == '" + code + "')].id");
        return UUID.fromString(ids.getFirst());
    }

    // ============================================================================================ tests

    @Test
    void defaultPipelineIsCreatedOnFirstUseAndCustomTemplatesNeedTheRequiredStages() throws Exception {
        World w = world("rec-pipe-tpl", null);
        mvc.perform(get(BASE + "/pipeline-templates").with(as(w.recruiter()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("DEFAULT"))
                .andExpect(jsonPath("$[0].isDefault").value(true))
                .andExpect(jsonPath("$[0].stages.length()").value(8));

        postJson(w.recruiter(), "/pipeline-templates", """
                {"code":"TECH","name":"Kỹ thuật","stages":[{"code":"NEW","nameVi":"Mới","stageType":"NEW"}]}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("required-stages"));
        String created = body(postJson(w.recruiter(), "/pipeline-templates", """
                {"code":"TECH","name":"Kỹ thuật","isDefault":true,"stages":[
                  {"code":"NEW","nameVi":"Mới","stageType":"NEW"},
                  {"code":"TEST","nameVi":"Bài test","stageType":"ASSESSMENT"},
                  {"code":"HIRED","nameVi":"Đã tuyển","stageType":"HIRED"},
                  {"code":"REJECTED","nameVi":"Loại","stageType":"REJECTED"},
                  {"code":"WITHDRAWN","nameVi":"Rút","stageType":"WITHDRAWN"}]}""")
                .andExpect(status().isCreated()));
        UUID tech = UUID.fromString(JsonPath.read(created, "$.id"));
        // only one default
        assertThat(ADMIN.queryForObject("select count(*) from rec.pipeline_template where tenant_id = ? and is_default",
                Integer.class, w.tenant())).isEqualTo(1);
        // the opening has no template: it follows the default (now TECH); a stage added to the opening only
        postJson(w.recruiter(), "/openings/" + w.opening() + "/stages", """
                {"code":"CASE","nameVi":"Phỏng vấn tình huống","stageType":"INTERVIEW","seq":25}""")
                .andExpect(status().isOk());
        String pipeline = body(mvc.perform(get(BASE + "/openings/" + w.opening() + "/pipeline").with(as(w.recruiter())))
                .andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(pipeline, "$[*].code"))
                .containsExactly("NEW", "TEST", "CASE", "HIRED", "REJECTED", "WITHDRAWN");
        // the last active REJECTED stage cannot be deactivated
        UUID rejected = UUID.fromString(JsonPath.<List<String>>read(body(mvc.perform(get(BASE + "/pipeline-templates/"
                + tech).with(as(w.recruiter())))), "$.stages[?(@.code == 'REJECTED')].id").getFirst());
        putJson(w.recruiter(), "/pipeline-stages/" + rejected, """
                {"active":false,"version":0}""").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("required-stage"));
    }

    @Test
    void intakeCreatesTheCandidateWithEncryptedContactsAndFlagsKnockouts() throws Exception {
        World w = world("rec-intake", """
                [{"code":"WORK_PERMIT","type":"YES_NO","required":true,"knockout_answer":false},
                 {"code":"YEARS","type":"NUMBER","knockout_min":3},
                 {"code":"MOTIVATION","type":"TEXT"}]""");
        String candidate = """
                {"familyName":"Nguyễn","middleName":"Văn","givenName":"Đức","birthDate":"1995-04-01",
                 "email":"Duc.Nguyen@Example.com","phone":"0912 345 678","address":"12 Lê Lợi, Q1",
                 "skills":["java","sql"],"expectedSalaryAmount":30000000,"expectedSalaryBasis":"GROSS"}""";
        // the recruiter has no compensation permission: expected salary refused
        postJson(w.recruiter(), "/applications", """
                {"openingId":"%s","candidate":%s,"screeningAnswers":{"WORK_PERMIT":true}}"""
                .formatted(w.opening(), candidate)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("compensation-not-allowed"));
        String noSalary = candidate.replace("\"expectedSalaryAmount\":30000000,\"expectedSalaryBasis\":\"GROSS\"",
                "\"tags\":[\"hot\"]");
        // a required question unanswered (nothing is stored)
        postJson(w.recruiter(), "/applications", """
                {"openingId":"%s","candidate":%s}""".formatted(w.opening(), noSalary))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("screening-answer-required"));
        String r = apply(w, w.opening(), noSalary, """
                {"WORK_PERMIT":"có","YEARS":2,"MOTIVATION":"Thích Java"}""");
        UUID candidateId = UUID.fromString(JsonPath.read(r, "$.candidateId"));
        UUID applicationId = UUID.fromString(JsonPath.read(r, "$.applicationId"));
        assertThat((Boolean) JsonPath.read(r, "$.candidateCreated")).isTrue();
        assertThat((Boolean) JsonPath.read(r, "$.candidateReused")).isFalse();   // D-rec-r5-dev1-03
        assertThat((Boolean) JsonPath.read(r, "$.knockoutFlag")).isTrue();       // YEARS < 3: flagged, not rejected
        assertThat(JsonPath.<List<String>>read(r, "$.knockoutCodes")).containsExactly("YEARS");

        Map<String, Object> row = ADMIN.queryForMap("select * from rec.candidate where id = ?", candidateId);
        assertThat(row.get("full_name")).isEqualTo("Nguyễn Văn Đức");
        assertThat(new String((byte[]) row.get("email_enc"), java.nio.charset.StandardCharsets.ISO_8859_1))
                .doesNotContain("example.com");
        assertThat(row.get("email_bidx")).isNotNull();
        assertThat(row.get("phone_last4")).isEqualTo("5678");
        Map<String, Object> app = ADMIN.queryForMap("select * from rec.application where id = ?", applicationId);
        assertThat(app.get("status")).isEqualTo("ACTIVE");
        assertThat(app.get("knockout_flag")).isEqualTo(true);
        assertThat(ADMIN.queryForObject("select count(*) from rec.stage_history where application_id = ?",
                Integer.class, applicationId)).isEqualTo(1);

        // masked view; the reveal needs view_sensitive and is audited
        mvc.perform(get(BASE + "/candidates/" + candidateId).with(as(w.recruiter()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.emailMasked").value("•••@•••"))
                .andExpect(jsonPath("$.phoneMasked").value("••••5678"))
                .andExpect(jsonPath("$.tags[0]").value("hot"));
        mvc.perform(get(BASE + "/candidates/" + candidateId + "/contact").with(as(w.recruiter())))
                .andExpect(status().isForbidden());
        TestUser hr = userWith(w, "REC_SENSITIVE", "TENANT", List.of(), RecruitmentPermissions.CANDIDATE_VIEW_SENSITIVE);
        mvc.perform(get(BASE + "/candidates/" + candidateId + "/contact").with(as(hr))).andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("duc.nguyen@example.com"))
                .andExpect(jsonPath("$.phone").value("+84912345678"))
                .andExpect(jsonPath("$.address").value("12 Lê Lợi, Q1"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'READ_SENSITIVE'
                   and object_id = ?""", Integer.class, w.tenant(), candidateId)).isEqualTo(1);

        // the same person applying again: 409; to another opening: the profile is re-used (same e-mail)
        postJson(w.recruiter(), "/applications", """
                {"openingId":"%s","candidateId":"%s","screeningAnswers":{"WORK_PERMIT":true}}"""
                .formatted(w.opening(), candidateId)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already-applied"));
        UUID other = RecFixtures.opening(ADMIN, w.tenant(), w.requisition(), "Kiểm thử viên", null);
        String again = apply(w, other, """
                {"fullName":"Duc Nguyen","email":"Duc.NGUYEN@example.com"}""", null);
        assertThat(JsonPath.<String>read(again, "$.candidateId")).isEqualTo(candidateId.toString());
        assertThat((Boolean) JsonPath.read(again, "$.candidateCreated")).isFalse();
        // D-rec-r5-dev1-03: the e-mail match is reported; the submitted name did not overwrite the profile
        assertThat((Boolean) JsonPath.read(again, "$.candidateReused")).isTrue();
        assertThat(ADMIN.queryForObject("select full_name from rec.candidate where id = ?", String.class, candidateId))
                .isEqualTo("Nguyễn Văn Đức");

        // a manual duplicate by e-mail is refused; by phone + similar name it is reported
        postJson(w.recruiter(), "/candidates", """
                {"fullName":"Đức","email":"DUC.NGUYEN@example.com"}""").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("duplicate-candidate"))
                .andExpect(jsonPath("$.candidateId").value(candidateId.toString()));
        String dup = body(postJson(w.recruiter(), "/candidates", """
                {"fullName":"Nguyen Van Duc","birthDate":"1995-04-01","phone":"+84 912345678"}""")
                .andExpect(status().isCreated()));
        assertThat(JsonPath.<List<String>>read(dup, "$.possibleDuplicates[0].matchedOn"))
                .containsExactlyInAnyOrder("PHONE", "NAME_DOB");

        // accent-insensitive search (NFR-REC-010), exact phone search through the blind index
        String found = body(mvc.perform(get(BASE + "/candidates").param("q", "nguyen van duc").with(as(w.recruiter())))
                .andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(found, "$.items[*].id")).contains(candidateId.toString());
        String byPhone = body(mvc.perform(get(BASE + "/candidates").param("q", "0912345678")
                .with(as(w.recruiter()))).andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(byPhone, "$.items[*].id")).hasSize(2);
        String bySkill = body(mvc.perform(get(BASE + "/candidates").param("skills", "java")
                .with(as(w.recruiter()))).andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(bySkill, "$.items[*].id")).containsExactly(candidateId.toString());
    }

    @Test
    void stageMovesNeedReasonCodesForRejectionAndAreRecordedInTheHistory() throws Exception {
        World w = world("rec-moves", null);
        String a1 = apply(w, w.opening(), """
                {"fullName":"Trần Thị Bích","email":"bich@example.com"}""", null);
        UUID app1 = UUID.fromString(JsonPath.read(a1, "$.applicationId"));
        UUID candidate1 = UUID.fromString(JsonPath.read(a1, "$.candidateId"));
        UUID screening = stageId(w, w.opening(), "SCREENING");
        UUID offer = stageId(w, w.opening(), "OFFER");
        UUID hired = stageId(w, w.opening(), "HIRED");

        postJson(w.recruiter(), "/applications/" + app1 + "/move", """
                {"stageId":"%s","version":0}""".formatted(screening)).andExpect(status().isOk())
                .andExpect(jsonPath("$.stage.code").value("SCREENING"))
                .andExpect(jsonPath("$.status").value("ACTIVE"));
        // stale version
        postJson(w.recruiter(), "/applications/" + app1 + "/move", """
                {"stageId":"%s","version":0}""".formatted(offer)).andExpect(status().isConflict());
        // HIRED only through the hand-off
        postJson(w.recruiter(), "/applications/" + app1 + "/move", """
                {"stageId":"%s"}""".formatted(hired)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("use-dedicated-action"));
        // identity document only from the offer stage (BR-REC-021)
        putJson(w.recruiter(), "/candidates/" + candidate1 + "/identity-document", """
                {"type":"CCCD","number":"001 095 012345","version":0}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("id-doc-before-offer"));
        postJson(w.recruiter(), "/applications/" + app1 + "/move", """
                {"stageId":"%s"}""".formatted(offer)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OFFERED"));
        putJson(w.recruiter(), "/candidates/" + candidate1 + "/identity-document", """
                {"type":"CCCD","number":"001 095 012345","version":0}""").andExpect(status().isOk())
                .andExpect(jsonPath("$.idDocMasked").value("••••2345"));

        // rejection needs a configured reason
        postJson(w.recruiter(), "/applications/" + app1 + "/reject", """
                {"reasonCode":"BECAUSE"}""").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-reason-code"));
        postJson(w.recruiter(), "/applications/" + app1 + "/reject", """
                {"reasonCode":"SALARY"}""").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.decidedBy").value(w.recruiter().userId().toString()));
        postJson(w.recruiter(), "/applications/" + app1 + "/move", """
                {"stageId":"%s"}""".formatted(screening)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("application-closed"));
        String history = body(mvc.perform(get(BASE + "/applications/" + app1 + "/history").with(as(w.recruiter())))
                .andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(history, "$[*].toStatus"))
                .containsExactly("ACTIVE", "ACTIVE", "OFFERED", "REJECTED");
        assertThat(JsonPath.<List<String>>read(history, "$[*].toStage.code"))
                .containsExactly("NEW", "SCREENING", "OFFER", "REJECTED");
        assertThat(JsonPath.<String>read(history, "$[3].reasonCode")).isEqualTo("SALARY");
        assertThat(JsonPath.<Object>read(history, "$[3].secondsInStage")).isNull();
        // stage_history is append-only
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.update(
                "update rec.stage_history set reason_code = 'X' where application_id = ?", app1))
                .hasMessageContaining("append-only");

        // a tenant reason list replaces the built-in one
        putJson(w.recruiter(), "/reason-codes", """
                {"kind":"WITHDRAWAL","code":"RELOCATED","nameVi":"Chuyển nơi ở"}""").andExpect(status().isOk());
        mvc.perform(get(BASE + "/reason-codes").param("kind", "WITHDRAWAL").with(as(w.recruiter())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));

        // bulk: two moved, one rejected application fails on its own
        UUID app2 = UUID.fromString(JsonPath.read(apply(w, w.opening(), """
                {"fullName":"Lê Văn An","email":"an@example.com"}""", null), "$.applicationId"));
        UUID app3 = UUID.fromString(JsonPath.read(apply(w, w.opening(), """
                {"fullName":"Phạm Thu Hà","email":"ha@example.com"}""", null), "$.applicationId"));
        String bulk = body(postJson(w.recruiter(), "/applications/bulk", """
                {"action":"WITHDRAW","applicationIds":["%s","%s","%s"],"reasonCode":"RELOCATED"}"""
                .formatted(app2, app3, app1)).andExpect(status().isOk()));
        assertThat((Integer) JsonPath.read(bulk, "$.succeeded")).isEqualTo(2);
        assertThat(JsonPath.<List<String>>read(bulk, "$.items[?(@.ok == false)].errorCode"))
                .containsExactly("application-closed");
        assertThat(ADMIN.queryForObject("""
                select count(*) from rec.stage_history where application_id in (?, ?) and is_bulk
                   and reason_code = 'RELOCATED'""", Integer.class, app2, app3)).isEqualTo(2);
    }

    @Test
    void hiringManagersSeeOnlyAssignedOpeningsAndCompensationIsMasked() throws Exception {
        World w = world("rec-visibility", null);
        UUID otherLe = FIX.legalEntity(w.tenant(), "LE2");
        OrgUnit otherUnit = FIX.orgUnit(w.tenant(), "U2", null, otherLe, null, TestFixtures.EPOCH, null);
        UUID otherReq = RecFixtures.requisition(ADMIN, w.tenant(), otherLe, otherUnit.id(), null);
        UUID otherOpening = RecFixtures.opening(ADMIN, w.tenant(), otherReq, "Kế toán", null);
        UUID app1 = UUID.fromString(JsonPath.read(apply(w, w.opening(), """
                {"fullName":"Võ Minh Khôi","email":"khoi@example.com"}""", null), "$.applicationId"));
        UUID app2 = UUID.fromString(JsonPath.read(apply(w, otherOpening, """
                {"fullName":"Đặng Hồng Nhung","email":"nhung@example.com"}""", null), "$.applicationId"));

        // LE-scoped recruiter of LE2 sees only LE2's application
        TestUser le2 = userWith(w, "REC_LE2", "LEGAL_ENTITY", List.of(otherLe), RecruitmentPermissions.APPLICATION_VIEW);
        String list = body(mvc.perform(get(BASE + "/applications").with(as(le2))).andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(list, "$.items[*].id")).containsExactly(app2.toString());
        mvc.perform(get(BASE + "/applications/" + app1).with(as(le2))).andExpect(status().isNotFound());

        // a hiring manager on the first opening's team
        TestUser hm = userWith(w, "REC_HM", "TENANT", List.of(), RecruitmentPermissions.APPLICATION_VIEW_ASSIGNED);
        mvc.perform(get(BASE + "/applications").with(as(hm))).andExpect(status().isForbidden());
        String none = body(mvc.perform(get(BASE + "/assigned/applications").with(as(hm))).andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(none, "$.items")).isEmpty();
        RecFixtures.hiringTeam(ADMIN, w.opening(), hm.userId());
        String mine = body(mvc.perform(get(BASE + "/assigned/applications").with(as(hm))).andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(mine, "$.items[*].id")).containsExactly(app1.toString());
        mvc.perform(get(BASE + "/assigned/applications/" + app2).with(as(hm))).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/assigned/applications/" + app1 + "/history").with(as(hm)))
                .andExpect(status().isOk());

        // compensation: masked without rec.compensation.view
        TestUser comp = userWith(w, "REC_COMP", "TENANT", List.of(), RecruitmentPermissions.CANDIDATE_VIEW,
                RecruitmentPermissions.CANDIDATE_MANAGE, RecruitmentPermissions.COMPENSATION_VIEW);
        String c = body(postJson(comp, "/candidates", """
                {"fullName":"Hoàng Gia Bảo","expectedSalaryAmount":25000000,"expectedSalaryBasis":"NET"}""")
                .andExpect(status().isCreated()));
        UUID cand = UUID.fromString(JsonPath.read(c, "$.candidate.id"));
        mvc.perform(get(BASE + "/candidates/" + cand).with(as(comp))).andExpect(status().isOk())
                .andExpect(jsonPath("$.expectedSalaryAmount").value(25000000))
                .andExpect(jsonPath("$.compensationMasked").value(false));
        mvc.perform(get(BASE + "/candidates/" + cand).with(as(w.recruiter()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.expectedSalaryAmount").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.compensationMasked").value(true));
    }
}
