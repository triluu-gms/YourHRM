package vn.yourhrm.recruitment.planning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.recruitment.planning.PlanningWorld.BASE;
import static vn.yourhrm.recruitment.planning.PlanningWorld.as;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * D-rec-r5-dev1-03: the response reports {@code candidateReused} when such a profile (or an e-mail match) was used
 * instead of the request's candidate data; an explicit {@code candidateId} is not "re-used" (D-rec-r6-dev1-01).
 *
 * <p>D-rec-r4-dev1-01: a recruiter adding an employee ({@code internalEmploymentId}, no {@code candidateId}) re-uses the
 * ACTIVE profile of the employee's earlier internal application, as the internal board does.
 *
 * <p>D-rec-r3-dev1-02: a recruiter adding an application with {@code internalEmploymentId} gets the same 409
 * {@code already-applied} (with the existing application) as the internal job board when the employee already has an
 * application to the opening, checked before anything is written rather than the unique index
 * {@code application_internal_employment_uq} answering a generic {@code data-conflict}.
 */
class InternalApplicantHrIntakeIT extends IntegrationTest {

    record World(PlanningWorld w, TestUser recruiter, TestUser employee, UUID employment, UUID first,
            UUID second) {
    }

    ResultActions send(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(u)).contentType(MediaType.APPLICATION_JSON)
                .content(json == null ? "{}" : json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    static UUID id(ResultActions r, String path) throws Exception {
        return UUID.fromString(JsonPath.read(body(r), path));
    }

    UUID internalOpening(PlanningWorld w, UUID req, String title) throws Exception {
        UUID o = id(send(w.planner(), "/openings", """
                {"requisitionId":"%s","vacancies":1,"titleVi":"%s","visibility":"INTERNAL"}""".formatted(req, title))
                .andExpect(status().isCreated()), "$.id");
        send(w.planner(), "/openings/" + o + "/open", null).andExpect(status().isOk());
        UUID p = id(send(w.planner(), "/openings/" + o + "/postings", "{\"channel\":\"INTERNAL_BOARD\"}")
                .andExpect(status().isCreated()), "$.id");
        send(w.planner(), "/postings/" + p + "/publish", null).andExpect(status().isOk());
        return o;
    }

    World world(String slug) throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, slug);
        UUID req = id(send(w.planner(), "/requisitions", """
                {"legalEntityId":"%s","orgUnitId":"%s","positionId":"%s","gradeId":"%s","vacancies":3,
                 "reason":"NEW","targetStartDate":"2027-03-01","salaryMin":22000000,"salaryMax":28000000}"""
                .formatted(w.le(), w.unit().id(), UUID.randomUUID(), w.grade())).andExpect(status().isCreated()),
                "$.id");
        send(w.planner(), "/requisitions/" + req + "/submit", null).andExpect(status().isOk());
        PlanningWorld.decide(mvc, ADMIN, w.manager(), req, "APPROVE");
        UUID first = internalOpening(w, req, "Trưởng nhóm kế toán");
        UUID second = internalOpening(w, req, "Kiểm soát nội bộ");

