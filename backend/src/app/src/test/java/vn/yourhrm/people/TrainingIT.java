package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Training (BR-PPL-100..102): course catalogue and classes, HR nomination and ESS self-enrolment approved by the line
 * manager ({@code hr.TRAINING_ENROLMENT}), attendance and results, completion into the training record and the
 * certificate, the training commitment (Labour Code Art. 62) with its refund on early leave
 * ({@code people.TrainingRefundRequested} / {@code TrainingRefundCancelled}) and the mandatory-training compliance report.
 */
class TrainingIT extends SeparationTestBase {

    static final String BASE = "/api/v1/people";

    ResultActions putJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(put(path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json))
                .andDo(FAIL_ON_500);
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(body(r), "$.id"));
    }

    @Override
    World world(String name) {
        World w = super.world(name);
        // the certificate type a course issues is a value of code list CERTIFICATE_TYPE (BR-PPL-019)
        ADMIN.update("""
                insert into core.code_list (list_code, name_vi, name_en, is_tenant_extensible, owner_module)
                values ('CERTIFICATE_TYPE', 'CERTIFICATE_TYPE', 'CERTIFICATE_TYPE', true, 'hr') on conflict do nothing""");
        ADMIN.update("""
                insert into core.code_value (tenant_id, list_code, value_code, label_vi, label_en)
                values (?, 'CERTIFICATE_TYPE', 'OSH_CARD', 'Thẻ an toàn lao động', 'OSH card') on conflict do nothing""",
                w.tenant());
        return w;
    }

    static int sessionVersion(UUID session) {
        return ADMIN.queryForObject("select version from hr.training_session where id = ?", Integer.class, session);
    }

    static int bondVersion(UUID bond) {
        return ADMIN.queryForObject("select version from hr.training_bond where id = ?", Integer.class, bond);
    }

    ResultActions move(World w, UUID session, String to) throws Exception {
        return postJson(w.hr(), BASE + "/training-sessions/" + session + "/status",
                "{\"status\":\"" + to + "\",\"version\":" + sessionVersion(session) + "}");
    }

    UUID course(World w) throws Exception {
        postJson(w.hr(), BASE + "/training-courses",
                "{\"code\":\"ATLD\",\"name\":\"An toàn lao động\",\"issuesCertificate\":true}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("certificate-type-required"));
        UUID course = id(postJson(w.hr(), BASE + "/training-courses", """
                {"code":"ATLD","name":"An toàn lao động nhóm 3","category":"SAFETY","deliveryMode":"INTERNAL",
                 "durationHours":16,"defaultCostAmount":2000000,"currencyCode":"VND","validityMonths":12,
                 "issuesCertificate":true,"certificateTypeCode":"OSH_CARD","safetyTraining":true,
                 "safetyGroupCode":"3"}""").andExpect(status().isCreated())
                .andExpect(jsonPath("$.validityMonths").value(12)));
        postJson(w.hr(), BASE + "/training-courses", "{\"code\":\"ATLD\",\"name\":\"x\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("duplicate-code"));
        return course;
    }

    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void aClassRunsFromNominationAndSelfEnrolmentToTheTrainingRecordAndCertificate() throws Exception {
        World w = world("trn-class");
        UUID course = course(w);
        Employee other = PPL.employee(w.tenant(), w.le(), w.unit(), "Lê", "Cường", HIRED);
        TestUser employeeUser = PPL.userWith(w.tenant(), "SELF", List.of(), PeoplePermissions.ESS_VIEW,
                PeoplePermissions.ESS_REQUEST);
        PPL.link(employeeUser, other);
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?",
                w.approver().userId(), w.unit().id());

        // class: dates, hours and capacity validated
        postJson(w.hr(), BASE + "/training-sessions", """
                {"courseId":"%s","code":"ATLD-01","title":"x","startDate":"2026-03-10","endDate":"2026-03-09",
                 "totalHours":16}""".formatted(course))
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("invalid-period"));
        UUID session = id(postJson(w.hr(), BASE + "/training-sessions", """
                {"courseId":"%s","legalEntityId":"%s","code":"ATLD-01","title":"ATLĐ tháng 3",
                 "startDate":"2026-03-09","endDate":"2026-03-10","totalHours":16,"capacity":2,
                 "costAmount":4000000,"enrolmentMode":"BOTH","minAttendancePct":80}""".formatted(course, w.le()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PLANNED"))
                .andExpect(jsonPath("$.currencyCode").value("VND")));

        // HR nominates the first employee; the second asks for a seat through ESS once the class is open
        postJson(w.hr(), BASE + "/training-sessions/" + session + "/enrolments",
                "{\"employmentIds\":[\"" + w.emp().employmentId() + "\"]}")
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].status").value("ENROLLED"))
                .andExpect(jsonPath("$[0].source").value("NOMINATED"));
        postJson(w.hr(), BASE + "/training-sessions/" + session + "/enrolments",
                "{\"employmentIds\":[\"" + w.emp().employmentId() + "\"]}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("already-enrolled"));
        postJson(employeeUser, BASE + "/me/training-sessions/" + session + "/enrol", "{}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("enrolment-closed"));
        move(w, session, "OPEN").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("OPEN"));
        mvc.perform(get(BASE + "/me/training-sessions").with(as(employeeUser))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1));
        UUID mine = id(postJson(employeeUser, BASE + "/me/training-sessions/" + session + "/enrol",
                "{\"note\":\"Cần cho vị trí mới\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING_APPROVAL")));
        decide(w.approver(), mine, "APPROVE");
        mvc.perform(get(BASE + "/me/training-enrolments").with(as(employeeUser)))
                .andExpect(jsonPath("$[0].status").value("ENROLLED"));
        // the class is full
        Employee third = PPL.employee(w.tenant(), w.le(), w.unit(), "Phạm", "Dũng", HIRED);
        postJson(w.hr(), BASE + "/training-sessions/" + session + "/enrolments",
                "{\"employmentIds\":[\"" + third.employmentId() + "\"]}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("session-full"));

        // attendance while the class runs; results default from the attendance against the 80 % minimum
        UUID first = ADMIN.queryForObject("select id from hr.training_enrolment where employment_id = ?", UUID.class,
                w.emp().employmentId());
        move(w, session, "IN_PROGRESS").andExpect(status().isOk());
        putJson(w.hr(), BASE + "/training-sessions/" + session + "/attendance", """
                [{"enrolmentId":"%1$s","date":"2026-03-09","hours":8},
                 {"enrolmentId":"%1$s","date":"2026-03-10","hours":8},
                 {"enrolmentId":"%2$s","date":"2026-03-09","hours":8},
                 {"enrolmentId":"%2$s","date":"2026-03-10","hours":0,"present":false}]""".formatted(first, mine))
                .andExpect(status().isOk());
        putJson(w.hr(), BASE + "/training-sessions/" + session + "/attendance",
                "[{\"enrolmentId\":\"" + first + "\",\"date\":\"2026-03-11\",\"hours\":8}]")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("invalid-date"));
        String list = body(mvc.perform(get(BASE + "/training-sessions/" + session + "/enrolments").with(as(w.hr())))
                .andExpect(status().isOk()));
        assertThat(JsonPath.<List<Double>>read(list, "$[?(@.id=='" + first + "')].attendancePct"))
                .containsExactly(100.0);
        assertThat(JsonPath.<List<Double>>read(list, "$[?(@.id=='" + mine + "')].attendancePct"))
                .containsExactly(50.0);
        putJson(w.hr(), BASE + "/training-sessions/" + session + "/results",
                "[{\"enrolmentId\":\"" + first + "\",\"resultCode\":\"PASS\",\"score\":9}]")
                .andExpect(status().isOk());

        // completion: PASS → training record + certificate; the other one FAILED (attendance below the minimum)
        postJson(w.hr(), BASE + "/training-sessions/" + session + "/complete",
                "{\"version\":" + sessionVersion(session) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.passed").value(1))
                .andExpect(jsonPath("$.failed").value(1)).andExpect(jsonPath("$.certificates").value(1))
                .andExpect(jsonPath("$.session.status").value("COMPLETED"));
        var record = ADMIN.queryForMap("""
                select course_code, result_code, certificate_id, valid_until, enrolment_id from hr.training_record
                 where employment_id = ?""", w.emp().employmentId());
        assertThat(record).containsEntry("course_code", "ATLD").containsEntry("result_code", "PASS")
                .containsEntry("enrolment_id", first);
        assertThat(record.get("certificate_id")).isNotNull();
        assertThat(ADMIN.queryForObject("select count(*) from hr.training_record where employment_id = ?",
                Integer.class, other.employmentId())).isZero();
        assertThat(ADMIN.queryForObject("select status from hr.training_enrolment where id = ?", String.class, mine))
                .isEqualTo("FAILED");
        mvc.perform(get(BASE + "/employments/" + w.emp().employmentId() + "/training-records").with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].courseCode").value("ATLD"));
        move(w, session, "CANCELLED").andExpect(status().isConflict());
    }

    @Test
    void aTrainingCommitmentTurnsIntoARefundOnResignationAndRevertsWhenTheResignationIsCancelled()
            throws Exception {
        World w = world("trn-bond");
        UUID course = course(w);
        UUID session = id(postJson(w.hr(), BASE + "/training-sessions", """
                {"courseId":"%s","code":"MBA-01","title":"Quản trị","startDate":"2026-01-05","endDate":"2026-01-06",
                 "totalHours":16,"costAmount":36500000}""".formatted(course)).andExpect(status().isCreated()));
        postJson(w.hr(), BASE + "/training-sessions/" + session + "/enrolments",
                "{\"employmentIds\":[\"" + w.emp().employmentId() + "\"]}").andExpect(status().isOk());
        UUID enrolment = ADMIN.queryForObject("select id from hr.training_enrolment where session_id = ?", UUID.class,
                session);

        // the commitment defaults from the class: cost per head, starts the day after the class
        postJson(w.hr(), BASE + "/training-bonds", "{\"enrolmentId\":\"" + enrolment + "\",\"commitmentMonths\":0}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("invalid-commitment"));
        UUID bond = id(postJson(w.hr(), BASE + "/training-bonds",
                "{\"enrolmentId\":\"" + enrolment + "\",\"commitmentMonths\":12}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.trainingCostAmount").value(36500000))
                .andExpect(jsonPath("$.commitmentStart").value("2026-01-07"))
                .andExpect(jsonPath("$.commitmentEnd").value("2027-01-06"))
                .andExpect(jsonPath("$.refundMethod").value("PRO_RATA")));
        postJson(w.hr(), BASE + "/training-bonds/" + bond + "/sign",
                "{\"signedDate\":\"2026-01-05\",\"version\":" + bondVersion(bond) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));

        // resignation (employee-initiated) on 2026-03-01: 311 of 365 days not served → refund requested at once
        UUID separation = scheduled(w, attrs("EMPLOYEE_RESIGNATION", "2026-01-10", "2026-03-01", null));
        var row = ADMIN.queryForMap("select status, refund_amount, separation_id from hr.training_bond where id = ?",
                bond);
        assertThat(row).containsEntry("status", "REFUND_REQUESTED").containsEntry("separation_id", separation);
        assertThat((BigDecimal) row.get("refund_amount")).isEqualByComparingTo("31100000");
        List<java.util.Map<String, Object>> requested = events(w.tenant(), "people.TrainingRefundRequested");
        assertThat(requested).hasSize(1);
        assertThat((String) requested.getFirst().get("payload")).contains("\"refundAmount\":31100000")
                .contains("\"bondId\":\"" + bond + "\"");

        // the resignation is withdrawn: the bond is ACTIVE again and the refund is cancelled
        postJson(w.hr(), BASE + "/separations/" + separation + "/cancel",
                "{\"version\":" + version(separation) + ",\"reason\":\"Ở lại\"}").andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select status from hr.training_bond where id = ?", String.class, bond))
                .isEqualTo("ACTIVE");
        assertThat(events(w.tenant(), "people.TrainingRefundCancelled")).hasSize(1);

        // the employee sees the commitment in ESS
        TestUser me = PPL.userWith(w.tenant(), "SELF", List.of(), PeoplePermissions.ESS_VIEW);
        PPL.link(me, w.emp());
        mvc.perform(get(BASE + "/me/training-bonds").with(as(me))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(bond.toString()))
                .andExpect(jsonPath("$[0].status").value("ACTIVE"));
    }

    @Test
    void anEmployerInitiatedTerminationPutsTheRefundUnderReviewForHrToWaive() throws Exception {
        World w = world("trn-review");
        UUID bond = id(postJson(w.hr(), BASE + "/training-bonds", """
                {"employmentId":"%s","title":"Đào tạo nước ngoài","trainingCostAmount":12000000,
                 "commitmentMonths":24,"commitmentStart":"2025-06-01","refundMethod":"FULL"}"""
                .formatted(w.emp().employmentId())).andExpect(status().isCreated()));
        postJson(w.hr(), BASE + "/training-bonds/" + bond + "/sign",
                "{\"signedDate\":\"2025-05-30\",\"version\":" + bondVersion(bond) + "}").andExpect(status().isOk());
        scheduled(w, attrs("MUTUAL_AGREEMENT", "2026-01-10", "2026-03-01", null));
        assertThat(ADMIN.queryForMap("select status, refund_amount from hr.training_bond where id = ?", bond))
                .containsEntry("status", "REFUND_REVIEW");
        assertThat(events(w.tenant(), "people.TrainingRefundRequested")).isEmpty();
        postJson(w.hr(), BASE + "/training-bonds/" + bond + "/waive",
                "{\"version\":" + bondVersion(bond) + "}")
                .andExpect(status().is(422));
        postJson(w.hr(), BASE + "/training-bonds/" + bond + "/waive",
                "{\"reason\":\"Thỏa thuận chấm dứt\",\"version\":" + bondVersion(bond) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("WAIVED"));
    }

    @Test
    void theComplianceReportShowsMissingGraceCompliantAndExpiredMandatoryTraining() throws Exception {
        World w = world("trn-compliance");
        UUID course = course(w);
        Employee newcomer = PPL.employee(w.tenant(), w.le(), w.unit(), "Võ", "Hà", LocalDate.of(2026, 3, 20));
        UUID req = id(postJson(w.hr(), BASE + "/training-requirements", """
                {"code":"OSH-3","name":"ATLĐ nhóm 3 bắt buộc","courseId":"%s","legalEntityId":"%s",
                 "newHireGraceDays":30,"alertDaysBefore":30}""".formatted(course, w.le()))
                .andExpect(status().isCreated()));
        postJson(w.hr(), BASE + "/training-requirements", """
                {"code":"BAD","name":"x","courseId":"%s","appliesTo":{"grades":["X"]}}""".formatted(course))
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("invalid-applies-to"));
        assertThat(req).isNotNull();

        mvc.perform(get(BASE + "/training-compliance").param("asOf", "2026-04-01").with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.employmentId=='" + w.emp().employmentId() + "')].status").value("MISSING"))
                .andExpect(jsonPath("$[?(@.employmentId=='" + newcomer.employmentId() + "')].status").value("GRACE"));

        // a manual record (external training) with the course validity
        postJson(w.hr(), BASE + "/training-records", """
                {"employmentId":"%s","courseId":"%s","provider":"Trung tâm ATVSLĐ","startDate":"2026-04-10",
                 "endDate":"2026-04-11","hours":16,"resultCode":"PASS"}""".formatted(w.emp().employmentId(), course))
                .andExpect(status().isCreated());
        mvc.perform(get(BASE + "/training-compliance").param("asOf", "2026-05-01").with(as(w.hr())))
                .andExpect(jsonPath("$[?(@.employmentId=='" + w.emp().employmentId() + "')].status")
                        .value("COMPLIANT"))
                .andExpect(jsonPath("$[?(@.employmentId=='" + newcomer.employmentId() + "')].status")
                        .value("MISSING"));
        mvc.perform(get(BASE + "/training-compliance").param("asOf", "2027-03-25").with(as(w.hr())))
                .andExpect(jsonPath("$[?(@.employmentId=='" + w.emp().employmentId() + "')].status")
                        .value("EXPIRING"));
        mvc.perform(get(BASE + "/training-compliance").param("asOf", "2027-05-01").param("status", "EXPIRED")
                        .with(as(w.hr())))
                .andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get(BASE + "/training-compliance/export").param("asOf", "2026-05-01").with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/csv"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("OSH-3")));

        // out of the scope: a user without the training permission
        TestUser outsider = PPL.userWith(w.tenant(), "TENANT", List.of(), PeoplePermissions.ESS_VIEW);
        mvc.perform(get(BASE + "/training-compliance").with(as(outsider))).andExpect(status().isForbidden());
    }
}
