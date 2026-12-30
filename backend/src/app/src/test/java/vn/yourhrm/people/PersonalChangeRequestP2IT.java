package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.core.api.DocumentScanResults;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * ESS personal-data change requests (BR-PPL-022, Dev2 ppl-p2): direct updates for the configured groups, HR approval
 * through Core workflow {@code hr.PERSONAL_DATA_CHANGE} for the others, evidence rules, one open request per group,
 * withdrawal, and sealed values (no plaintext in the table or the events).
 */
class PersonalChangeRequestP2IT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final String ME = "/api/v1/people/me/change-requests";

    @Autowired
    DocumentScanResults scans;

    record World(UUID tenant, Employee emp, TestUser hr, TestUser approver, TestUser me) {
    }

    @BeforeAll
    static void reference() {
        PersonTestData.adminUnits(ADMIN);
    }

    World world(String name) {
        UUID tenant = FIX.tenant(name);
        ProfileP2IT.codes(tenant);
        UUID le = FIX.legalEntity(tenant, "LE");
        OrgUnit unit = FIX.orgUnit(tenant, "U", null, le, null, TestFixtures.EPOCH, null);
        Employee emp = PPL.employee(tenant, le, unit, "Nguyễn", "An", LocalDate.of(2025, 1, 6));
        List<String> codes = new ArrayList<>(FIX.allCorePermissions());
        codes.addAll(PPL.allHrPermissions());
        UUID role = FIX.role(tenant, "HR_ADMIN", false, codes.toArray(String[]::new));
        TestUser approver = FIX.user(tenant, "approver@test.local");
        FIX.assign(approver, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser me = PPL.userWith(tenant, "SELF", List.of(), PeoplePermissions.ESS_VIEW, PeoplePermissions.ESS_REQUEST);
        PPL.link(me, emp);
        return new World(tenant, emp, PPL.hrAdmin(tenant), approver, me);
    }

    ResultActions submit(TestUser u, String json) throws Exception {
        return mvc.perform(post(ME).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    void decide(TestUser approver, UUID subjectId, String action) throws Exception {
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, subjectId);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(approver))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"" + action + "\",\"comment\":\"đã kiểm tra\"}"))
                .andExpect(status().isNoContent());
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id"));
    }

    @Test
    void directGroupsApplyAtOnceAndOthersAfterHrApproval() throws Exception {
        World w = world("ppl2-pcr");
        // CONTACT is a direct group by default: applied at once, no workflow
        submit(w.me(), """
                {"requestType": "CONTACT", "values": {"contactType": "MOBILE", "value": "0903 111 222", "primary": true}}""")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("APPLIED"))
                .andExpect(jsonPath("$.directUpdate").value(true))
                .andExpect(jsonPath("$.workflowInstanceId").doesNotExist());
        assertThat(ADMIN.queryForObject("""
                select count(*) from hr.person_contact where person_id = ? and contact_type = 'MOBILE'""", Long.class,
                w.emp().personId())).isEqualTo(1L);
        // emergency contact added by the employee themself
        submit(w.me(), """
                {"requestType": "EMERGENCY_CONTACT", "values": {"action": "ADD", "fullName": "Trần Bình",
                 "relationshipCode": "SPOUSE", "phone": "0901234567"}}""")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("APPLIED"));
        mvc.perform(get("/api/v1/people/me/emergency-contacts").with(as(w.me())))
                .andExpect(jsonPath("$[0].fullName").value("Trần Bình"));

        // ADDRESS needs HR approval; applied with its effective date when approved
        UUID address = id(submit(w.me(), """
                {"requestType": "ADDRESS", "effectiveDate": "%s",
                 "values": {"addressType": "CURRENT", "provinceCode": "PT79", "communeCode": "PT79-001",
                            "addressLine": "5 Lê Lợi"}, "note": "chuyển nhà"}""".formatted(LocalDate.now()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                .andExpect(jsonPath("$.changedFields.length()").value(4)));
        // one open request per group
        submit(w.me(), """
                {"requestType": "ADDRESS", "values": {"addressType": "CURRENT", "provinceCode": "PT79"}}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("change-request-open"));
        mvc.perform(get("/api/v1/people/personal-change-requests?status=PENDING_APPROVAL").with(as(w.hr())))
                .andExpect(jsonPath("$[0].id").value(address.toString()))
                .andExpect(jsonPath("$[0].values.addressLine").value("5 Lê Lợi"));
        decide(w.approver(), address, "APPROVE");
        mvc.perform(get(ME).with(as(w.me()))).andExpect(jsonPath("$[?(@.id == '" + address + "')].status")
                .value("APPLIED"));
        assertThat(ADMIN.queryForObject("""
                select address_line from hr.person_address where person_id = ? and address_type = 'CURRENT'""",
                String.class, w.emp().personId())).isEqualTo("5 Lê Lợi");

        // values are sealed: no plaintext in the row, none in the events
        assertThat(ADMIN.queryForList("select row_to_json(r)::text from hr.personal_change_request r where tenant_id = ?",
                String.class, w.tenant()))
                // bytea columns come out as hex ("\\x..."), which may contain "0903" by chance: look past them
                .map(r -> r.replaceAll("\\\\\\\\x[0-9a-f]*", ""))
                .noneMatch(r -> r.contains("Lê Lợi") || r.contains("0903"));
    }

    @Test
    void evidenceRulesRejectionAndWithdrawal() throws Exception {
        World w = world("ppl2-pcr-ev");
        // NAME needs a supporting file
        submit(w.me(), """
                {"requestType": "NAME", "values": {"givenName": "Ân"}}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("evidence-required"));
        String doc = mvc.perform(multipart("/api/v1/people/me/change-requests/evidence")
                        .file(new MockMultipartFile("file", "giay-khai-sinh.pdf", "application/pdf",
                                "%PDF-1.4 test".getBytes()))
                        .with(as(w.me())))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID evidence = UUID.fromString(JsonPath.read(doc, "$.id"));
        UUID name = id(submit(w.me(), """
                {"requestType": "NAME", "values": {"givenName": "Ân"}, "evidenceDocumentId": "%s"}""".formatted(evidence))
                .andExpect(status().isCreated()));
        mvc.perform(get("/api/v1/people/personal-change-requests/" + name + "/evidence-link").with(as(w.hr())))
                .andExpect(status().isConflict());
        scans.report(w.tenant(), ADMIN.queryForObject(
                "select object_key from core.document_version where tenant_id = ? and document_id = ? and version_no = 1",
                String.class, w.tenant(), evidence), "CLEAN");
        mvc.perform(get("/api/v1/people/personal-change-requests/" + name + "/evidence-link").with(as(w.hr())))
                .andExpect(status().isOk());
        decide(w.approver(), name, "REJECT");
        mvc.perform(get(ME).with(as(w.me()))).andExpect(jsonPath("$[?(@.id == '" + name + "')].status")
                .value("REJECTED"))
                .andExpect(jsonPath("$[?(@.id == '" + name + "')].decisionNote").value("đã kiểm tra"));
        assertThat(ADMIN.queryForObject("select given_name from hr.person where id = ?", String.class,
                w.emp().personId())).isEqualTo("An");

        // approved name change: the previous names are kept on the request
        UUID name2 = id(submit(w.me(), """
                {"requestType": "NAME", "values": {"givenName": "Ân"}, "evidenceDocumentId": "%s"}""".formatted(evidence))
                .andExpect(status().isCreated()));
        decide(w.approver(), name2, "APPROVE");
        assertThat(ADMIN.queryForObject("select full_name from hr.person where id = ?", String.class,
                w.emp().personId())).isEqualTo("Nguyễn Ân");
        mvc.perform(get(ME).with(as(w.me()))).andExpect(jsonPath("$[?(@.id == '" + name2 + "')].previous.givenName")
                .value("An"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from hr.outbox_event where tenant_id = ? and event_type = 'people.PersonalDataChanged'
                   and payload->>'reason' = 'PERSON_UPDATED'""", Long.class, w.tenant())).isEqualTo(1L);

        // the employee withdraws a pending request
        UUID edu = id(submit(w.me(), """
                {"requestType": "EDUCATION", "values": {"qualificationLevelCode": "MASTER", "institutionName": "ĐH Kinh tế"},
                 "evidenceDocumentId": "%s"}""".formatted(evidence)).andExpect(status().isCreated()));
        mvc.perform(post(ME + "/" + edu + "/cancel").with(as(w.me()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        assertThat(ADMIN.queryForObject("select status from core.workflow_instance where subject_id = ?", String.class,
                edu)).isEqualTo("CANCELLED");

        // invalid shapes and HR-only endpoints
        submit(w.me(), """
                {"requestType": "SALARY", "values": {"x": 1}}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-request-type"));
        submit(w.me(), """
                {"requestType": "CONTACT", "values": {"contactType": "WORK_EMAIL", "value": "a@b.vn"}}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-contact-type"));
        mvc.perform(get("/api/v1/people/personal-change-requests").with(as(w.me()))).andExpect(status().isForbidden());
    }
}