        PeopleFixtures people = new PeopleFixtures(ADMIN, FIX);
        UUID person = people.person(w.tenant(), "Trần", "Bình", LocalDate.parse("1992-05-01"));
        UUID employment = people.employment(w.tenant(), person, w.le(), "E-300", LocalDate.parse("2024-01-01"),
                "ACTIVE");
        TestUser employee = w.userWith(FIX, "SELF", List.of(), RecruitmentPermissions.INTERNAL_BOARD_SELF);
        ADMIN.update("update core.user_account set employment_id = ?, person_id = ? where id = ?", employment, person,
                employee.userId());
        TestUser recruiter = w.userWith(FIX, "TENANT", List.of(), RecruitmentPermissions.CANDIDATE_VIEW,
                RecruitmentPermissions.CANDIDATE_MANAGE, RecruitmentPermissions.APPLICATION_VIEW,
                RecruitmentPermissions.APPLICATION_MANAGE, RecruitmentPermissions.PRIVACY_UPDATE);
        return new World(w, recruiter, employee, employment, first, second);
    }

    /** The recruiter adds the employee as a new candidate (no e-mail) to {@code opening}. */
    ResultActions hrAdd(World x, UUID opening, String candidateFields) throws Exception {
        return send(x.recruiter(), "/applications", """
                {"openingId":"%s","sourceChannel":"MANUAL","internalEmploymentId":"%s",%s}"""
                .formatted(opening, x.employment(), candidateFields));
    }

    ResultActions applyInternal(World x, UUID opening) throws Exception {
        var b = multipart(BASE + "/internal-board/jobs/" + opening + "/apply")
                .file(new MockMultipartFile("application", "", MediaType.APPLICATION_JSON_VALUE,
                        ("{\"employmentId\":\"" + x.employment() + "\"}").getBytes(StandardCharsets.UTF_8)));
        return mvc.perform(b.with(as(x.employee())));
    }

    int candidates(World x) {
        return ADMIN.queryForObject("select count(*) from rec.candidate where tenant_id = ?", Integer.class,
                x.w().tenant());
    }

    @Test
    void theRecruiterAddingTheSameEmployeeTwiceGetsAlreadyAppliedWithTheExistingApplication() throws Exception {
        World x = world("rec-hr-dup");
        String added = body(hrAdd(x, x.first(), "\"candidate\":{\"fullName\":\"Trần Bình\"}")
                .andExpect(status().isCreated()));
        UUID application = UUID.fromString(JsonPath.read(added, "$.applicationId"));
        UUID candidate = UUID.fromString(JsonPath.read(added, "$.candidateId"));

        // a second, new profile for the same employee: refused before the candidate is written
        hrAdd(x, x.first(), "\"candidate\":{\"fullName\":\"Tran Binh\"}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already-applied"))
                .andExpect(jsonPath("$.applicationId").value(application.toString()))
                .andExpect(jsonPath("$.candidateId").value(candidate.toString()));
        assertThat(candidates(x)).isEqualTo(1);
        // the existing profile again: the same answer
        hrAdd(x, x.first(), "\"candidateId\":\"" + candidate + "\"").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already-applied"))
                .andExpect(jsonPath("$.applicationId").value(application.toString()));

        // another opening with the existing profile: a second application of the same candidate
        String other = body(hrAdd(x, x.second(), "\"candidateId\":\"" + candidate + "\"")
                .andExpect(status().isCreated()));
        assertThat(JsonPath.<String>read(other, "$.candidateId")).isEqualTo(candidate.toString());
        assertThat(ADMIN.queryForList("""
                select job_opening_id from rec.application where tenant_id = ? and internal_employment_id = ?""",
                UUID.class, x.w().tenant(), x.employment())).containsExactlyInAnyOrder(x.first(), x.second());
    }

    @Test
    void theRecruiterCannotAddAnEmployeeWhoAlreadyAppliedOnTheInternalBoard() throws Exception {
        World x = world("rec-hr-after-board");
        UUID application = id(applyInternal(x, x.first()).andExpect(status().isCreated()), "$.applicationId");
        UUID candidate = ADMIN.queryForObject("select candidate_id from rec.application where id = ?", UUID.class,
                application);

        // the recruiter, not knowing the board profile, creates another one: refused, nothing written
        hrAdd(x, x.first(), "\"candidate\":{\"fullName\":\"Trần Bình\",\"email\":\"binh@example.com\"}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already-applied"))
                .andExpect(jsonPath("$.applicationId").value(application.toString()))
                .andExpect(jsonPath("$.candidateId").value(candidate.toString()));
        assertThat(candidates(x)).isEqualTo(1);

        // another opening: 201, re-using the board profile (D-rec-r4-dev1-01)
        String other = body(hrAdd(x, x.second(), "\"candidate\":{\"fullName\":\"Trần Bình\"}")
                .andExpect(status().isCreated()));
        UUID otherApp = UUID.fromString(JsonPath.read(other, "$.applicationId"));
        assertThat(JsonPath.<String>read(other, "$.candidateId")).isEqualTo(candidate.toString());
        assertThat(ADMIN.queryForMap("""
                select is_internal, internal_employment_id, job_opening_id from rec.application where id = ?""",
                otherApp)).containsEntry("is_internal", true).containsEntry("internal_employment_id", x.employment())
                .containsEntry("job_opening_id", x.second());
        // and the employee applying to that opening on the board now gets already-applied too
        applyInternal(x, x.second()).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already-applied"))
                .andExpect(jsonPath("$.applicationId").value(otherApp.toString()));
    }

    /** The recruiter adds someone who is not an employee (a plain external profile) to {@code opening}. */
    UUID externalCandidate(World x, UUID opening, String fullName) throws Exception {
        return id(send(x.recruiter(), "/applications", """
                {"openingId":"%s","sourceChannel":"MANUAL","candidate":{"fullName":"%s"}}"""
                .formatted(opening, fullName)).andExpect(status().isCreated()), "$.candidateId");
    }

    @Test
    void theRecruiterAddingAnEmployeeToAnotherOpeningReusesTheBoardProfile() throws Exception {
        World x = world("rec-hr-reuse-board");
        UUID application = id(applyInternal(x, x.first()).andExpect(status().isCreated()), "$.applicationId");
        UUID candidate = ADMIN.queryForObject("select candidate_id from rec.application where id = ?", UUID.class,
                application);
        String boardName = ADMIN.queryForObject("select full_name from rec.candidate where id = ?", String.class,
                candidate);
        assertThat(candidates(x)).isEqualTo(1);

        // no candidateId: the board profile is re-used, the request's candidate data neither creates another profile
        // nor overwrites it
        String added = body(hrAdd(x, x.second(), "\"candidate\":{\"fullName\":\"Tran Binh khac\"}")
                .andExpect(status().isCreated()));
        assertThat(JsonPath.<String>read(added, "$.candidateId")).isEqualTo(candidate.toString());
        // D-rec-r5-dev1-03: the response says the existing profile was used
        assertThat(JsonPath.<Boolean>read(added, "$.candidateReused")).isTrue();
        assertThat(JsonPath.<Boolean>read(added, "$.candidateCreated")).isFalse();
        assertThat(candidates(x)).isEqualTo(1);
        assertThat(ADMIN.queryForObject("select full_name from rec.candidate where id = ?", String.class, candidate))
                .isEqualTo(boardName);
    }

    @Test
    void theRecruiterAddingAnEmployeeToTwoOpeningsKeepsOneProfile() throws Exception {
        World x = world("rec-hr-reuse-hr");
        String first = body(hrAdd(x, x.first(), "\"candidate\":{\"fullName\":\"Trần Bình\"}")
                .andExpect(status().isCreated()));
        UUID candidate = UUID.fromString(JsonPath.read(first, "$.candidateId"));
        assertThat(JsonPath.<Boolean>read(first, "$.candidateCreated")).isTrue();
        assertThat(JsonPath.<Boolean>read(first, "$.candidateReused")).isFalse();
        // the second add needs no candidate data at all
        String second = body(send(x.recruiter(), "/applications", """
                {"openingId":"%s","sourceChannel":"MANUAL","internalEmploymentId":"%s"}"""
                .formatted(x.second(), x.employment())).andExpect(status().isCreated()));
        assertThat(JsonPath.<String>read(second, "$.candidateId")).isEqualTo(candidate.toString());
        assertThat(JsonPath.<Boolean>read(second, "$.candidateReused")).isTrue();
        assertThat(candidates(x)).isEqualTo(1);
        assertThat(ADMIN.queryForList("""
                select distinct candidate_id from rec.application where tenant_id = ? and internal_employment_id = ?""",
                UUID.class, x.w().tenant(), x.employment())).containsExactly(candidate);
    }

    @Test
    void withoutAnEarlierApplicationAProfileIsCreatedAndAnExplicitCandidateIdWins() throws Exception {
        World x = world("rec-hr-reuse-none");
        UUID other = externalCandidate(x, x.second(), "Lê Hoa");   // someone else's application, not internal
        assertThat(candidates(x)).isEqualTo(1);

        String added = body(hrAdd(x, x.first(), "\"candidate\":{\"fullName\":\"Trần Bình\"}")
                .andExpect(status().isCreated()));
        UUID candidate = UUID.fromString(JsonPath.read(added, "$.candidateId"));
        assertThat(candidate).isNotEqualTo(other);
        assertThat(JsonPath.<Boolean>read(added, "$.candidateCreated")).isTrue();
        assertThat(JsonPath.<Boolean>read(added, "$.candidateReused")).isFalse();
        assertThat(candidates(x)).isEqualTo(2);

        // an explicit candidateId is respected even though the employee already has a profile
        UUID third = internalOpening(x.w(), ADMIN.queryForObject(
                "select requisition_id from rec.job_opening where id = ?", UUID.class, x.first()), "Thủ quỹ");
        String explicit = body(hrAdd(x, third, "\"candidateId\":\"" + other + "\"")
                .andExpect(status().isCreated()));
        assertThat(JsonPath.<String>read(explicit, "$.candidateId")).isEqualTo(other.toString());
        // the recruiter chose that profile: not reported as re-used (D-rec-r6-dev1-01)
        assertThat(JsonPath.<Boolean>read(explicit, "$.candidateReused")).isFalse();
        assertThat(JsonPath.<Boolean>read(explicit, "$.candidateCreated")).isFalse();
        assertThat(candidates(x)).isEqualTo(2);
    }

    @Test
    void anAnonymisedEarlierProfileIsNeverReused() throws Exception {
        World x = world("rec-hr-reuse-anon");
        UUID application = id(applyInternal(x, x.first()).andExpect(status().isCreated()), "$.applicationId");
        UUID old = ADMIN.queryForObject("select candidate_id from rec.application where id = ?", UUID.class,
                application);
        mvc.perform(post(BASE + "/candidates/" + old + "/anonymise").with(as(x.recruiter())))
                .andExpect(status().isOk());

        String added = body(hrAdd(x, x.second(), "\"candidate\":{\"fullName\":\"Trần Bình\"}")
                .andExpect(status().isCreated()));
        UUID fresh = UUID.fromString(JsonPath.read(added, "$.candidateId"));
        assertThat(fresh).isNotEqualTo(old);
        assertThat(JsonPath.<Boolean>read(added, "$.candidateReused")).isFalse();
        assertThat(candidates(x)).isEqualTo(2);
        assertThat(ADMIN.queryForObject("select status from rec.candidate where id = ?", String.class, old))
                .isEqualTo("ANONYMISED");
    }
}
