package vn.yourhrm.recruitment.planning;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.recruitment.planning.PlanningWorld.BASE;
import static vn.yourhrm.recruitment.planning.PlanningWorld.as;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.internal.opening.PostingService;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Openings and postings (BR-REC-013, 016, 018, 019): vacancies within the requisition, channel routing (internal,
 * manual, board via the stub connector), FAILED and retry, visibility, the discriminatory-content warning, and the
 * openings / postings following the requisition's hold, resume and close.
 */
class OpeningPostingIT extends IntegrationTest {

    @Autowired
    PostingService postings;

    ResultActions send(TestUser u, String method, String path, String json) throws Exception {
        var b = "PUT".equals(method) ? put(BASE + path) : post(BASE + path);
        return mvc.perform(b.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json == null ? "{}" : json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(body(r), "$.id"));
    }

    /** An UNPLANNED requisition for {@code vacancies}, submitted; approved when {@code approve}. */
    UUID requisition(PlanningWorld w, int vacancies, boolean approve) throws Exception {
        UUID req = id(send(w.planner(), "POST", "/requisitions", """
                {"legalEntityId":"%s","orgUnitId":"%s","positionId":"%s","gradeId":"%s","vacancies":%d,
                 "reason":"NEW","targetStartDate":"2027-03-01","jdText":"Phát triển phần mềm",
                 "hiringTeam":[{"userAccountId":"%s","role":"HIRING_MANAGER"}]}"""
                .formatted(w.le(), w.unit().id(), UUID.randomUUID(), w.grade(), vacancies, w.manager().userId()))
                .andExpect(status().isCreated()));
        send(w.planner(), "POST", "/requisitions/" + req + "/submit", null).andExpect(status().isOk());
        if (approve) {
            PlanningWorld.decide(mvc, ADMIN, w.manager(), req, "APPROVE");
        }
        return req;
    }

    UUID opening(PlanningWorld w, UUID req, String extra) throws Exception {
        return id(send(w.planner(), "POST", "/openings", """
                {"requisitionId":"%s","titleVi":"Lập trình viên Java"%s}""".formatted(req, extra))
                .andExpect(status().isCreated()));
    }

    UUID posting(PlanningWorld w, UUID opening, String channel, String extra) throws Exception {
        return id(send(w.planner(), "POST", "/openings/" + opening + "/postings",
                "{\"channel\":\"%s\"%s}".formatted(channel, extra)).andExpect(status().isCreated()));
    }

    static String postingStatus(UUID id) {
        return ADMIN.queryForObject("select status from rec.job_posting where id = ?", String.class, id);
    }

    static String openingStatus(UUID id) {
        return ADMIN.queryForObject("select status from rec.job_opening where id = ?", String.class, id);
    }

