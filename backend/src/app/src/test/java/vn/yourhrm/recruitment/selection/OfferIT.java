package vn.yourhrm.recruitment.selection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.offer.OfferService;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Offers (BR-REC-040..047): checks (band, compa-ratio, minimum wage, probation, age, vacancy), simulation stamp,
 * approval through {@code rec.OFFER}, letter from the Core template, send, change request and version 2, accept
 * (vacancy reserved), renege, expiry, masking of amounts, data scope.
 */
class OfferIT extends IntegrationTest {

    static final String BASE = "/api/v1/recruitment";
    static final java.time.ZoneId VN = java.time.ZoneId.of("Asia/Ho_Chi_Minh");
    static final String ADMIN_UNIT = "REC-OFFER-AU";
    static final String HTML = """
            <html><body><h1>Thư mời nhận việc</h1><p>{{candidate.full_name}} - {{job.title}}</p>
            <p>Lương: {{offer.base_salary}} ({{offer.salary_basis}}), thử việc {{offer.probation_days}} ngày</p>
            <p>Bắt đầu {{offer.start_date}}, trả lời trước {{offer.expires_on}}</p></body></html>""";

    @Autowired
    OfferService service;

    @Autowired
    vn.yourhrm.recruitment.internal.offer.SelectionJobRunner runner;

    @BeforeAll
    static void adminUnit() {
        ADMIN.update("""
                insert into core.admin_unit (admin_unit_code, level, name_vi, valid_from)
                values (?, 'COMMUNE', 'Phường thử tuyển dụng', date '2020-01-01') on conflict do nothing""", ADMIN_UNIT);
    }

    record World(SelectionWorld w, TestUser manager, TestUser hr) {
    }

    World world(String slug) throws Exception {
        SelectionWorld w = new SelectionWorld(ADMIN, FIX, slug);
        ADMIN.update("update core.location_version set admin_unit_code = ? where location_id = ?", ADMIN_UNIT,
                w.location);
        TestLegalParameters.publish(w.tenant, 1, Map.of(ADMIN_UNIT, "I"));
        TestLegalParameters.define(w.tenant, "salary.min_wage.monthly_by_region",
                Map.of("I", 4_960_000, "II", 4_410_000, "III", 3_860_000, "IV", 3_450_000));
        TestLegalParameters.define(w.tenant, "contract.probation.max_days",
                Map.of("ENTERPRISE_MANAGER", 180, "COLLEGE_OR_ABOVE", 60, "INTERMEDIATE", 30, "OTHER", 6));
        TestLegalParameters.define(w.tenant, "contract.probation.min_pay_pct", 85);
        TestLegalParameters.define(w.tenant, "contract.short_term.threshold_months", 1);
        TestLegalParameters.define(w.tenant, "person.minor.age_years", 18);
        TestLegalParameters.define(w.tenant, "labour.min_working_age_years", 15);
        TestUser manager = w.employee("manager");
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?", manager.userId(),
                w.unit.id());
        UUID role = FIX.role(w.tenant, "HR_ADMIN", false, RecruitmentPermissions.OFFER_VIEW);
        TestUser hr = FIX.user(w.tenant, "hr-" + w.suffix() + "@test.local");
        FIX.assign(hr, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        letterTemplate(w);
        return new World(w, manager, hr);
    }

