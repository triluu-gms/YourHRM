package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_PUBLISHER;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;
import static vn.yourhrm.shared.auth.api.PlatformOperator.SECURITY_OFFICER;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.yourhrm.people.api.PersonConsentRegistry;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.bus.DeliveryWorker;
import vn.yourhrm.saas.internal.application.bus.OutboxRelay;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;
import vn.yourhrm.support.TestObjectStorage;

/**
 * EP-SAAS-06 privacy and compliance: the personal-data inventory registered by People with the retention register
 * (US-SAAS-038/039), versioned consent notices and ESS consent with the check API People uses (040/041), DSR intake,
 * verification, deadline, bus fan-out to People's handler, export archive and evidence (042/043), the DPIA template
 * (044) and the breach-incident register with the 72 h countdown and tenant notification (045).
 */
class PrivacyIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final UUID GLOBAL = new UUID(0, 0);

    @Autowired
    OutboxRelay relay;
    @Autowired
    DeliveryWorker worker;
    @Autowired
    PersonConsentRegistry peopleConsent;

    final UUID operator = Ids.newId();

    record World(UUID tenant, TestUser dpo, Employee emp, TestUser ess) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID le = FIX.legalEntity(tenant, "LE");
        OrgUnit unit = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        TestUser dpo = PPL.userWith(tenant, "TENANT", List.of(), SaasPermissions.PRIVACY_VIEW,
                SaasPermissions.CONSENT_NOTICE_UPDATE, SaasPermissions.DSR_MANAGE);
        Employee emp = PPL.employee(tenant, le, unit, "Phạm", "Riêng Tư", LocalDate.now().minusYears(1));
        TestUser ess = PPL.userWith(tenant, "SELF", List.of(), SaasPermissions.PRIVACY_SELF);
        PPL.link(ess, emp);
        TestLegalParameters.define(tenant, "PRIVACY.DSR.RESPONSE_DAYS", 30);
        TestLegalParameters.define(tenant, "PRIVACY.DSR.REMINDER_DAYS", 5);
        return new World(tenant, dpo, emp, ess);
    }

    ResultActions json(MockHttpServletRequestBuilder req, TestUser user, String body) throws Exception {
        return mvc.perform(req.with(as(user)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    ResultActions op(MockHttpServletRequestBuilder req, String body, String... roles) throws Exception {
        return mvc.perform(req.with(asOperator(operator, roles)).contentType(MediaType.APPLICATION_JSON)
                .content(body == null ? "{}" : body));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    // ================================================================================== inventory / retention

    @Test
    void candidateDataHasDefaultRetentionThatATenantCanOnlyShorten() throws Exception {
        // REC-P2C-02: platform defaults 12 / 24 months, ANONYMISE, with a ceiling
        assertThat(ADMIN.queryForList("""
                select data_category || ' ' || saas.retention_iso(retention_period) || ' ' || action || ' '
                       || saas.retention_iso(max_retention_period)
                  from saas.retention_policy where tenant_id = sys.global_tenant_id()
                   and data_category in ('CANDIDATE', 'CANDIDATE_TALENT_POOL') order by 1""", String.class))
                .containsExactly("CANDIDATE P1Y ANONYMISE P1Y", "CANDIDATE_TALENT_POOL P2Y ANONYMISE P2Y");
        World w = world("priv-rec-ret");
        String insert = """
                insert into saas.retention_policy (tenant_id, data_category, retention_period, anchor_event, action)
                values (?, ?, cast(? as interval), 'LAST_ACTIVITY', 'ANONYMISE')""";
        ADMIN.update(insert, w.tenant(), "CANDIDATE", "6 months");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.update(insert, w.tenant(),
                "CANDIDATE_TALENT_POOL", "36 months")).hasMessageContaining("cannot exceed");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.update("""
                update saas.retention_policy set retention_period = interval '13 months'
                 where tenant_id = ? and data_category = 'CANDIDATE'""", w.tenant())).hasMessageContaining(
                "cannot exceed");
        // the platform row itself stays under its ceiling
        op(put("/api/v1/platform/privacy/retention-policies/CANDIDATE"), "{\"retentionPeriod\":\"P3Y\","
                + "\"anchorEvent\":\"LAST_ACTIVITY\",\"action\":\"ANONYMISE\"}", LEGAL_PUBLISHER)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("above-maximum-retention"));
    }

    @Test
    void theInventoryListsEveryRegisteredCategoryWithItsRetentionAndExportsToExcel() throws Exception {
        World w = world("priv-inv");
        String path = "/api/v1/platform/privacy/retention-policies/HR_LABOUR_RECORD";
        op(put(path), "{\"retentionPeriod\":\"P10Y\",\"legalFloor\":\"P5Y\",\"anchorEvent\":\"EMPLOYMENT_END\","
                + "\"action\":\"ANONYMISE\"}", PLATFORM_OPS).andExpect(status().isForbidden());
        op(put(path), "{\"retentionPeriod\":\"P3Y\",\"legalFloor\":\"P5Y\",\"anchorEvent\":\"EMPLOYMENT_END\","
                + "\"action\":\"ANONYMISE\"}", LEGAL_PUBLISHER).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("below-legal-floor"));
        op(put(path), "{\"retentionPeriod\":\"P10Y\",\"legalFloor\":\"P5Y\",\"anchorEvent\":\"EMPLOYMENT_END\","
                + "\"action\":\"ANONYMISE\"}", LEGAL_PUBLISHER).andExpect(status().isOk())
                .andExpect(jsonPath("$.retentionPeriod").value("P10Y")).andExpect(jsonPath("$.legalFloor").value("P5Y"));
        assertThat(ADMIN.queryForObject("select count(*) from saas.platform_audit_event where actor_id = ? and action = "
                + "'privacy.RetentionPolicySet'", Integer.class, operator)).isEqualTo(1);

        String inv = body(mvc.perform(get("/api/v1/saas/privacy/inventory").with(as(w.dpo())))
                .andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(inv, "$.registeredModules")).contains("core", "hr", "att", "pay");
        // P2C-INTEGRATE Dev4: pay registers its catalogue; P2C Dev7: core registers its catalogue
        assertThat(JsonPath.<List<String>>read(inv, "$.missingModules")).isEmpty();
        assertThat(JsonPath.<List<String>>read(inv, "$.entries[?(@.module == 'core')].code"))
                .contains("USER_ACCOUNT", "ACCESS_RIGHTS", "NOTIFICATION", "WORKFLOW", "DOCUMENT", "CUSTOM_FIELD",
                        "AUDIT_TRAIL");
        assertThat(JsonPath.<List<String>>read(inv, "$.entries[?(@.module == 'core' && @.code == 'DOCUMENT')]"
                + ".classification")).containsOnly("SENSITIVE");
        assertThat(JsonPath.<List<String>>read(inv, "$.entries[?(@.code == 'IDENTIFIER_SENSITIVE')].retention"
                + ".retentionPeriod")).containsOnly("P10Y");
        assertThat(JsonPath.<List<String>>read(inv, "$.entries[?(@.code == 'IDENTIFIER_SENSITIVE')].classification"))
                .containsOnly("SENSITIVE");
        assertThat(JsonPath.<List<List<String>>>read(inv, "$.entries[?(@.code == 'IDENTIFIER_SENSITIVE')].fields")
                .getFirst()).contains("hr.person.national_id_enc");
        assertThat(JsonPath.<List<String>>read(inv, "$.entries[?(@.code == 'RELIGION_SENSITIVE_CONSENT')]"
                + ".consentPurpose")).containsOnly(PersonConsentRegistry.PURPOSE_RELIGION);
        assertThat(JsonPath.<List<String>>read(inv, "$.processors[*].location")).containsOnly("VN");
        assertThat(inv).doesNotContain("Phạm");

        byte[] xlsx = mvc.perform(get("/api/v1/saas/privacy/inventory/export").with(as(w.dpo())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        assertThat(new String(xlsx, 0, 2)).isEqualTo("PK");
        mvc.perform(get("/api/v1/saas/privacy/retention-policies").with(as(w.dpo()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.dataCategory == 'HR_LABOUR_RECORD')].global").value(true));
        mvc.perform(get("/api/v1/saas/privacy/inventory").with(as(w.ess()))).andExpect(status().isForbidden());

        String dpia = body(mvc.perform(get("/api/v1/saas/privacy/dpia").with(as(w.dpo()))).andExpect(status().isOk()));
        assertThat(JsonPath.<List<String>>read(dpia, "$.sections[*].code")).contains("2", "5", "6", "9");
        assertThat(JsonPath.<List<Boolean>>read(dpia, "$.sections[?(@.code == '9')].toComplete")).containsOnly(true);
        String html = body(mvc.perform(get("/api/v1/saas/privacy/dpia/html").with(as(w.dpo())))
                .andExpect(status().isOk()));
        assertThat(html).contains("DPIA").contains("hr.IDENTIFIER_SENSITIVE").contains("VN");
    }

    // ============================================================================================ consent

    @Test
    void consentIsGivenAndWithdrawnOnEssAgainstTheNoticeVersionAndPeopleSeesIt() throws Exception {
        World w = world("priv-consent");
        String purpose = PersonConsentRegistry.PURPOSE_RELIGION;
        UUID person = w.emp().personId();
        // no notice yet: consent cannot be given
        json(post("/api/v1/saas/me/privacy/consents/" + purpose), w.ess(), "{\"noticeVersion\":1}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("no-published-notice"));
        String notice = body(json(post("/api/v1/saas/privacy/consent-purposes/" + purpose + "/notices"), w.dpo(), """
                {"titleVi":"Đồng ý ghi nhận tôn giáo","bodyVi":"Chúng tôi ghi nhận tôn giáo của bạn nếu bạn đồng ý.",
                 "titleEn":"Religion","bodyEn":"Optional","validFrom":"2020-01-01"}""")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.versionNo").value(1))
                .andExpect(jsonPath("$.status").value("DRAFT")));
        String noticeId = JsonPath.read(notice, "$.id");
        json(post("/api/v1/saas/privacy/consent-notices/" + noticeId + "/publish"), w.dpo(), "{}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PUBLISHED"));
        json(put("/api/v1/saas/privacy/consent-notices/" + noticeId), w.dpo(), """
                {"titleVi":"x","bodyVi":"y","validFrom":"2020-01-01"}""").andExpect(status().isConflict());

        assertThat(peopleConsent.hasConsent(w.tenant(), person, purpose)).isFalse();
        json(post("/api/v1/saas/me/privacy/consents/" + purpose), w.ess(), "{\"noticeVersion\":2}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("notice-version-mismatch"));
        json(post("/api/v1/saas/me/privacy/consents/" + purpose), w.ess(), "{\"noticeVersion\":1}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("GIVEN"))
                .andExpect(jsonPath("$.channel").value("ESS")).andExpect(jsonPath("$.noticeVersion").value("1"));
        assertThat(peopleConsent.hasConsent(w.tenant(), person, purpose)).isTrue();
        assertThat(peopleConsent.hasConsent(FIX.tenant("priv-other"), person, purpose)).isFalse();
        mvc.perform(get("/api/v1/saas/me/privacy/consents").with(as(w.ess()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.purposeCode == '%s')].consented".formatted(purpose)).value(true));

        // a new notice version that requires re-consent: the earlier consent stops counting
        String v2 = body(json(post("/api/v1/saas/privacy/consent-purposes/" + purpose + "/notices"), w.dpo(), """
                {"titleVi":"Đồng ý v2","bodyVi":"Nội dung mới","validFrom":"2020-01-02","requiresReconsent":true}""")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.versionNo").value(2)));
        json(post("/api/v1/saas/privacy/consent-notices/" + JsonPath.read(v2, "$.id") + "/publish"), w.dpo(), "{}")
                .andExpect(status().isOk());
        assertThat(peopleConsent.hasConsent(w.tenant(), person, purpose)).isFalse();
        mvc.perform(get("/api/v1/saas/me/privacy/consents").with(as(w.ess())))
                .andExpect(jsonPath("$[?(@.purposeCode == '%s')].reconsentRequired".formatted(purpose)).value(true));
        json(post("/api/v1/saas/me/privacy/consents/" + purpose), w.ess(), "{\"noticeVersion\":2}")
                .andExpect(status().isOk());
        assertThat(peopleConsent.hasConsent(w.tenant(), person, purpose)).isTrue();

        // withdraw any time
        json(post("/api/v1/saas/me/privacy/consents/" + purpose + "/withdraw"), w.ess(), "{}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("WITHDRAWN"));
        assertThat(peopleConsent.hasConsent(w.tenant(), person, purpose)).isFalse();
        json(post("/api/v1/saas/me/privacy/consents/" + purpose + "/withdraw"), w.ess(), "{}")
                .andExpect(status().isNotFound());

        List<String> events = ADMIN.queryForList("""
                select payload ->> 'status' from saas.outbox_event where tenant_id = ? and event_type = 'saas.ConsentChanged'
                 order by id""", String.class, w.tenant());
        assertThat(events).containsExactly("GIVEN", "GIVEN", "WITHDRAWN");
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ? and object_type "
                + "like '%consent_record%'", Integer.class, w.tenant())).isPositive();
        // the DPO's register and the purposes
        mvc.perform(get("/api/v1/saas/privacy/consents").param("purpose", purpose).with(as(w.dpo())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get("/api/v1/saas/privacy/consent-purposes").with(as(w.dpo())))
                .andExpect(jsonPath("$[?(@.code == '%s')].currentNoticeVersion".formatted(purpose)).value(2));
        json(post("/api/v1/saas/privacy/consent-purposes"), w.dpo(),
                "{\"code\":\"hr.sneaky\",\"nameVi\":\"x\"}").andExpect(status().isUnprocessableContent());
        json(post("/api/v1/saas/privacy/consent-purposes"), w.dpo(),
                "{\"code\":\"tenant.newsletter\",\"nameVi\":\"Bản tin\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.module").value("tenant"));
    }

    // ================================================================================================ DSR

    @Test
    void anAccessRequestFromEssFansOutToPeopleAndYieldsOneExportArchiveWithEvidence() throws Exception {
        World w = world("priv-dsr-access");
        String created = body(json(post("/api/v1/saas/me/privacy/requests"), w.ess(),
                "{\"requestType\":\"ACCESS\",\"description\":\"Tôi muốn xem dữ liệu\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.request.status").value("VERIFYING"))
                .andExpect(jsonPath("$.request.channel").value("ESS"))
                .andExpect(jsonPath("$.request.deadlineDays").value(30))
                .andExpect(jsonPath("$.request.verificationMethod").value("AUTHENTICATED_SESSION")));
        UUID id = UUID.fromString(JsonPath.read(created, "$.request.id"));
        Timestamp received = ADMIN.queryForObject("select received_at from saas.data_subject_request where id = ?",
                Timestamp.class, id);
        Timestamp due = ADMIN.queryForObject("select due_at from saas.data_subject_request where id = ?",
                Timestamp.class, id);
        assertThat(Duration.between(received.toInstant(), due.toInstant())).isEqualTo(Duration.ofDays(30));
        mvc.perform(get("/api/v1/saas/me/privacy/requests").with(as(w.ess())))
                .andExpect(jsonPath("$.length()").value(1));

        String base = "/api/v1/saas/privacy/dsr/" + id;
        json(post(base + "/approve"), w.ess(), "{}").andExpect(status().isForbidden());
        json(post(base + "/approve"), w.dpo(), "{\"note\":\"identity ok\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.request.status").value("APPROVED"))
                .andExpect(jsonPath("$.request.fanoutStatus.hr.status").value("PENDING"));
        assertThat(ADMIN.queryForObject("""
                select payload ->> 'requestType' from saas.outbox_event where tenant_id = ?
                   and event_type = 'saas.DataSubjectRequestOpened'""", String.class, w.tenant())).isEqualTo("ACCESS");
        json(post(base + "/complete"), w.dpo(), "{\"note\":\"sent\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("handlers-pending"));

        relay.drain(500);
        worker.drain(500);

        String done = body(mvc.perform(get(base).with(as(w.dpo()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.request.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.request.fanoutStatus.hr.status").value("DONE"))
                .andExpect(jsonPath("$.handlersFinished").value(true)));
        String archive = JsonPath.read(done, "$.request.exportObjectKey");
        assertThat(archive).isEqualTo(w.tenant() + "/privacy/dsr/" + id + "/export.zip");
        List<String> entries = new ArrayList<>();
        String hrJson = null;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(
                new TestObjectStorage().get(w.tenant(), archive)))) {
            for (ZipEntry e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                entries.add(e.getName());
                if (e.getName().equals("hr.json")) {
                    hrJson = new String(zip.readAllBytes());
                }
            }
        }
        // core.json: the subject's user account, role assignments and notifications (CoreDsrHandler, Dev4 core-p2)
        // att.json: T&A's records of the person (AttendanceDsrHandler, D-ta-int-06)
        // pay.json: Payroll's records of the person (PayrollDsrHandler; P2C-INTEGRATE Dev4)
        assertThat(entries).containsExactlyInAnyOrder("hr.json", "core.json", "att.json", "pay.json",
                "manifest.json");
        assertThat(hrJson).contains("Riêng Tư").contains(w.emp().employmentId().toString());
        // the event and the job carry pointers only
        assertThat(ADMIN.queryForList("select payload::text from saas.outbox_event where tenant_id = ?", String.class,
                w.tenant())).noneMatch(p -> p.contains("Riêng Tư"));
        mvc.perform(get(base + "/export").with(as(w.dpo()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.objectKey").value(archive));
        // the subject gets the archive only once the DPO completed the request
        String mine = "/api/v1/saas/me/privacy/requests/" + id + "/export";
        mvc.perform(get(mine).with(as(w.ess()))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("export-not-released"));
        // retry: nothing failed, then a FAILED part runs again on a new announcement
        json(post(base + "/retry"), w.dpo(), "{}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("nothing-to-retry"));
        ADMIN.update("""
                update saas.data_subject_request
                   set fanout_status = jsonb_set(fanout_status, '{hr}', '{"status":"FAILED","attempts":10}')
                 where tenant_id = ? and id = ?""", w.tenant(), id);
        json(post(base + "/retry"), w.ess(), "{}").andExpect(status().isForbidden());
        json(post(base + "/retry"), w.dpo(), "{}").andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.outbox_event where tenant_id = ?
                   and event_type = 'saas.DataSubjectRequestOpened'""", Integer.class, w.tenant())).isEqualTo(2);
        relay.drain(500);
        worker.drain(500);
        mvc.perform(get(base).with(as(w.dpo())))
                .andExpect(jsonPath("$.request.fanoutStatus.hr.status").value("DONE"));

        json(post(base + "/complete"), w.dpo(), "{}").andExpect(status().isUnprocessableContent());
        json(post(base + "/complete"), w.dpo(), "{\"note\":\"Archive handed over in person\",\"references\":[\"TCK-1\"]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.request.status").value("COMPLETED"))
                .andExpect(jsonPath("$.request.evidence[0].exportArchive").value(archive))
                .andExpect(jsonPath("$.request.evidence[0].fanoutStatus.hr.status").value("DONE"));
        mvc.perform(get(mine).with(as(w.ess()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.objectKey").value(archive));
        mvc.perform(get(mine).with(as(w.dpo()))).andExpect(status().isForbidden());   // not a self-service user
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ? and object_id = ?",
                Integer.class, w.tenant(), id)).isGreaterThanOrEqualTo(4);
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ? and object_id = ? "
                + "and action = 'DSR_EXPORT_COMPLETED'", Integer.class, w.tenant(), w.emp().personId()))
                .isEqualTo(2);                                      // the first run and the retried one
    }

    @Test
    void anErasureNeedsVerifiedIdentityAndALiveEmploymentIsALegalHold() throws Exception {
        World w = world("priv-dsr-erase");
        String created = body(json(post("/api/v1/saas/privacy/dsr"), w.dpo(), """
                {"subjectType":"PERSON","subjectId":"%s","requestType":"ERASE","channel":"PAPER"}"""
                .formatted(w.emp().personId())).andExpect(status().isCreated())
                .andExpect(jsonPath("$.request.status").value("RECEIVED")));
        UUID id = UUID.fromString(JsonPath.read(created, "$.request.id"));
        String base = "/api/v1/saas/privacy/dsr/" + id;
        json(post(base + "/approve"), w.dpo(), "{}").andExpect(status().isConflict());
        json(post(base + "/verify"), w.dpo(), "{\"method\":\"ID_DOCUMENT\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.request.status").value("VERIFYING"));
        json(post(base + "/approve"), w.dpo(), "{}").andExpect(status().isOk());
        relay.drain(500);
        worker.drain(500);
        mvc.perform(get(base).with(as(w.dpo())))
                .andExpect(jsonPath("$.request.fanoutStatus.hr.status").value("REFUSED"))
                .andExpect(jsonPath("$.legalHolds[0]").value(org.hamcrest.Matchers.containsString("hr: REFUSED")));
        json(post(base + "/complete"), w.dpo(), "{\"note\":\"Refused: labour contract is live\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.request.status").value("COMPLETED"));
        assertThat(ADMIN.queryForObject("select is_anonymised from hr.person where id = ?", Boolean.class,
                w.emp().personId())).isFalse();

        // unknown subject, and the deadline parameter missing: fail closed
        json(post("/api/v1/saas/privacy/dsr"), w.dpo(), """
                {"subjectType":"PERSON","subjectId":"%s","requestType":"ACCESS"}""".formatted(Ids.newId()))
                .andExpect(status().isNotFound());
        TestLegalParameters.undefine(w.tenant(), "PRIVACY.DSR.RESPONSE_DAYS");
        json(post("/api/v1/saas/privacy/dsr"), w.dpo(), """
                {"subjectType":"PERSON","subjectId":"%s","requestType":"ACCESS"}""".formatted(w.emp().personId()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("legal-parameter-missing"));
        // rejection needs a reason; withdraw-consent is done by SaaS itself
        TestLegalParameters.define(w.tenant(), "PRIVACY.DSR.RESPONSE_DAYS", 30);
        String wc = body(json(post("/api/v1/saas/me/privacy/requests"), w.ess(),
                "{\"requestType\":\"WITHDRAW_CONSENT\"}").andExpect(status().isCreated()));
        String wcBase = "/api/v1/saas/privacy/dsr/" + JsonPath.read(wc, "$.request.id");
        json(post(wcBase + "/reject"), w.dpo(), "{}").andExpect(status().isUnprocessableContent());
        json(post(wcBase + "/approve"), w.dpo(), "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.request.fanoutStatus.saas.status").value("DONE"))
                .andExpect(jsonPath("$.handlersFinished").value(true));
    }

    // ============================================================================================ breach

    @Test
    void aBreachIsRegisteredWithThe72hCountdownAndTheAffectedTenantIsNotified() throws Exception {
        World w = world("priv-breach");
        TestLegalParameters.define(GLOBAL, "PRIVACY.BREACH.AUTHORITY_NOTICE_HOURS", 72);
        TestLegalParameters.define(GLOBAL, "PRIVACY.BREACH.TENANT_NOTICE_HOURS", 24);
        String detected = "2026-12-01T02:00:00Z";
        String report = """
                {"title":"Lộ file xuất bảng lương","severity":"HIGH","dataCategories":["hr.PAY"],
                 "affectedSubjectsEstimate":40,"detectedAt":"%s","tenantIds":["%s"]}""".formatted(detected, w.tenant());
        op(post("/api/v1/platform/privacy/incidents"), report, PLATFORM_OPS).andExpect(status().isForbidden());
        String created = body(op(post("/api/v1/platform/privacy/incidents"), report, SECURITY_OFFICER)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.incident.authorityNoticeDueAt").value("2026-12-04T02:00:00Z"))
                .andExpect(jsonPath("$.countdown.authorityOverdue").value(true))
                .andExpect(jsonPath("$.tenants[0].tenantId").value(w.tenant().toString())));
        String id = JsonPath.read(created, "$.incident.id");
        String base = "/api/v1/platform/privacy/incidents/" + id;
        op(post(base + "/notifications"), "{\"tenantId\":\"%s\"}".formatted(w.tenant()), SECURITY_OFFICER)
                .andExpect(status().isConflict());
        op(post(base + "/transitions"), "{\"action\":\"CONFIRM\",\"note\":\"confirmed by forensics\"}",
                SECURITY_OFFICER).andExpect(status().isOk())
                .andExpect(jsonPath("$.incident.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.incident.tenantNoticeDueAt").isNotEmpty());
        String templates = body(op(get(base + "/templates"), null, SECURITY_OFFICER).andExpect(status().isOk()));
        assertThat(JsonPath.<String>read(templates, "$.authorityNoticeVi")).contains("A05").contains("04/12/2026 09:00");
        op(post(base + "/notifications"), "{\"tenantId\":\"%s\",\"channel\":\"EMAIL\"}".formatted(w.tenant()),
                SECURITY_OFFICER).andExpect(status().isOk())
                .andExpect(jsonPath("$.tenants[0].notifiedAt").isNotEmpty())
                .andExpect(jsonPath("$.incident.checklist.NOTIFY_TENANTS").isNotEmpty());
        op(post(base + "/evidence"), "{\"note\":\"forensic report\",\"reference\":\"s3://evidence/inc-1.pdf\"}",
                SECURITY_OFFICER).andExpect(status().isOk()).andExpect(jsonPath("$.incident.evidence.length()").value(1));
        op(post(base + "/transitions"), "{\"action\":\"CLOSE\"}", SECURITY_OFFICER).andExpect(status().isConflict());
        op(post(base + "/transitions"), "{\"action\":\"AUTHORITY_NOTIFIED\",\"authorityReference\":\"A05-123\"}",
                SECURITY_OFFICER).andExpect(status().isOk())
                .andExpect(jsonPath("$.countdown.authorityOverdue").value(false));
        op(post(base + "/transitions"), "{\"action\":\"CLOSE\"}", SECURITY_OFFICER).andExpect(status().isOk())
                .andExpect(jsonPath("$.incident.status").value("CLOSED"))
                .andExpect(jsonPath("$.incident.timeline.length()").value(4));

        // the tenant sees its notification, never the internal description; another tenant sees nothing
        mvc.perform(get("/api/v1/saas/privacy/incidents").with(as(w.dpo()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].summary.title").value("Lộ file xuất bảng lương"))
                .andExpect(jsonPath("$[0].summary.status").value("CLOSED"))
                .andExpect(jsonPath("$[0].noticeChannel").value("EMAIL"));
        World other = world("priv-breach-other");
        mvc.perform(get("/api/v1/saas/privacy/incidents").with(as(other.dpo())))
                .andExpect(jsonPath("$.length()").value(0));
        assertThat(ADMIN.queryForObject("select count(*) from saas.platform_audit_event where actor_id = ? "
                + "and action like 'privacy.Incident%'", Integer.class, operator)).isGreaterThanOrEqualTo(6);
    }
}
