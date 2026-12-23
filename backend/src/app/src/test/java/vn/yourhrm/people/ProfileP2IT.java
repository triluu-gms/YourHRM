package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.sql.Date;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.people.api.ProfileDocumentJobs;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * People phase 2, profile (Dev2 ppl-p2): emergency contacts (BR-PPL-018), certificates with expiry alerts and the
 * OSH flag (BR-PPL-019 full), VNeID verification through the fake connector (BR-PPL-012).
 */
class ProfileP2IT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final String P = "/api/v1/people/persons/";

    @Autowired
    ProfileDocumentJobs jobs;
    @Autowired
    BusinessClock clock;

    record World(UUID tenant, UUID le, OrgUnit unit, TestUser hr, Employee emp) {
    }

    @BeforeAll
    static void reference() {
        PersonTestData.adminUnits(ADMIN);
    }

    static void codes(UUID tenant) {
        PersonTestData.codes(ADMIN, tenant);
        for (String[] lv : new String[][] {{"RELATIONSHIP", "SPOUSE"}, {"RELATIONSHIP", "PARENT"},
                {"CERTIFICATE_TYPE", "OSH_GROUP_3"}, {"CERTIFICATE_TYPE", "CPA"}}) {
            ADMIN.update("""
                    insert into core.code_list (list_code, name_vi, name_en, is_tenant_extensible, owner_module)
                    values (?, ?, ?, true, 'hr') on conflict do nothing""", lv[0], lv[0], lv[0]);
            ADMIN.update("""
                    insert into core.code_value (tenant_id, list_code, value_code, label_vi, label_en)
                    values (?, ?, ?, ?, ?) on conflict do nothing""", tenant, lv[0], lv[1], lv[1], lv[1]);
        }
    }

    World world(String name) {
        UUID tenant = FIX.tenant(name);
        codes(tenant);
        UUID le = FIX.legalEntity(tenant, "LE");
        OrgUnit unit = FIX.orgUnit(tenant, "U", null, le, null, TestFixtures.EPOCH, null);
        Employee emp = PPL.employee(tenant, le, unit, "Nguyễn", "An", LocalDate.of(2025, 1, 6));
        return new World(tenant, le, unit, PPL.hrAdmin(tenant), emp);
    }

    ResultActions postJson(TestUser u, String url, String json) throws Exception {
        return mvc.perform(post(url).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions putJson(TestUser u, String url, String json) throws Exception {
        return mvc.perform(put(url).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(body(r), "$.id"));
    }

    <T> T inTenant(UUID tenant, Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, "test", null, null), call);
    }

    // ------------------------------------------------------------------------------------------- BR-PPL-018

    @Test
    void emergencyContactsAreOrderedKeepTheMinimumAndConvertPhaseOneNotes() throws Exception {
        World w = world("ppl2-emerg");
        String url = P + w.emp().personId() + "/emergency-contacts";
        // nobody yet: the active employee is listed as missing
        mvc.perform(get("/api/v1/people/emergency-contacts/missing").with(as(w.hr())))
                .andExpect(jsonPath("$[?(@.personId == '" + w.emp().personId() + "')].required").value(1));
        UUID first = id(postJson(w.hr(), url, """
                {"fullName": "Trần  Bình", "relationshipCode": "SPOUSE", "phone": "0901 234 567"}""")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.priority").value(1))
                .andExpect(jsonPath("$.fullName").value("Trần Bình")));
        UUID second = id(postJson(w.hr(), url, """
                {"fullName": "Nguyễn Cha", "relationshipCode": "PARENT", "phone": "+84 28 3822 1234",
                 "email": "Cha@Example.com", "priority": 1}""")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.priority").value(1))
                .andExpect(jsonPath("$.email").value("cha@example.com")));
        mvc.perform(get(url).with(as(w.hr()))).andExpect(jsonPath("$[0].id").value(second.toString()))
                .andExpect(jsonPath("$[1].id").value(first.toString())).andExpect(jsonPath("$[1].priority").value(2));
        // move the spouse back to first place
        int v = JsonPath.read(body(mvc.perform(get(url).with(as(w.hr())))), "$[1].version");
        putJson(w.hr(), url + "/" + first, """
                {"version": %d, "contact": {"fullName": "Trần Bình", "relationshipCode": "SPOUSE",
                 "phone": "0901234567", "priority": 1}}""".formatted(v)).andExpect(status().isOk())
                .andExpect(jsonPath("$.priority").value(1));
        mvc.perform(get(url).with(as(w.hr()))).andExpect(jsonPath("$[0].id").value(first.toString()))
                .andExpect(jsonPath("$[1].priority").value(2));
        postJson(w.hr(), url, """
                {"fullName": "X", "phone": "abc"}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-phone"));
        postJson(w.hr(), url, """
                {"fullName": "X", "phone": "0901234567", "relationshipCode": "NOPE"}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("unknown-code"));
        // one may go, the last one stays (minimum 1 for a live employment)
        mvc.perform(delete(url + "/" + second).with(as(w.hr()))).andExpect(status().isNoContent());
        mvc.perform(delete(url + "/" + first).with(as(w.hr()))).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("emergency-contact-required"));
        mvc.perform(get("/api/v1/people/emergency-contacts/missing").with(as(w.hr())))
                .andExpect(jsonPath("$[?(@.personId == '" + w.emp().personId() + "')]").isEmpty());

        // a Phase-1 free-text contact (person_contact OTHER) becomes a structured contact
        UUID note = Ids.newId();
        ADMIN.update("""
                insert into hr.person_contact (tenant_id, id, person_id, contact_type, contact_value)
                values (?, ?, ?, 'OTHER', 'Khẩn cấp: chị Lan 0912 000 111')""", w.tenant(), note, w.emp().personId());
        mvc.perform(get(url + "/legacy-notes").with(as(w.hr())))
                .andExpect(jsonPath("$[0].text").value("Khẩn cấp: chị Lan 0912 000 111"));
        postJson(w.hr(), url + "/convert-legacy", """
                {"contactId": "%s", "contact": {"fullName": "Lan", "phone": "0912000111"}}""".formatted(note))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.priority").value(2));
        assertThat(ADMIN.queryForObject("select count(*) from hr.person_contact where id = ?", Long.class, note))
                .isZero();
        assertThat(ADMIN.queryForObject("""
                select count(*) from hr.outbox_event where tenant_id = ? and event_type = 'people.PersonalDataChanged'
                   and payload->'changedFields' @> '["emergency_contact"]'""", Long.class, w.tenant())).isEqualTo(5L);
        // P2 values never reach the event payload
        assertThat(ADMIN.queryForList("select payload::text from hr.outbox_event where tenant_id = ?", String.class,
                w.tenant())).noneMatch(p -> p.contains("0912000111") || p.contains("Lan"));
    }

    // ------------------------------------------------------------------------------------------- BR-PPL-019

    @Test
    void certificatesExpireAlertOnceAndDriveTheSafetyTrainingFlag() throws Exception {
        World w = world("ppl2-cert");
        String url = P + w.emp().personId() + "/certificates";
        LocalDate today = clock.today();
        UUID cpa = id(postJson(w.hr(), url, """
                {"certificateTypeCode": "CPA", "name": "Chứng chỉ kiểm toán viên", "issuer": "Bộ Tài chính",
                 "certificateNo": "CPA-123", "issueDate": "2020-01-10", "expiryDate": "%s"}"""
                .formatted(today.plusDays(10))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("ACTIVE")));
        postJson(w.hr(), url, """
                {"certificateTypeCode": "CPA", "name": "X", "issueDate": "2020-01-10", "expiryDate": "2019-01-01"}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-expiry-date"));
        mvc.perform(get("/api/v1/people/certificates/expiring?days=30").with(as(w.hr())))
                .andExpect(jsonPath("$[?(@.id == '" + cpa + "')].daysLeft").value(10));

        // the daily job alerts once per day; an expired certificate becomes EXPIRED
        UUID old = id(postJson(w.hr(), url, """
                {"certificateTypeCode": "CPA", "name": "Cũ", "issueDate": "2020-01-10", "expiryDate": "%s"}"""
                .formatted(today.plusDays(1))).andExpect(status().isCreated()));
        int sent = inTenant(w.tenant(), () -> jobs.certificateExpiryAlerts(today));
        assertThat(sent).isEqualTo(2);
        assertThat(inTenant(w.tenant(), () -> jobs.certificateExpiryAlerts(today))).isZero();
        inTenant(w.tenant(), () -> jobs.certificateExpiryAlerts(today.plusDays(2)));
        assertThat(ADMIN.queryForObject("select status from hr.certificate where id = ?", String.class, old))
                .isEqualTo("EXPIRED");
        assertThat(ADMIN.queryForList("""
                select payload->>'change' from hr.outbox_event where tenant_id = ?
                   and event_type = 'people.CertificateChanged' order by created_at, id""", String.class, w.tenant()))
                .containsExactly("ADDED", "ADDED", "EXPIRED");

        // OSH flag: a hazardous job title needs a valid safety-training certificate
        UUID title = Ids.newId();
        ADMIN.update("""
                insert into core.job_title (tenant_id, id, code, name_vi, hazardous_category)
                values (?, ?, 'HAN', 'Thợ hàn', 'IV')""", w.tenant(), title);
        UUID person = PPL.person(w.tenant(), "Lê", "Hàn", LocalDate.of(1988, 3, 3));
        UUID emp = PPL.employment(w.tenant(), person, w.le(), "EH" + Ids.newId().toString().substring(30),
                LocalDate.of(2025, 2, 1), "ACTIVE");
        ADMIN.update("""
                insert into hr.assignment (tenant_id, id, assignment_key, employment_id, assignment_type, legal_entity_id,
                       paying_legal_entity_id, org_unit_id, job_title_id, action_code, valid_from)
                values (?, ?, ?, ?, 'PRIMARY', ?, ?, ?, ?, 'HIRE', ?)""", w.tenant(), Ids.newId(), Ids.newId(), emp,
                w.le(), w.le(), w.unit().id(), title, Date.valueOf(LocalDate.of(2025, 2, 1)));
        mvc.perform(get(P + person + "/safety-training").with(as(w.hr())))
                .andExpect(jsonPath("$.required").value(true)).andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.reasons[0]").value("HAZARDOUS_JOB_TITLE"));
        mvc.perform(get("/api/v1/people/certificates/safety-gaps").with(as(w.hr())))
                .andExpect(jsonPath("$[?(@.personId == '" + person + "')]").isNotEmpty())
                .andExpect(jsonPath("$[?(@.personId == '" + w.emp().personId() + "')]").isEmpty());
        postJson(w.hr(), P + person + "/certificates", """
                {"certificateTypeCode": "OSH_GROUP_3", "name": "Huấn luyện ATVSLĐ nhóm 3", "issueDate": "2025-02-01",
                 "expiryDate": "%s", "safetyTraining": true}""".formatted(today.plusYears(1)))
                .andExpect(status().isCreated());
        mvc.perform(get(P + person + "/safety-training").with(as(w.hr())))
                .andExpect(jsonPath("$.valid").value(true));
        mvc.perform(get("/api/v1/people/certificates/safety-gaps").with(as(w.hr())))
                .andExpect(jsonPath("$[?(@.personId == '" + person + "')]").isEmpty());

        // revoke, then remove
        @SuppressWarnings("unchecked")
        int v = ((List<Integer>) JsonPath.read(body(mvc.perform(get(url).with(as(w.hr())))),
                "$[?(@.id == '" + cpa + "')].version")).getFirst();
        postJson(w.hr(), url + "/" + cpa + "/revoke", "{\"version\": " + v + "}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REVOKED"));
        mvc.perform(delete(url + "/" + cpa).with(as(w.hr()))).andExpect(status().isNoContent());
    }

    // ------------------------------------------------------------------------------------------- BR-PPL-012

    @Test
    void vneidVerificationRecordsTheOutcomeAndOnlyFieldNames() throws Exception {
        World w = world("ppl2-vneid");
        UUID person = w.emp().personId();
        // the fixture person: Nguyễn An, born 1990-05-17, gender F; give them a national id through the API
        mvc.perform(get("/api/v1/people/identity-verification/capabilities").with(as(w.hr())))
                .andExpect(jsonPath("$.vneidAvailable").value(true));
        int v = JsonPath.read(body(mvc.perform(get(P + person).with(as(w.hr())))), "$.version");
        putJson(w.hr(), P + person + "/identifiers", """
                {"version": %d, "set": {"nationalIdType": "CCCD", "nationalId": "079090001234"}}""".formatted(v))
                .andExpect(status().isOk());
        String url = P + person + "/identity-verifications";
        postJson(w.hr(), url, """
                {"method": "VNEID_NFC", "capturedData": "079090001234||NGUYEN AN|17051990|Nữ|HCM|01012022"}""")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.outcome").value("VERIFIED"))
                .andExpect(jsonPath("$.assuranceLevel").value(2))
                .andExpect(jsonPath("$.matchedFields.length()").value(4));
        assertThat(ADMIN.queryForObject("select verification_status from hr.person where id = ?", String.class, person))
                .isEqualTo("VNEID_VERIFIED");
        postJson(w.hr(), url, """
                {"method": "VNEID_QR", "capturedData": "079090001234||Nguyễn An|18051990|Nữ|HCM|01012022"}""")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.outcome").value("MISMATCH"))
                .andExpect(jsonPath("$.mismatchedFields[0]").value("birth_date"));
        postJson(w.hr(), url, """
                {"method": "VNEID_QR", "capturedData": "FAIL"}""")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.outcome").value("FAILED"))
                .andExpect(jsonPath("$.failureReason").value("identity-not-confirmed"));
        assertThat(ADMIN.queryForObject("select verification_status from hr.person where id = ?", String.class, person))
                .isEqualTo("MISMATCH");
        postJson(w.hr(), url, """
                {"method": "PAPER", "capturedData": "x"}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-method"));
        mvc.perform(get(url).with(as(w.hr()))).andExpect(jsonPath("$.length()").value(3));
        // identity values are never stored or published
        assertThat(ADMIN.queryForList("select row_to_json(v)::text from hr.identity_verification v where tenant_id = ?",
                String.class, w.tenant())).noneMatch(r -> r.contains("079090001234") || r.contains("NGUYEN"));
        assertThat(ADMIN.queryForList("""
                select payload::text from hr.outbox_event where tenant_id = ? and event_type = 'people.IdentityVerified'""",
                String.class, w.tenant())).hasSize(3).noneMatch(r -> r.contains("079090001234"));
    }
}