    void letterTemplate(SelectionWorld w) throws Exception {
        TestUser owner = FIX.owner(w.tenant);
        String created = mvc.perform(post("/api/v1/core/document-templates").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"REC_OFFER_LETTER\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID template = UUID.fromString(JsonPath.read(created, "$.id"));
        String uploaded = mvc.perform(multipart("/api/v1/core/document-templates/" + template + "/versions")
                        .file(new MockMultipartFile("file", "offer.html", "application/octet-stream",
                                HTML.getBytes(StandardCharsets.UTF_8)))
                        .param("validFrom", "2020-01-01").with(as(owner)))
                .andReturn().getResponse().getContentAsString();
        UUID version = UUID.fromString(JsonPath.read(uploaded, "$.versions[0].id"));
        mvc.perform(post("/api/v1/core/document-templates/" + template + "/versions/" + version + "/publish")
                .with(as(owner))).andExpect(status().isOk());
    }

    ResultActions call(TestUser u, String method, String path, String json) throws Exception {
        var req = switch (method) {
            case "PUT" -> put(BASE + path);
            case "GET" -> get(BASE + path);
            default -> post(BASE + path);
        };
        if (json != null) {
            req.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return mvc.perform(req.with(as(u)));
    }

    static String draft(LocalDate start, long salary, int probationDays, int pct, String extra) {
        return """
                {"startDate":"%s","salaryBasis":"GROSS","baseSalaryAmount":%d,"probationDays":%d,"probationPct":%d,
                 "allowances":[{"componentCode":"lunch","amount":730000}],"benefits":["Bảo hiểm sức khỏe"]%s}"""
                .formatted(start, salary, probationDays, pct, extra == null ? "" : "," + extra);
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id"));
    }

    /** Decides the pending approval task of {@code offer} as whoever it is assigned to. */
    void approveAll(World x, UUID offer) throws Exception {
        for (int i = 0; i < 5; i++) {
            var tasks = ADMIN.queryForList("""
                    select t.id, t.assignee_user_id from core.workflow_task t
                      join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                     where i.subject_id = ? and t.status = 'PENDING' order by t.created_at desc limit 1""", offer);
            if (tasks.isEmpty()) {
                return;
            }
            UUID assignee = (UUID) tasks.getFirst().get("assignee_user_id");
            TestUser who = x.manager().userId().equals(assignee) ? x.manager() : x.hr();
            mvc.perform(post("/api/v1/core/workflow/tasks/" + tasks.getFirst().get("id") + "/actions").with(as(who))
                    .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\",\"comment\":\"ok\"}"))
                    .andExpect(status().isNoContent());
        }
    }

    UUID approvedAndSent(World x, UUID offer) throws Exception {
        TestUser r = x.w().recruiter;
        call(r, "POST", "/offers/" + offer + "/submit", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"));
        approveAll(x, offer);
        call(r, "GET", "/offers/" + offer, null).andExpect(jsonPath("$.status").value("APPROVED"));
        call(r, "POST", "/offers/" + offer + "/letter", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.offerLetterDocumentId").isNotEmpty());
        call(r, "POST", "/offers/" + offer + "/send", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"));
        return offer;
    }

    @Test
    void checksApprovesSendsRenegotiatesAcceptsAndReneges() throws Exception {
        World x = world("rec-of1");
        SelectionWorld w = x.w();
        UUID grade = Ids.newId();
        ADMIN.update("""
                insert into pay.grade_band (tenant_id, grade_id, min_amount, mid_amount, max_amount, valid_from)
                values (?, ?, 15000000, 20000000, 25000000, date '2020-01-01')""", w.tenant, grade);
        SelectionWorld.App app = w.application(w.unit, 1, grade, "1995-03-10");
        LocalDate start = LocalDate.now(VN).plusDays(30);
        TestUser r = w.recruiter;

        // a draft is saved with its findings; out of band without justification, probation too long and too low
        call(r, "POST", "/applications/" + app.application() + "/offers", draft(start, 30_000_000, 90, 80, null))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("out-of-band-justification-required"));
        UUID offer = id(call(r, "POST", "/applications/" + app.application() + "/offers",
                draft(start, 30_000_000, 90, 80, "\"outOfBandJustification\":\"Ứng viên hiếm\""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT")).andExpect(jsonPath("$.offerVersion").value(1))
                .andExpect(jsonPath("$.compaRatio").value(1.5)).andExpect(jsonPath("$.outOfBand").value(true))
                .andExpect(jsonPath("$.findings[*].code").value(hasItem("out-of-band")))
                .andExpect(jsonPath("$.findings[*].code").value(hasItem("probation-too-long")))
                .andExpect(jsonPath("$.findings[*].code").value(hasItem("probation-pct-below-floor"))));
        call(r, "POST", "/offers/" + offer + "/submit", null).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("offer-checks-failed"));
        call(r, "PUT", "/offers/" + offer, draft(start, 22_000_000, 60, 85, null)).andExpect(status().isOk())
                .andExpect(jsonPath("$.compaRatio").value(1.1)).andExpect(jsonPath("$.outOfBand").value(false))
                .andExpect(jsonPath("$.findings[?(@.severity == 'BLOCK')]").isEmpty());
        call(r, "POST", "/offers/" + offer + "/letter", null).andExpect(status().isConflict());

        // simulation stamp, approval, letter, send
        call(r, "POST", "/offers/" + offer + "/simulate", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.simLegalPackId").value(TestLegalParameters.PACK_ID.toString()))
                .andExpect(jsonPath("$.simOverrideVersion").value(0))
                .andExpect(jsonPath("$.grossEstimate").value(22000000))
                .andExpect(jsonPath("$.findings[*].code").value(hasItem("simulation-unavailable")))
                // REC-P2C-01: the offer has a lunch allowance, the estimate covers the base salary only
                .andExpect(jsonPath("$.findings[*].code").value(hasItem("simulation-excludes-allowances")));
        call(r, "POST", "/offers/" + offer + "/submit", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.findings[*].code").value(hasItem("simulation-excludes-allowances")))
                .andExpect(jsonPath("$.expiresOn").value(LocalDate.now(VN).plusDays(7).toString()));
        call(r, "PUT", "/offers/" + offer, draft(start, 23_000_000, 60, 85, null)).andExpect(status().isConflict());
        approveAll(x, offer);
        call(r, "GET", "/offers/" + offer, null).andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.approvedBy").isNotEmpty());
        call(r, "POST", "/offers/" + offer + "/send", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("letter-required"));
        call(r, "POST", "/offers/" + offer + "/letter", null).andExpect(status().isOk());
        ADMIN.update("""
                insert into rec.candidate_message_template (tenant_id, code, purpose, channel, subject_vi, body_vi)
                values (?, 'OFFER_SENT', 'OFFER', 'EMAIL', 'Thư mời nhận việc',
                        'Chào {{candidateName}}, trả lời thư mời tại {{portalLink}}')""", w.tenant);
        call(r, "POST", "/offers/" + offer + "/send", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"));
        assertThat(ADMIN.queryForObject("select status from rec.application where id = ?", String.class,
                app.application())).isEqualTo("OFFERED");
        // D-rec-dev3-02: the OFFER_SENT message carries a portal link (purpose OFFER) to answer the offer
        assertThat(ADMIN.queryForObject("""
                select count(*) from rec.candidate_message where tenant_id = ? and candidate_id = ?
                   and template_code = 'OFFER_SENT'""", Integer.class, w.tenant, app.candidate())).isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select count(*) from rec.candidate_portal_token where tenant_id = ? and application_id = ?
                   and purpose = 'OFFER' and expires_at > now() + interval '6 days'
                   and expires_at <= now() + interval '8 days'""",
                Integer.class, w.tenant, app.application())).isEqualTo(1);
        // the frozen terms are enforced by the database too
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.update(
                "update rec.offer set base_salary_amount = 1 where id = ?", offer)).hasMessageContaining("frozen");

        // amounts are masked without the compensation permission; other org units do not see the offer
        TestUser viewer = w.user("viewer", "TENANT", List.of(), RecruitmentPermissions.OFFER_VIEW);
        call(viewer, "GET", "/offers/" + offer, null).andExpect(status().isOk())
                .andExpect(jsonPath("$.amountsVisible").value(false))
                .andExpect(jsonPath("$.baseSalaryAmount").doesNotExist())
                .andExpect(jsonPath("$.allowances").isEmpty());
        call(r, "GET", "/offers/" + offer, null).andExpect(jsonPath("$.baseSalaryAmount").value(22000000))
                .andExpect(jsonPath("$.allowances[0].componentCode").value("LUNCH"));
        TestUser outsider = w.user("outsider", "ORG_UNIT", List.of(w.otherUnit.id()),
                RecruitmentPermissions.OFFER_VIEW);
        call(outsider, "GET", "/offers/" + offer, null).andExpect(status().isNotFound());
        call(viewer, "POST", "/applications/" + app.application() + "/offers", draft(start, 1, 0, 0, null))
                .andExpect(status().isForbidden());

        // the candidate asks for a change: version 2 supersedes version 1
        call(r, "POST", "/offers/" + offer + "/response", "{\"response\":\"REQUEST_CHANGE\",\"comment\":\"+1tr\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CHANGE_REQUESTED"));
        UUID v2 = id(call(r, "POST", "/applications/" + app.application() + "/offers",
                draft(start, 23_000_000, 60, 85, null)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.offerVersion").value(2))
                .andExpect(jsonPath("$.previousOfferId").value(offer.toString())));
        call(r, "GET", "/offers/" + offer, null).andExpect(jsonPath("$.status").value("SUPERSEDED"));
        call(r, "POST", "/applications/" + app.application() + "/offers", draft(start, 23_000_000, 60, 85, null))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("offer-live"));
        approvedAndSent(x, v2);
        call(r, "POST", "/offers/" + v2 + "/response", "{\"response\":\"DECLINE\"}")
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code")
                        .value("decline-reason-required"));
        call(r, "POST", "/offers/" + v2 + "/response", "{\"response\":\"ACCEPT\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACCEPTED"))
                .andExpect(jsonPath("$.responseChannel").value("RECRUITER"));
        assertThat(ADMIN.queryForObject("select reserved_count from rec.requisition where id = ?", Integer.class,
                app.requisition())).isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification n where n.tenant_id = ? and n.event_code = 'rec.OfferResponded'""",
                Integer.class, w.tenant)).isGreaterThan(0);

        // the only vacancy is reserved: another candidate's offer is blocked
        UUID otherApp = Ids.newId();
        UUID otherCandidate = Ids.newId();
        ADMIN.update("insert into rec.candidate (tenant_id, id, full_name, birth_date) values (?, ?, 'Lê Văn B', "
                + "date '1990-01-01')", w.tenant, otherCandidate);
        ADMIN.update("insert into rec.application (tenant_id, id, candidate_id, job_opening_id, source_channel) "
                + "values (?, ?, ?, ?, 'CAREER_SITE')", w.tenant, otherApp, otherCandidate, app.opening());
        call(r, "POST", "/applications/" + otherApp + "/offers", draft(start, 22_000_000, 60, 85, null))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.findings[*].code").value(hasItem("no-free-vacancy")));

        // renege releases the vacancy
        call(r, "POST", "/offers/" + v2 + "/renege", "{\"reasonCode\":\"counter_offer\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RENEGED")).andExpect(jsonPath("$.renegedAt").isNotEmpty());
        assertThat(ADMIN.queryForObject("select reserved_count from rec.requisition where id = ?", Integer.class,
                app.requisition())).isZero();
        // D-rec-r2-dev3-01: the reneging time is stored (the frozen offer allows it), the answer time is kept
        assertThat(ADMIN.queryForObject("""
                select reneged_at is not null and responded_at is not null and reneged_at >= responded_at
                  from rec.offer where id = ?""", Boolean.class, v2)).isTrue();
        // the terms stay frozen, and reneged_at needs the RENEGED status
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.update(
                "update rec.offer set base_salary_amount = 1 where id = ?", v2)).hasMessageContaining("frozen");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> ADMIN.update(
                "update rec.offer set reneged_at = now() where id = ?", offer))
                .hasMessageContaining("offer_reneged_at_ck");
        call(r, "GET", "/applications/" + app.application() + "/offers", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
    }

    /**
     * BR-REC-042 (P2C): with Payroll's legal values in place the simulation is Payroll's pay cost estimate, not the
     * placeholder: a GROSS offer gets its net, a NET offer is grossed up by the payroll kernel (BRD §5 example law,
     * {@code [verify-legal]}: 20,000,000 gross nets 17,460,000, employer cost 24,700,000).
     */
    @Test
    void payrollEstimatesTheOfferWhenItsLegalValuesAreInPlace() throws Exception {
        World x = world("rec-of-pay");
        SelectionWorld w = x.w();
        // the payroll example law of the Payroll tests (vn.yourhrm.payroll.SimulationIT#law), for this tenant only
        var law = Class.forName("vn.yourhrm.payroll.SimulationIT").getDeclaredMethod("law", UUID.class);
        law.setAccessible(true);
        law.invoke(null, w.tenant);
        LocalDate start = LocalDate.now(VN).plusDays(30);
        TestUser r = w.recruiter;

        SelectionWorld.App gross = w.application();
        UUID offer = id(call(r, "POST", "/applications/" + gross.application() + "/offers", """
                {"startDate":"%s","salaryBasis":"GROSS","baseSalaryAmount":20000000}""".formatted(start))
                .andExpect(status().isCreated()));
        call(r, "POST", "/offers/" + offer + "/simulate", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.grossEstimate").value(20000000))
                .andExpect(jsonPath("$.netEstimate").value(17460000))
                .andExpect(jsonPath("$.employeeInsuranceEstimate").value(2100000))
                .andExpect(jsonPath("$.pitEstimate").value(440000))
                .andExpect(jsonPath("$.employerCostEstimate").value(24700000))
                .andExpect(jsonPath("$.simLegalPackId").value(TestLegalParameters.PACK_ID.toString()))
                .andExpect(jsonPath("$.simOverrideVersion").value(0))
                .andExpect(jsonPath("$.simEngineVersion").value(org.hamcrest.Matchers.startsWith("pay-")))
                .andExpect(jsonPath("$.findings[*].code").value(not(hasItem("simulation-unavailable"))))
                .andExpect(jsonPath("$.findings[*].code").value(not(hasItem("simulation-excludes-allowances"))));

        SelectionWorld.App net = w.application();
        UUID netOffer = id(call(r, "POST", "/applications/" + net.application() + "/offers", """
                {"startDate":"%s","salaryBasis":"NET","baseSalaryAmount":20000000,"agreedNetAmount":17460000}"""
                .formatted(start)).andExpect(status().isCreated()));
        call(r, "POST", "/offers/" + netOffer + "/simulate", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.grossEstimate").value(20000000))
                .andExpect(jsonPath("$.netEstimate").value(17460000));
    }

    @Test
    void legalChecksAgeNetAndExpiry() throws Exception {
        World x = world("rec-of2");
        SelectionWorld w = x.w();
        TestUser r = w.recruiter;
        LocalDate start = LocalDate.now(VN).plusDays(20);

        // under the adult age: a warning, recorded; under the minimum working age: blocked
        SelectionWorld.App minor = w.application(w.unit, 3, null, start.minusYears(16).toString());
        call(r, "POST", "/applications/" + minor.application() + "/offers", draft(start, 6_000_000, 0, 0, null))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.minorAtStart").value(true))
                .andExpect(jsonPath("$.findings[*].code").value(hasItem("minor-at-start")))
                .andExpect(jsonPath("$.findings[*].code").value(hasItem("band-unavailable")))
                .andExpect(jsonPath("$.findings[*].code").value(not(hasItem("under-minimum-age"))));
        SelectionWorld.App child = w.application(w.unit, 3, null, start.minusYears(14).toString());
        call(r, "POST", "/applications/" + child.application() + "/offers", draft(start, 6_000_000, 0, 0, null))
                .andExpect(jsonPath("$.findings[?(@.code == 'under-minimum-age')].severity").value(hasItem("BLOCK")));

        // minimum wage of the region, probation on a short contract, NET needs the agreed net
        TestLegalParameters.define(w.tenant, "contract.short_term.threshold_months", 2);
        SelectionWorld.App app = w.application();
        String path = "/applications/" + app.application() + "/offers";
        call(r, "POST", path, """
                {"startDate":"%s","salaryBasis":"NET","baseSalaryAmount":20000000}""".formatted(start))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("agreed-net-required"));
        UUID offer = id(call(r, "POST", path, draft(start, 4_000_000, 30, 85, "\"contractTermMonths\":1"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.findings[*].code").value(hasItem("below-minimum-wage")))
                .andExpect(jsonPath("$.findings[*].code").value(hasItem("probation-not-allowed")))
                .andExpect(jsonPath("$.findings[*].code").value(hasItem("probation-below-minimum-wage"))));
        call(r, "PUT", "/offers/" + offer, """
                {"startDate":"%s","salaryBasis":"NET","baseSalaryAmount":18000000,"agreedNetAmount":16000000,
                 "expiresOn":"%s"}""".formatted(start, LocalDate.now(VN).plusDays(3)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.findings[?(@.severity == 'BLOCK')]").isEmpty());

        // sent, then expired by the daily job
        approvedAndSent(x, offer);
        call(r, "GET", "/offers/" + offer, null).andExpect(jsonPath("$.netEstimate").value(16000000))
                .andExpect(jsonPath("$.expiresOn").value(LocalDate.now(VN).plusDays(3).toString()));
        TenantContext ctx = new TenantContext(w.tenant, null, "rec-job-it", null, null);
        assertThat(TenantContext.callWith(ctx, () -> service.expire(LocalDate.now(VN).plusDays(3)))).isZero();
        // the daily job of every tenant (scheduler stand-in) expires it
        assertThat(runner.runDaily(LocalDate.now(VN).plusDays(4), java.time.Instant.now())).isPositive();
        call(r, "GET", "/offers/" + offer, null).andExpect(jsonPath("$.status").value("EXPIRED"));
        call(r, "POST", "/offers/" + offer + "/response", "{\"response\":\"ACCEPT\"}")
                .andExpect(status().isConflict());

        // withdraw a pending one: its approval is cancelled
        UUID again = id(call(r, "POST", path, draft(start, 20_000_000, 0, 0, null)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.offerVersion").value(2)));
        call(r, "POST", "/offers/" + again + "/submit", null).andExpect(status().isOk());
        call(r, "POST", "/offers/" + again + "/withdraw", null).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WITHDRAWN"));
        assertThat(ADMIN.queryForObject("select status from core.workflow_instance where subject_id = ?",
                String.class, again)).isNotEqualTo("PENDING");
    }

    /** PPL-P2C-20 (R2-Dev4): the optional contract promised after the probation, only on an offer with probation. */
    @Test
    void anOfferWithProbationCarriesThePostProbationContract() throws Exception {
        World x = world("rec-of-r2pp");
        SelectionWorld w = x.w();
        UUID grade = Ids.newId();
        ADMIN.update("""
                insert into pay.grade_band (tenant_id, grade_id, min_amount, mid_amount, max_amount, valid_from)
                values (?, ?, 15000000, 20000000, 25000000, date '2020-01-01')""", w.tenant, grade);
        SelectionWorld.App app = w.application(w.unit, 1, grade, "1995-03-10");
        LocalDate start = LocalDate.now(VN).plusDays(30);
        TestUser r = w.recruiter;
        String path = "/applications/" + app.application() + "/offers";

        call(r, "POST", path, draft(start, 20_000_000, 30, 85, "\"postProbationContractTypeCode\":\"DEFINITE\""))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("invalid-post-probation-term"));
        call(r, "POST", path, draft(start, 20_000_000, 30, 85, "\"postProbationContractTypeCode\":\"SEASONAL\""))
                .andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("unknown-code"))
                .andExpect(jsonPath("$.field").value("postProbationContractTypeCode"));
        call(r, "POST", path, draft(start, 20_000_000, 0, 85, "\"postProbationContractTypeCode\":\"INDEFINITE\""))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("post-probation-without-probation"));
        UUID offer = id(call(r, "POST", path, draft(start, 20_000_000, 30, 85,
                "\"postProbationContractTypeCode\":\"DEFINITE\",\"postProbationTermMonths\":24"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.postProbationContractTypeCode").value("DEFINITE"))
                .andExpect(jsonPath("$.postProbationTermMonths").value(24)));
        org.assertj.core.api.Assertions.assertThat(ADMIN.queryForObject("""
                select post_probation_contract_type_code || ':' || post_probation_term_months from rec.offer
                 where id = ?""", String.class, offer)).isEqualTo("DEFINITE:24");
    }
}