    @Test
    void openingsStayWithinTheRequisitionAndPostingsRouteByChannel() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-open");
        UUID pending = requisition(w, 1, false);
        send(w.planner(), "POST", "/openings", "{\"requisitionId\":\"%s\",\"titleVi\":\"X\"}".formatted(pending))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("requisition-not-approved"));

        UUID req = requisition(w, 3, true);
        UUID first = opening(w, req, ",\"vacancies\":2");
        send(w.planner(), "POST", "/openings", "{\"requisitionId\":\"%s\",\"titleVi\":\"Y\",\"vacancies\":2}"
                .formatted(req)).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("opening-vacancies-exceed-requisition"));
        UUID second = opening(w, req, "");   // defaults to what is left: 1
        assertThat(ADMIN.queryForObject("select sum(vacancies) from rec.job_opening where requisition_id = ?",
                Integer.class, req)).isLessThanOrEqualTo(3);
        mvc.perform(get(BASE + "/openings/" + first).with(as(w.planner()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(org.hamcrest.Matchers.startsWith("JOB-")))
                .andExpect(jsonPath("$.jdVi").value("Phát triển phần mềm"))
                .andExpect(jsonPath("$.hiringTeam[0].role").value("HIRING_MANAGER"));
        // stored as the DDL documents it, so the pipeline's "assigned openings" visibility matches the team
        assertThat(ADMIN.queryForObject("select jsonb_exists(hiring_team -> 0, 'user_account_id') from rec.job_opening where id = ?",
                Boolean.class, first)).isTrue();

        // a DRAFT opening is not posted
        UUID site = posting(w, first, "CAREER_SITE", "");
        send(w.planner(), "POST", "/postings/" + site + "/publish", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("opening-not-open"));
        send(w.planner(), "POST", "/openings/" + first + "/open", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPEN"));
        send(w.planner(), "POST", "/postings/" + site + "/publish", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"));
        send(w.planner(), "POST", "/openings/" + first + "/postings", "{\"channel\":\"CAREER_SITE\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("posting-exists"));

        // manual channel: the recruiter's URL; board: the stub connector's id and URL
        UUID fb = posting(w, first, "FACEBOOK", "");
        send(w.planner(), "POST", "/postings/" + fb + "/publish", "{\"url\":\"https://facebook.com/p/1\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.url").value("https://facebook.com/p/1"));
        UUID topcv = posting(w, first, "TOPCV", ",\"costAmount\":1500000");
        send(w.planner(), "POST", "/postings/" + topcv + "/publish", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.externalId").isNotEmpty()).andExpect(jsonPath("$.attempts").value(1));

        // BR-REC-018: a discriminatory term blocks until acknowledged
        send(w.planner(), "PUT", "/openings/" + first, "{\"requirements\":\"Ưu tiên nam, dưới 30 tuổi\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.contentWarnings.length()").value(2));
        UUID itviec = posting(w, first, "ITVIEC", "");
        send(w.planner(), "POST", "/postings/" + itviec + "/publish", null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("discriminatory-content"));
        assertThat(postingStatus(itviec)).isEqualTo("DRAFT");
        send(w.planner(), "POST", "/postings/" + itviec + "/publish", "{\"acknowledgeWarnings\":true}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PUBLISHED"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where object_id = ? and action = 'ACKNOWLEDGE_CONTENT_WARNING'""",
                Integer.class, itviec)).isEqualTo(1);

        // BR-REC-019: requisition on hold → opening on hold, every live posting down; resume → OPEN again
        send(w.planner(), "POST", "/requisitions/" + req + "/hold", "{\"reason\":\"Tạm dừng\"}")
                .andExpect(status().isOk());
        assertThat(openingStatus(first)).isEqualTo("ON_HOLD");
        assertThat(openingStatus(second)).isEqualTo("DRAFT");
        assertThat(List.of(site, fb, topcv, itviec)).allSatisfy(p -> assertThat(postingStatus(p))
                .isEqualTo("UNPUBLISHED"));
        send(w.planner(), "POST", "/requisitions/" + req + "/resume", null).andExpect(status().isOk());
        assertThat(openingStatus(first)).isEqualTo("OPEN");
        send(w.planner(), "POST", "/postings/" + site + "/publish", "{\"acknowledgeWarnings\":true}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PUBLISHED"));

        // close the requisition: both openings end, the posting comes down
        send(w.planner(), "POST", "/requisitions/" + req + "/close", "{\"reasonCode\":\"NO_LONGER_NEEDED\"}")
                .andExpect(status().isOk());
        assertThat(openingStatus(first)).isEqualTo("CLOSED");
        assertThat(openingStatus(second)).isEqualTo("CLOSED");
        assertThat(postingStatus(site)).isEqualTo("UNPUBLISHED");
        send(w.planner(), "POST", "/openings/" + first + "/open", null).andExpect(status().isConflict());
    }

    /**
     * NFR-REC-007: a refused board posting is retried with backoff; after the last retry the creator and the opening's
     * recruiters are told, each once, inactive accounts left out (REC-P2C-06).
     */
    @Test
    void refusedBoardPostingIsRetriedWithBackoffThenTheRecruiterIsNotified() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-retry");
        UUID req = requisition(w, 2, true);
        // the creator (planner) is also a recruiter of the opening; the HR admin's account is deactivated
        UUID o = opening(w, req, """
                ,"vacancies":1,"titleVi":"Kế toán [fail]","hiringTeam":[
                 {"userAccountId":"%s","role":"RECRUITER"},{"userAccountId":"%s","role":"RECRUITER"},
                 {"userAccountId":"%s","role":"RECRUITER"},{"userAccountId":"%s","role":"HIRING_MANAGER"}]"""
                .formatted(w.planner().userId(), w.manager().userId(), w.hrAdmin().userId(), UUID.randomUUID()));
        ADMIN.update("update core.user_account set status = 'DEACTIVATED' where tenant_id = ? and id = ?",
                w.tenant(), w.hrAdmin().userId());
        send(w.planner(), "POST", "/openings/" + o + "/open", null).andExpect(status().isOk());
        UUID li = posting(w, o, "LINKEDIN", "");
        Instant before = Instant.now();
        send(w.planner(), "POST", "/postings/" + li + "/publish", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.nextRetryAt").isNotEmpty());
        Instant first = nextRetry(li);
        assertThat(first).isBetween(before.plus(4, ChronoUnit.MINUTES), Instant.now().plus(6, ChronoUnit.MINUTES));

        TenantContext ctx = new TenantContext(w.tenant(), null, "rec-job-it", null, null);
        // not due yet: nothing tried
        assertThat(TenantContext.callWith(ctx, () -> postings.retryDue(first.minusSeconds(1)))).isZero();
        // four automatic retries, each waiting three times longer (5, 15, 45, 135 min)
        Instant at = first;
        for (int retry = 1; retry <= 4; retry++) {
            Instant now = at;
            assertThat(TenantContext.callWith(ctx, () -> postings.retryDue(now))).isEqualTo(1);
            assertThat(ADMIN.queryForObject("select auto_retries from rec.job_posting where id = ?", Integer.class,
                    li)).isEqualTo(retry);
            Instant next = nextRetry(li);
            if (retry < 4) {
                assertThat(Duration.between(now, next)).isEqualTo(Duration.ofMinutes(5L * (long) Math.pow(3, retry)));
                assertThat(notified(w, li)).isZero();
                at = next;
            } else {
                assertThat(next).isNull();
            }
        }
        assertThat(postingStatus(li)).isEqualTo("FAILED");
        assertThat(ADMIN.queryForObject("select attempts from rec.job_posting where id = ?", Integer.class, li))
                .isEqualTo(5);
        assertThat(notified(w, li)).isEqualTo(2);
        assertThat(ADMIN.queryForList("""
                select recipient_user_id from core.notification where tenant_id = ?
                   and event_code = 'rec.PostingFailed' and source_ref_id = ?""", UUID.class, w.tenant(), li))
                .containsExactlyInAnyOrder(w.planner().userId(), w.manager().userId());
        Instant late = at.plus(1, ChronoUnit.DAYS);
        assertThat(TenantContext.callWith(ctx, () -> postings.retryDue(late))).isZero();

        // a manual publish starts a fresh series; once the title is fixed the board accepts the retry
        send(w.planner(), "POST", "/postings/" + li + "/publish", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"));
        assertThat(ADMIN.queryForObject("select auto_retries from rec.job_posting where id = ?", Integer.class, li))
                .isZero();
        send(w.planner(), "PUT", "/openings/" + o, "{\"titleVi\":\"Kế toán tổng hợp\"}").andExpect(status().isOk());
        Instant due = nextRetry(li);
        assertThat(TenantContext.callWith(ctx, () -> postings.retryDue(due))).isEqualTo(1);
        assertThat(postingStatus(li)).isEqualTo("PUBLISHED");
        assertThat(nextRetry(li)).isNull();
    }

    private Instant nextRetry(UUID posting) {
        java.sql.Timestamp t = ADMIN.queryForObject("select next_retry_at from rec.job_posting where id = ?",
                java.sql.Timestamp.class, posting);
        return t == null ? null : t.toInstant();
    }

    private int notified(PlanningWorld w, UUID posting) {
        return ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and event_code = 'rec.PostingFailed'
                   and source_ref_id = ?""", Integer.class, w.tenant(), posting);
    }

    @Test
    void boardFailuresAreRetriedAndVisibilityLimitsChannels() throws Exception {
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-post");
        UUID req = requisition(w, 2, true);
        UUID o = opening(w, req, ",\"vacancies\":1,\"titleVi\":\"Kế toán [fail]\"");
        send(w.planner(), "POST", "/openings/" + o + "/open", null).andExpect(status().isOk());

        UUID li = posting(w, o, "LINKEDIN", "");
        send(w.planner(), "POST", "/postings/" + li + "/publish", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.attempts").value(1))
                .andExpect(jsonPath("$.lastError").value(org.hamcrest.Matchers.containsString("rejected")));
        send(w.planner(), "PUT", "/openings/" + o, "{\"titleVi\":\"Kế toán tổng hợp\"}").andExpect(status().isOk());
        send(w.planner(), "POST", "/postings/" + li + "/publish", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED")).andExpect(jsonPath("$.attempts").value(2))
                .andExpect(jsonPath("$.lastError").doesNotExist());
        send(w.planner(), "POST", "/postings/" + li + "/unpublish", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UNPUBLISHED"));
        // a new posting on the same channel is allowed once the old one is down
        posting(w, o, "LINKEDIN", "");

        // an internal opening goes to the internal board only
        UUID internal = opening(w, req, ",\"vacancies\":1,\"visibility\":\"INTERNAL\"");
        send(w.planner(), "POST", "/openings/" + internal + "/open", null).andExpect(status().isOk());
        UUID site = posting(w, internal, "CAREER_SITE", "");
        send(w.planner(), "POST", "/postings/" + site + "/publish", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("visibility-forbids-channel"));
        UUID board = posting(w, internal, "INTERNAL_BOARD", "");
        send(w.planner(), "POST", "/postings/" + board + "/publish", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PUBLISHED"));

        // holding the opening itself takes its postings down; an expired window is expired
        send(w.planner(), "POST", "/openings/" + internal + "/hold", null).andExpect(status().isOk());
        assertThat(postingStatus(board)).isEqualTo("UNPUBLISHED");
        send(w.planner(), "POST", "/openings/" + internal + "/close", "{\"status\":\"CANCELLED\",\"reason\":\"x\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));

        UUID fb = posting(w, o, "FACEBOOK", "");
        send(w.planner(), "POST", "/postings/" + fb + "/publish", null).andExpect(status().isOk());
        ADMIN.update("update rec.job_posting set publish_at = now() - interval '2 day', "
                + "expire_at = now() - interval '1 day' where id = ?", fb);
        send(w.planner(), "POST", "/postings/expire-due", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.expired").value(1));
        assertThat(postingStatus(fb)).isEqualTo("EXPIRED");

        // out of scope: the other unit's manager does not see the opening
        mvc.perform(get(BASE + "/openings/" + o).with(as(w.manager()))).andExpect(status().is4xxClientError());
    }

    @Test
    void hiringTeamRolesComeFromTheFixedCatalogue() throws Exception {
        // D-rec-int-07: HIRING_MANAGER, RECRUITER, INTERVIEWER, COORDINATOR; anything else is 422 invalid-team-role
        PlanningWorld w = PlanningWorld.create(ADMIN, FIX, "rec-team-roles");
        String reqBody = """
                {"legalEntityId":"%s","orgUnitId":"%s","positionId":"%s","gradeId":"%s","vacancies":2,
                 "reason":"NEW","targetStartDate":"2027-03-01","hiringTeam":[{"userAccountId":"%s","role":"%s"}]}""";
        send(w.planner(), "POST", "/requisitions", reqBody.formatted(w.le(), w.unit().id(), UUID.randomUUID(),
                w.grade(), w.manager().userId(), "Trưởng phòng")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-team-role"));
        send(w.planner(), "POST", "/requisitions", reqBody.formatted(w.le(), w.unit().id(), UUID.randomUUID(),
                w.grade(), w.manager().userId(), "")).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-team-role"));
        // the code is normalised (trim, upper case) and stored in the DDL form
        UUID req = id(send(w.planner(), "POST", "/requisitions", reqBody.formatted(w.le(), w.unit().id(),
                UUID.randomUUID(), w.grade(), w.planner().userId(), "recruiter ")).andExpect(status().isCreated()));
        assertThat(ADMIN.queryForObject("select hiring_team ->> 0 from rec.requisition where id = ?", String.class,
                req)).contains("\"role\": \"RECRUITER\"");

        UUID approved = requisition(w, 2, true);
        send(w.planner(), "POST", "/openings", """
                {"requisitionId":"%s","titleVi":"X","hiringTeam":[{"userAccountId":"%s","role":"OWNER"}]}"""
                .formatted(approved, w.planner().userId())).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-team-role"));
        UUID o = opening(w, approved, ",\"hiringTeam\":[{\"userAccountId\":\"%s\",\"role\":\"RECRUITER\"},"
                .formatted(w.planner().userId()) + "{\"userAccountId\":\"%s\",\"role\":\"COORDINATOR\"}]"
                .formatted(w.manager().userId()));
        send(w.planner(), "PUT", "/openings/" + o, """
                {"hiringTeam":[{"userAccountId":"%s","role":"INTERVIEWER"},{"userAccountId":"%s","role":"LEAD"}]}"""
                .formatted(w.planner().userId(), w.manager().userId())).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-team-role"));
        mvc.perform(get(BASE + "/openings/" + o).with(as(w.planner())))
                .andExpect(jsonPath("$.hiringTeam[0].role").value("RECRUITER"))
                .andExpect(jsonPath("$.hiringTeam[1].role").value("COORDINATOR"));
    }
}
