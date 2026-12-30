package vn.yourhrm.recruitment.planning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.recruitment.planning.PlanningWorld.BASE;
import static vn.yourhrm.recruitment.planning.PlanningWorld.as;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.opening.JobBoardConnector.ImportedApplication;
import vn.yourhrm.recruitment.internal.opening.StubJobBoardConnector;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Career site and internal job board (BR-REC-014, 015, 017; NFR-REC-002/003): published jobs only, JSON-LD and
 * sitemap, apply with CAPTCHA, consent, CV type / size check and rate limit, the candidate written with encrypted
 * contacts, internal applications from ESS (SELF scope) and the import of board applications.
 */
class CareerSiteIT extends IntegrationTest {

    static final byte[] PDF = "%PDF-1.4\n1 0 obj << >> endobj\n%%EOF".getBytes(StandardCharsets.US_ASCII);

    ResultActions send(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(u)).contentType(MediaType.APPLICATION_JSON)
                .content(json == null ? "{}" : json));
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id"));
    }

    /** An OPEN opening of an approved requisition, posted to {@code channel}. */
    UUID postedOpening(PlanningWorld w, UUID req, String extra, String channel) throws Exception {
        UUID o = id(send(w.planner(), "/openings", """
                {"requisitionId":"%s","vacancies":1%s}""".formatted(req, extra)).andExpect(status().isCreated()));
        send(w.planner(), "/openings/" + o + "/open", null).andExpect(status().isOk());
        UUID p = id(send(w.planner(), "/openings/" + o + "/postings", "{\"channel\":\"" + channel + "\"}")
                .andExpect(status().isCreated()));
        send(w.planner(), "/postings/" + p + "/publish", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"));
        return o;
    }

    UUID approvedRequisition(PlanningWorld w, int vacancies) throws Exception {
        UUID req = id(send(w.planner(), "/requisitions", """
                {"legalEntityId":"%s","orgUnitId":"%s","positionId":"%s","gradeId":"%s","vacancies":%d,
                 "reason":"NEW","targetStartDate":"2027-03-01","salaryMin":22000000,"salaryMax":28000000}"""
                .formatted(w.le(), w.unit().id(), UUID.randomUUID(), w.grade(), vacancies))
                .andExpect(status().isCreated()));
        send(w.planner(), "/requisitions/" + req + "/submit", null).andExpect(status().isOk());
        PlanningWorld.decide(mvc, ADMIN, w.manager(), req, "APPROVE");
        return req;
    }

    ResultActions apply(TestUser site, UUID opening, String form, byte[] cv) throws Exception {
        var b = multipart(BASE + "/career-site/jobs/" + opening + "/apply")
                .file(new MockMultipartFile("application", "", MediaType.APPLICATION_JSON_VALUE,
                        form.getBytes(StandardCharsets.UTF_8)));
        if (cv != null) {
            b = b.file(new MockMultipartFile("cv", "cv.pdf", "application/pdf", cv));
        }
        return mvc.perform(b.with(as(site)));
    }

    static String form(String email, boolean consent, String captcha, String answer) {
        return """
                {"familyName":"Nguyễn","givenName":"An","fullName":"Nguyễn Văn An","email":"%s","phone":"0912 345 678",
                 "consent":%s,"consentNoticeVersion":"2026-01","captchaToken":"%s",
                 "screeningAnswers":[{"code":"RELOCATE","answer":"%s"}]}""".formatted(email, consent, captcha, answer);
    }

    @Test
    void theCareerSiteListsPublishedJobsAndTakesApplications() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-site");
        TestUser site = w.userWith(FIX, "TENANT", List.of(), RecruitmentPermissions.CAREER_SITE_SERVE);
        UUID req = approvedRequisition(w, 3);
        UUID pub = postedOpening(w, req, """
                ,"titleVi":"Lập trình viên Java","jdVi":"Xây dựng hệ thống HRM","salaryDisplay":"SHOW_RANGE",
                 "screeningQuestions":[{"code":"RELOCATE","type":"YES_NO","textVi":"Bạn có thể chuyển nơi làm việc?",
                 "knockoutAnswer":"NO","required":true}]""", "CAREER_SITE");
        UUID internal = postedOpening(w, req, ",\"titleVi\":\"Kế toán nội bộ\",\"visibility\":\"INTERNAL\"",
                "INTERNAL_BOARD");
        // an open opening without a career-site posting is not listed
        id(send(w.planner(), "/openings", "{\"requisitionId\":\"%s\",\"titleVi\":\"Chưa đăng\",\"vacancies\":1}"
                .formatted(req)).andExpect(status().isCreated()));

        mvc.perform(get(BASE + "/career-site/jobs").with(as(site))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(pub.toString()))
                .andExpect(jsonPath("$[0].salaryText").value(containsString("22.000.000")))
                .andExpect(jsonPath("$[0].orgUnitName").isNotEmpty());
        mvc.perform(get(BASE + "/career-site/jobs").param("q", "kế toán").with(as(site)))
                .andExpect(jsonPath("$.length()").value(0));
        // accent- and case-insensitive (NFR-REC-010)
        mvc.perform(get(BASE + "/career-site/jobs").param("q", "LAP TRINH").with(as(site)))
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(pub.toString()));
        mvc.perform(get(BASE + "/career-site/jobs").param("q", "he thong hrm").with(as(site)))
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get(BASE + "/career-site/jobs/" + pub).with(as(site))).andExpect(status().isOk())
                .andExpect(jsonPath("$.jsonLd['@type']").value("JobPosting"))
                .andExpect(jsonPath("$.jsonLd.baseSalary.value.minValue").value(22000000))
                .andExpect(jsonPath("$.screeningQuestions[0].code").value("RELOCATE"))
                .andExpect(jsonPath("$.screeningQuestions[0].knockoutAnswer").doesNotExist())
                .andExpect(jsonPath("$.screeningQuestions[0].required").value(true))
                .andExpect(jsonPath("$.jdVi").value("Xây dựng hệ thống HRM"));
        mvc.perform(get(BASE + "/career-site/jobs/" + internal).with(as(site))).andExpect(status().isNotFound());
        mvc.perform(get(BASE + "/career-site/sitemap.xml").param("baseUrl", "https://acme.careers.yourhrm.vn/")
                        .with(as(site))).andExpect(status().isOk())
                .andExpect(content().string(containsString("https://acme.careers.yourhrm.vn/jobs/" + pub)))
                .andExpect(content().string(org.hamcrest.Matchers.not(containsString(internal.toString()))));
        // the planner (no serve permission) cannot call the career-site API as such
        mvc.perform(get(BASE + "/career-site/jobs").with(as(w.manager()))).andExpect(status().isForbidden());

        // NFR-REC-003: CAPTCHA, consent, CV type
        apply(site, pub, form("an@example.com", true, "fail", "YES"), PDF).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("captcha-failed"));
        apply(site, pub, form("an@example.com", false, "ok", "YES"), PDF).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("consent-required"));
        apply(site, pub, form("an@example.com", true, "ok", "YES"), "MZ not a cv".getBytes())
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("cv-type-not-allowed"));
        UUID application = UUID.fromString(JsonPath.read(apply(site, pub, form("An@Example.com ", true, "ok", "no"),
                PDF).andExpect(status().isCreated()).andExpect(jsonPath("$.duplicate").value(false))
                .andReturn().getResponse().getContentAsString(), "$.applicationId"));
        UUID candidate = ADMIN.queryForObject("select candidate_id from rec.application where id = ?", UUID.class,
                application);
        assertThat(ADMIN.queryForMap("""
                select source_channel, knockout_flag, is_internal, job_posting_id is not null as has_posting
                  from rec.application where id = ?""", application))
                .containsEntry("source_channel", "CAREER_SITE").containsEntry("knockout_flag", true)
                .containsEntry("is_internal", false).containsEntry("has_posting", true);
        assertThat(ADMIN.queryForMap("""
                select full_name, email_enc is not null as enc, email_bidx is not null as bidx, phone_last4,
                       source_channel
                  from rec.candidate where id = ?""", candidate))
                .containsEntry("full_name", "Nguyễn Văn An").containsEntry("enc", true).containsEntry("bidx", true)
                .containsEntry("phone_last4", "5678").containsEntry("source_channel", "CAREER_SITE");
        assertThat(ADMIN.queryForObject("""
                select cached_status from rec.candidate_consent_ref
                 where candidate_id = ? and purpose_code = 'APPLICATION_PROCESSING'""", String.class, candidate))
                .isEqualTo("PENDING");
        // the same e-mail (other case) is the same candidate: a second application to the opening is a duplicate
        apply(site, pub, form("an@example.com", true, "ok", "YES"), PDF).andExpect(status().isCreated())
                .andExpect(jsonPath("$.duplicate").value(true))
                .andExpect(jsonPath("$.applicationId").value(application.toString()));
        assertThat(ADMIN.queryForObject("select count(*) from rec.candidate where tenant_id = ?", Integer.class,
                w.tenant())).isEqualTo(1);
        // rate limit: 5 counted attempts per client and opening in the window (consent, CV, 2 applications so far)
        apply(site, pub, form("an@example.com", true, "ok", "YES"), PDF).andExpect(status().isCreated());
        apply(site, pub, form("an@example.com", true, "ok", "YES"), PDF).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("rate-limited"));
    }

    /** The DPO publishes notice v1 of a Recruitment purpose in the SaaS registry. */
    void publishNotice(TestUser dpo, String purpose) throws Exception {
        String notice = mvc.perform(post("/api/v1/saas/privacy/consent-purposes/" + purpose + "/notices")
                        .with(as(dpo)).contentType(MediaType.APPLICATION_JSON).content("""
                {"titleVi":"Thông báo xử lý dữ liệu ứng viên","titleEn":"Candidate privacy notice",
                 "bodyVi":"Nội dung thông báo","bodyEn":"Notice text","validFrom":"2020-01-01"}"""))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        mvc.perform(post("/api/v1/saas/privacy/consent-notices/" + JsonPath.read(notice, "$.id") + "/publish")
                .with(as(dpo)).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
    }

    /**
     * BR-REC-059 / BR-REC-024 (P2C): the apply form shows the registry's notices; the candidate's consent is recorded
     * in the SaaS registry, which opens the talent pool; in the portal (PRIVACY link) the candidate withdraws it.
     */
    @Test
    void careerSiteConsentOpensTheTalentPoolAndThePortalWithdrawsIt() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-site-consent");
        TestUser site = w.userWith(FIX, "TENANT", List.of(), RecruitmentPermissions.CAREER_SITE_SERVE);
        TestUser dpo = w.userWith(FIX, "TENANT", List.of(), vn.yourhrm.saas.api.SaasPermissions.PRIVACY_VIEW,
                vn.yourhrm.saas.api.SaasPermissions.CONSENT_NOTICE_UPDATE);
        TestUser hr = w.userWith(FIX, "TENANT", List.of(), RecruitmentPermissions.TALENT_POOL_VIEW,
                RecruitmentPermissions.TALENT_POOL_MANAGE, RecruitmentPermissions.PRIVACY_VIEW,
                RecruitmentPermissions.PRIVACY_UPDATE, RecruitmentPermissions.CANDIDATE_VIEW);
        UUID req = approvedRequisition(w, 2);
        UUID pub = postedOpening(w, req, ",\"titleVi\":\"Chuyên viên tuyển dụng\"", "CAREER_SITE");

        // no notice published yet: the form has nothing to show, a consent cannot be recorded (stays PENDING)
        mvc.perform(get(BASE + "/career-site/consent-notices").with(as(site))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        publishNotice(dpo, "rec.application_processing");
        publishNotice(dpo, "rec.talent_pool");
        mvc.perform(get(BASE + "/career-site/consent-notices").with(as(site))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[?(@.purpose == 'TALENT_POOL')].version").value(org.hamcrest.Matchers.hasItem(1)))
                .andExpect(jsonPath("$[0].bodyVi").value("Nội dung thông báo"));

        String form = """
                {"fullName":"Phạm Thu Hà","email":"ha.pham@example.vn","consent":true,"consentNoticeVersion":"1",
                 "captchaToken":"ok","talentPoolConsent":true,"talentPoolNoticeVersion":"1"}""";
        UUID application = UUID.fromString(JsonPath.read(apply(site, pub, form, PDF).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.applicationId"));
        UUID candidate = ADMIN.queryForObject("select candidate_id from rec.application where id = ?", UUID.class,
                application);
        assertThat(ADMIN.queryForList("""
                select purpose_code || '=' || cached_status from rec.candidate_consent_ref
                 where candidate_id = ? and consent_record_id is not null order by purpose_code""", String.class,
                candidate)).containsExactly("APPLICATION_PROCESSING=GIVEN", "TALENT_POOL=GIVEN");
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.consent_record where tenant_id = ? and subject_type = 'CANDIDATE'
                   and subject_id = ? and status = 'GIVEN' and channel = 'CAREER_SITE'""", Integer.class, w.tenant(),
                candidate)).isEqualTo(2);
        mvc.perform(get(BASE + "/candidates/" + candidate + "/consents").with(as(hr)))
                .andExpect(jsonPath("$.TALENT_POOL").value(true));

        // the talent pool takes the candidate now
        UUID pool = id(send(hr, "/talent-pools", "{\"code\":\"TA\",\"nameVi\":\"Nguồn tuyển dụng\"}")
                .andExpect(status().isCreated()));
        send(hr, "/talent-pools/" + pool + "/members", "{\"candidateId\":\"" + candidate + "\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.consentValid").value(true));

        // a stale notice version is not recorded: another candidate's talent-pool consent stays PENDING
        String stale = """
                {"fullName":"Vũ Minh","email":"minh.vu@example.vn","consent":true,"consentNoticeVersion":"1",
                 "captchaToken":"ok","talentPoolConsent":true,"talentPoolNoticeVersion":"0"}""";
        UUID app2 = UUID.fromString(JsonPath.read(apply(site, pub, stale, PDF).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString(), "$.applicationId"));
        UUID other = ADMIN.queryForObject("select candidate_id from rec.application where id = ?", UUID.class, app2);
        assertThat(ADMIN.queryForObject("""
                select cached_status from rec.candidate_consent_ref where candidate_id = ?
                   and purpose_code = 'TALENT_POOL'""", String.class, other)).isEqualTo("PENDING");

        // the candidate portal (PRIVACY link sent by HR): live answers, then the candidate withdraws
        String link = JsonPath.read(send(hr, "/candidates/" + candidate + "/privacy/portal-link", null)
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(), "$.link");
        String listed = mvc.perform(post(BASE + "/portal/consents").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + link + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.consents[?(@.purpose == 'TALENT_POOL')].consented")
                        .value(org.hamcrest.Matchers.hasItem(true)))
                .andReturn().getResponse().getContentAsString();
        String session = JsonPath.read(listed, "$.session");
        mvc.perform(post(BASE + "/portal/consents/TALENT_POOL").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + session + "\",\"consent\":false}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.consents[?(@.purpose == 'TALENT_POOL')].consented")
                        .value(org.hamcrest.Matchers.hasItem(false)));
        mvc.perform(get(BASE + "/candidates/" + candidate + "/consents").with(as(hr)))
                .andExpect(jsonPath("$.TALENT_POOL").value(false));
        // and gives it again to the notice in effect; application processing is given on apply only
        mvc.perform(post(BASE + "/portal/consents/TALENT_POOL").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + session + "\",\"consent\":true,\"noticeVersion\":1}"))
                .andExpect(status().isOk());
        // SAAS-P2C-03: the registry records where the candidate decided (withdrawal and new consent: the portal)
        assertThat(ADMIN.queryForList("""
                select status || ' ' || channel || ' ' || coalesce(withdrawn_channel, '-') from saas.consent_record
                 where tenant_id = ? and subject_type = 'CANDIDATE' and subject_id = ?
                   and purpose_code = 'rec.talent_pool' order by given_at""", String.class, w.tenant(), candidate))
                .containsExactly("WITHDRAWN CAREER_SITE CANDIDATE_PORTAL", "GIVEN CANDIDATE_PORTAL -");
        mvc.perform(post(BASE + "/portal/consents/APPLICATION_PROCESSING").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"" + session + "\",\"consent\":true,\"noticeVersion\":1}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("purpose-given-on-apply"));
        mvc.perform(post(BASE + "/portal/consents").contentType(MediaType.APPLICATION_JSON)
                .content("{\"token\":\"forged\"}")).andExpect(status().isUnauthorized());
    }

    @Test
    void employeesApplyOnTheInternalBoardAndBoardApplicationsAreImported() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-board");
        UUID req = approvedRequisition(w, 3);
        UUID internal = postedOpening(w, req, ",\"titleVi\":\"Trưởng nhóm kế toán\",\"visibility\":\"INTERNAL\"",
                "INTERNAL_BOARD");
        UUID pub = postedOpening(w, req, ",\"titleVi\":\"Nhân viên kinh doanh\"", "TOPCV");

        PeopleFixtures people = new PeopleFixtures(ADMIN, FIX);
        UUID person = people.person(w.tenant(), "Trần", "Bình", LocalDate.parse("1992-05-01"));
        UUID employment = people.employment(w.tenant(), person, w.le(), "E-100", LocalDate.parse("2024-01-01"),
                "ACTIVE");
        TestUser employee = w.userWith(FIX, "SELF", List.of(), RecruitmentPermissions.INTERNAL_BOARD_SELF);
        ADMIN.update("update core.user_account set employment_id = ?, person_id = ? where id = ?", employment, person,
                employee.userId());

        mvc.perform(get(BASE + "/internal-board/jobs").with(as(employee))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(internal.toString()));
        var other = multipart(BASE + "/internal-board/jobs/" + internal + "/apply")
                .file(new MockMultipartFile("application", "", MediaType.APPLICATION_JSON_VALUE,
                        ("{\"employmentId\":\"" + UUID.randomUUID() + "\"}").getBytes(StandardCharsets.UTF_8)));
        mvc.perform(other.with(as(employee))).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("employment-not-own"));
        var own = multipart(BASE + "/internal-board/jobs/" + internal + "/apply")
                .file(new MockMultipartFile("application", "", MediaType.APPLICATION_JSON_VALUE,
                        ("{\"employmentId\":\"" + employment + "\"}").getBytes(StandardCharsets.UTF_8)));
        UUID application = UUID.fromString(JsonPath.read(mvc.perform(own.with(as(employee)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.applicationId"));
        assertThat(ADMIN.queryForMap("""
                select a.is_internal, a.internal_employment_id, a.source_channel, c.full_name
                  from rec.application a join rec.candidate c on c.tenant_id = a.tenant_id and c.id = a.candidate_id
                 where a.id = ?""", application))
                .containsEntry("is_internal", true).containsEntry("internal_employment_id", employment)
                .containsEntry("source_channel", "INTERNAL_BOARD");

        // BR-REC-017: the board's applications come in tagged with the board
        UUID topcv = ADMIN.queryForObject("select id from rec.job_posting where job_opening_id = ?", UUID.class, pub);
        String ext = ADMIN.queryForObject("select external_id from rec.job_posting where id = ?", String.class, topcv);
        StubJobBoardConnector.queue(w.tenant(), ext, List.of(
                new ImportedApplication("tc-1", "Lê Thị Hoa", "hoa@example.com", "0987000111", "hoa.pdf", PDF,
                        Instant.parse("2026-12-20T03:00:00Z")),
                new ImportedApplication("tc-2", "Phạm Minh", null, "+84 90 111 2222", null, null,
                        Instant.parse("2026-12-20T04:00:00Z"))));
        send(w.planner(), "/postings/" + topcv + "/import-applications", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.received").value(2)).andExpect(jsonPath("$.imported").value(2));
        assertThat(ADMIN.queryForList("""
                select source_channel from rec.application where job_opening_id = ? order by applied_at""",
                String.class, pub)).containsExactly("TOPCV", "TOPCV");
        assertThat(ADMIN.queryForObject("""
                select count(*) from rec.candidate_consent_ref r join rec.application a
                    on a.tenant_id = r.tenant_id and a.candidate_id = r.candidate_id
                 where a.job_opening_id = ?""", Integer.class, pub)).isZero();
        send(w.planner(), "/postings/" + topcv + "/import-applications", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.received").value(0));
    }

    ResultActions applyInternal(TestUser employee, UUID opening, UUID employment) throws Exception {
        var b = multipart(BASE + "/internal-board/jobs/" + opening + "/apply")
                .file(new MockMultipartFile("application", "", MediaType.APPLICATION_JSON_VALUE,
                        ("{\"employmentId\":\"" + employment + "\"}").getBytes(StandardCharsets.UTF_8)));
        return mvc.perform(b.with(as(employee)));
    }

    int managerNotices(PlanningWorld w, TestUser manager) {
        return ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and recipient_user_id = ?
                   and event_code = 'rec.InternalApplicationSubmitted'""", Integer.class, w.tenant(), manager.userId());
    }

    @Test
    void theCurrentManagerIsNotifiedOfAnInternalApplicationWhileTheSettingIsOn() throws Exception {
        // BR-REC-015, D-rec-dev1-16: default on; the manager is the applicant's reporting line in People
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-notify-mgr");
        UUID req = approvedRequisition(w, 3);
        UUID internal = postedOpening(w, req, ",\"titleVi\":\"Trưởng nhóm kế toán\",\"visibility\":\"INTERNAL\"",
                "INTERNAL_BOARD");
        PeopleFixtures people = new PeopleFixtures(ADMIN, FIX);
        PeopleFixtures.Employee boss = people.employee(w.tenant(), w.le(), w.unit(), "Lê", "Quản Lý",
                LocalDate.parse("2020-01-01"));
        people.link(w.manager(), boss);
        PeopleFixtures.Employee an = people.employee(w.tenant(), w.le(), w.unit(), boss, "Nguyễn", "An",
                LocalDate.parse("2024-01-01"));
        PeopleFixtures.Employee binh = people.employee(w.tenant(), w.le(), w.unit(), boss, "Trần", "Bình",
                LocalDate.parse("2024-01-01"));
        // interim (D-rec-r2-dev1-01): the applicant sees their own employee record (hr.employee.view on SELF)
        TestUser anUser = w.userWith(FIX, "SELF", List.of(), RecruitmentPermissions.INTERNAL_BOARD_SELF,
                "hr.employee.view");
        people.link(anUser, an);
        TestUser binhUser = w.userWith(FIX, "SELF", List.of(), RecruitmentPermissions.INTERNAL_BOARD_SELF,
                "hr.employee.view");
        people.link(binhUser, binh);

        applyInternal(anUser, internal, an.employmentId()).andExpect(status().isCreated());
        assertThat(managerNotices(w, w.manager())).isEqualTo(1);
        String employeeNo = ADMIN.queryForObject("select employee_no from hr.employment where id = ?", String.class,
                an.employmentId());
        assertThat(ADMIN.queryForObject("""
                select title from core.notification where tenant_id = ? and event_code = 'rec.InternalApplicationSubmitted'""",
                String.class, w.tenant())).contains(employeeNo);
        // the applicant is not told about themself; applying again to the same job does not notify again
        assertThat(managerNotices(w, anUser)).isZero();
        applyInternal(anUser, internal, an.employmentId()).andExpect(status().isConflict());
        assertThat(managerNotices(w, w.manager())).isEqualTo(1);

        // the tenant switches the policy off: no notice for the next applicant
        ADMIN.update("""
                insert into core.setting_value (tenant_id, setting_key, value)
                values (?, 'rec.internal_applicant_notify_manager', 'false')""", w.tenant());
        applyInternal(binhUser, internal, binh.employmentId()).andExpect(status().isCreated());
        assertThat(managerNotices(w, w.manager())).isEqualTo(1);
    }

    @Test
    void anEmployeeIsOneCandidateAndAppliesOncePerOpening() throws Exception {
        // D-rec-r2-dev1-02: no e-mail on an internal application; the employment identifies the applicant
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-board-dup");
        UUID req = approvedRequisition(w, 3);
        UUID first = postedOpening(w, req, ",\"titleVi\":\"Trưởng nhóm kế toán\",\"visibility\":\"INTERNAL\"",
                "INTERNAL_BOARD");
        UUID second = postedOpening(w, req, ",\"titleVi\":\"Kiểm soát nội bộ\",\"visibility\":\"INTERNAL\"",
                "INTERNAL_BOARD");
        PeopleFixtures people = new PeopleFixtures(ADMIN, FIX);
        UUID person = people.person(w.tenant(), "Trần", "Bình", LocalDate.parse("1992-05-01"));
        UUID employment = people.employment(w.tenant(), person, w.le(), "E-200", LocalDate.parse("2024-01-01"),
                "ACTIVE");
        TestUser employee = w.userWith(FIX, "SELF", List.of(), RecruitmentPermissions.INTERNAL_BOARD_SELF);
        ADMIN.update("update core.user_account set employment_id = ?, person_id = ? where id = ?", employment, person,
                employee.userId());

        UUID application = UUID.fromString(JsonPath.read(applyInternal(employee, first, employment)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.duplicate").value(false))
                .andReturn().getResponse().getContentAsString(), "$.applicationId"));
        UUID candidate = ADMIN.queryForObject("select candidate_id from rec.application where id = ?", UUID.class,
                application);
        // the same opening again: 409 like the intake's own duplicate, nothing new written
        applyInternal(employee, first, employment).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already-applied"))
                .andExpect(jsonPath("$.applicationId").value(application.toString()))
                .andExpect(jsonPath("$.candidateId").value(candidate.toString()));
        // another opening: a second application of the same candidate
        UUID other = UUID.fromString(JsonPath.read(applyInternal(employee, second, employment)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.duplicate").value(false))
                .andReturn().getResponse().getContentAsString(), "$.applicationId"));
        assertThat(ADMIN.queryForObject("select candidate_id from rec.application where id = ?", UUID.class, other))
                .isEqualTo(candidate);
        assertThat(ADMIN.queryForObject("select count(*) from rec.candidate where tenant_id = ?", Integer.class,
                w.tenant())).isEqualTo(1);
        assertThat(ADMIN.queryForList("""
                select job_opening_id from rec.application where tenant_id = ? and internal_employment_id = ?""",
                UUID.class, w.tenant(), employment)).containsExactlyInAnyOrder(first, second);
    }
}
