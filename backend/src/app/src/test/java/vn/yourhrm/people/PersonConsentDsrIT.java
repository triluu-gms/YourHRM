package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.api.PersonConsentRegistry;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.bus.DeliveryWorker;
import vn.yourhrm.saas.internal.application.bus.OutboxRelay;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;
import vn.yourhrm.support.TestObjectStorage;

/**
 * BR-PPL-151 / BR-PPL-153 end to end through the SaaS privacy registers: People's optional sensitive data (religion,
 * party / youth-union membership) is written only while the person's consent given on ESS against a published notice
 * holds, and a withdrawal hides it and stops further processing; a data-subject request opened on ESS and approved by
 * the DPO reaches People's handlers over the bus (export archive, anonymisation with legal hold), and a correction
 * request is MANUAL for People.
 */
class PersonConsentDsrIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final String PERSONS = "/api/v1/people/persons/";
    static final String RETENTION = "privacy.retention.labour_records_years";

    @Autowired
    OutboxRelay relay;
    @Autowired
    DeliveryWorker worker;

    record World(UUID tenant, TestUser hr, TestUser dpo, Employee emp, TestUser ess) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        PersonTestData.codes(ADMIN, tenant);
        UUID le = FIX.legalEntity(tenant, "LE");
        OrgUnit unit = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        TestUser hr = PPL.userWith(tenant, "TENANT", List.of(), PeoplePermissions.EMPLOYEE_VIEW,
                PeoplePermissions.PERSON_UPDATE, PeoplePermissions.PERSON_VIEW_SENSITIVE,
                PeoplePermissions.SPECIAL_STATUS_VIEW, PeoplePermissions.SPECIAL_STATUS_UPDATE);
        TestUser dpo = PPL.userWith(tenant, "TENANT", List.of(), SaasPermissions.PRIVACY_VIEW,
                SaasPermissions.CONSENT_NOTICE_UPDATE, SaasPermissions.DSR_MANAGE);
        Employee emp = PPL.employee(tenant, le, unit, "Trần", "Đồng Ý", LocalDate.now().minusYears(2));
        TestUser ess = PPL.userWith(tenant, "SELF", List.of(), SaasPermissions.PRIVACY_SELF);
        PPL.link(ess, emp);
        TestLegalParameters.define(tenant, "PRIVACY.DSR.RESPONSE_DAYS", 30);
        TestLegalParameters.define(tenant, "PRIVACY.DSR.REMINDER_DAYS", 5);
        return new World(tenant, hr, dpo, emp, ess);
    }

    ResultActions json(MockHttpServletRequestBuilder req, TestUser user, String body) throws Exception {
        return mvc.perform(req.with(as(user)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    /** The DPO publishes notice v1 of a People purpose (consent is given against a published notice only). */
    void publishNotice(World w, String purpose) throws Exception {
        String notice = body(json(post("/api/v1/saas/privacy/consent-purposes/" + purpose + "/notices"), w.dpo(), """
                {"titleVi":"Thông báo xử lý dữ liệu","bodyVi":"Nội dung thử nghiệm","validFrom":"2020-01-01"}""")
                .andExpect(status().isCreated()));
        json(post("/api/v1/saas/privacy/consent-notices/" + JsonPath.read(notice, "$.id") + "/publish"), w.dpo(), "{}")
                .andExpect(status().isOk());
    }

    int personVersion(UUID person) {
        return ADMIN.queryForObject("select version from hr.person where id = ?", Integer.class, person);
    }

    // ============================================================================================ PPL-151

    @Test
    void religionIsWrittenAndShownOnlyWhileTheEssConsentHolds() throws Exception {
        World w = world("ppl-consent-religion");
        String purpose = PersonConsentRegistry.PURPOSE_RELIGION;
        UUID person = w.emp().personId();
        String identifiers = PERSONS + person + "/identifiers";

        json(put(identifiers), w.hr(), """
                {"version": %d, "set": {"religionCode": "BUDDHISM"}}""".formatted(personVersion(person)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("consent-required"));

        // the person consents on ESS (SaaS registry): HR may now record the value, and sees it
        publishNotice(w, purpose);
        json(post("/api/v1/saas/me/privacy/consents/" + purpose), w.ess(), "{\"noticeVersion\":1}")
                .andExpect(status().isOk());
        json(put(identifiers), w.hr(), """
                {"version": %d, "set": {"religionCode": "BUDDHISM"}}""".formatted(personVersion(person)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.religionRecorded").value(true));
        json(post(PERSONS + person + "/unmask"), w.hr(), """
                {"fields": ["RELIGION"], "purpose": "Chế độ nghỉ lễ tôn giáo"}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.values.RELIGION").value("BUDDHISM"));

        // withdrawal takes effect at once: hidden on read, withheld on unmask, no new write
        json(post("/api/v1/saas/me/privacy/consents/" + purpose + "/withdraw"), w.ess(), "{}")
                .andExpect(status().isOk());
        mvc.perform(get(PERSONS + person).with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.religionRecorded").value(false));
        json(post(PERSONS + person + "/unmask"), w.hr(), """
                {"fields": ["RELIGION"], "purpose": "Chế độ nghỉ lễ tôn giáo"}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.withheld[0]").value("RELIGION"));
        json(put(identifiers), w.hr(), """
                {"version": %d, "set": {"religionCode": "NONE"}}""".formatted(personVersion(person)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("consent-required"));
        // clearing the stored value needs no consent (it ends the processing)
        json(put(identifiers), w.hr(), """
                {"version": %d, "clear": ["RELIGION"]}""".formatted(personVersion(person)))
                .andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select religion_enc is null from hr.person where id = ?", Boolean.class,
                person)).isTrue();
    }

    @Test
    void partyMembershipNeedsTheConsentAndAWithdrawalStopsFurtherProcessing() throws Exception {
        World w = world("ppl-consent-party");
        String purpose = PersonConsentRegistry.PURPOSE_POLITICAL_MEMBERSHIP;
        String url = PERSONS + w.emp().personId() + "/special-statuses";
        json(post(url), w.hr(), "{\"statusType\": \"PARTY_MEMBER\", \"validFrom\": \"2020-01-01\"}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("consent-required"));

        publishNotice(w, purpose);
        json(post("/api/v1/saas/me/privacy/consents/" + purpose), w.ess(), "{\"noticeVersion\":1}")
                .andExpect(status().isOk());
        String created = body(json(post(url), w.hr(), "{\"statusType\": \"PARTY_MEMBER\", \"validFrom\": \"2020-01-01\"}")
                .andExpect(status().isCreated()));
        String id = JsonPath.read(created, "$.id");
        mvc.perform(get(url).with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '%s')]".formatted(id)).isNotEmpty());

        json(post("/api/v1/saas/me/privacy/consents/" + purpose + "/withdraw"), w.ess(), "{}")
                .andExpect(status().isOk());
        mvc.perform(get(url).with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '%s')]".formatted(id)).isEmpty());
        int version = ADMIN.queryForObject("select version from hr.special_status where id = ?::uuid", Integer.class, id);
        json(put(url + "/" + id), w.hr(), "{\"version\": %d, \"validTo\": \"2026-01-01\"}".formatted(version))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("consent-required"));
        json(post(url), w.hr(), "{\"statusType\": \"YOUTH_UNION_MEMBER\", \"validFrom\": \"2015-01-01\"}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("consent-required"));
        // the record can still be cancelled (ends the processing)
        json(post(url + "/" + id + "/cancel"), w.hr(), "{\"version\": %d}".formatted(version))
                .andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select status from hr.special_status where id = ?::uuid", String.class, id))
                .isEqualTo("CANCELLED");
    }

    // ============================================================================================ PPL-153

    @Test
    void anEssAccessRequestBringsPeoplesExportIntoTheArchive() throws Exception {
        World w = world("ppl-dsr-export");
        String created = body(json(post("/api/v1/saas/me/privacy/requests"), w.ess(),
                "{\"requestType\":\"ACCESS\"}").andExpect(status().isCreated()));
        String base = "/api/v1/saas/privacy/dsr/" + JsonPath.read(created, "$.request.id");
        json(post(base + "/approve"), w.dpo(), "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.request.fanoutStatus.hr.status").value("PENDING"));
        relay.drain(500);
        worker.drain(500);
        String done = body(mvc.perform(get(base).with(as(w.dpo())))
                .andExpect(jsonPath("$.request.fanoutStatus.hr.status").value("DONE")));
        String archive = JsonPath.read(done, "$.request.exportObjectKey");
        String hrJson = null;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(
                new TestObjectStorage().get(w.tenant(), archive)))) {
            for (ZipEntry e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                if (e.getName().equals("hr.json")) {
                    hrJson = new String(zip.readAllBytes());
                }
            }
        }
        assertThat(hrJson).contains("Đồng Ý").contains(w.emp().employmentId().toString());
        json(post(base + "/complete"), w.dpo(), "{\"note\":\"Đã bàn giao\"}").andExpect(status().isOk());
        mvc.perform(get("/api/v1/saas/me/privacy/requests/" + JsonPath.read(created, "$.request.id") + "/export")
                .with(as(w.ess()))).andExpect(status().isOk()).andExpect(jsonPath("$.objectKey").value(archive));
    }

    @Test
    void anEssErasureOfALeaverAnonymisesWithALegalHoldAndACorrectionIsManual() throws Exception {
        World w = world("ppl-dsr-erase");
        TestLegalParameters.define(w.tenant(), RETENTION, 5);
        UUID person = w.emp().personId();
        ADMIN.update("""
                insert into hr.person_contact (tenant_id, person_id, contact_type, contact_value, is_primary)
                values (?, ?, 'PERSONAL_EMAIL', 'dong.y@example.vn', true)""", w.tenant(), person);

        String erase = body(json(post("/api/v1/saas/me/privacy/requests"), w.ess(),
                "{\"requestType\":\"ERASE\",\"description\":\"Xóa dữ liệu của tôi\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.request.status").value("VERIFYING")));
        // the person left before the DPO approves: the labour records stay for the retention period
        ADMIN.update("update hr.employment set status = 'TERMINATED', end_date = ? where id = ?",
                Date.valueOf(LocalDate.now().minusMonths(1)), w.emp().employmentId());
        String base = "/api/v1/saas/privacy/dsr/" + JsonPath.read(erase, "$.request.id");
        json(post(base + "/approve"), w.dpo(), "{}").andExpect(status().isOk());
        relay.drain(500);
        worker.drain(500);
        mvc.perform(get(base).with(as(w.dpo())))
                .andExpect(jsonPath("$.request.fanoutStatus.hr.status").value("RETAINED_LEGAL"))
                .andExpect(jsonPath("$.handlersFinished").value(true));
        assertThat(ADMIN.queryForObject("select is_anonymised from hr.person where id = ?", Boolean.class, person))
                .isTrue();
        assertThat(ADMIN.queryForObject("select count(*) from hr.person_contact where person_id = ?", Integer.class,
                person)).isZero();
        assertThat(ADMIN.queryForObject("select count(*) from hr.employment where id = ?", Integer.class,
                w.emp().employmentId())).isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and object_id = ?
                   and action = 'DSR_ANONYMISE_COMPLETED'""", Integer.class, w.tenant(), person)).isEqualTo(1);
        json(post(base + "/complete"), w.dpo(), "{\"note\":\"Ẩn danh, giữ hồ sơ lao động theo luật\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.request.status").value("COMPLETED"));

        // a correction request: SaaS tracks it, People's part is done by HR by hand (MANUAL)
        World c = world("ppl-dsr-rectify");
        String rectify = body(json(post("/api/v1/saas/me/privacy/requests"), c.ess(),
                "{\"requestType\":\"RECTIFY\",\"description\":\"Sai ngày sinh\"}").andExpect(status().isCreated()));
        json(post("/api/v1/saas/privacy/dsr/" + JsonPath.read(rectify, "$.request.id") + "/approve"), c.dpo(), "{}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.request.fanoutStatus.hr.status").value("MANUAL"));
    }
}
