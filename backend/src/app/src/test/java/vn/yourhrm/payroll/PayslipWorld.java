package vn.yourhrm.payroll;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.attendance.api.AttendancePeriodClosed;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.InsuranceParticipationChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * A pay group with employees, the January 2027 attendance closed and published, and the users of the payslip tests
 * (EP-PAY-10): a payroll user with every run and payslip permission (tenant-wide), C&amp;B of the other legal entity
 * only, HR_ADMIN and the tenant owner (the two approval steps of {@code pay.RUN_APPROVAL}). Same set-up as
 * {@link PayrollRunIT}; legal values are BRD §5 examples ({@code [verify-legal]}).
 */
final class PayslipWorld {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    static final LocalDate JAN31 = LocalDate.of(2027, 1, 31);
    static final String RUNS = "/api/v1/payroll/runs";

    record World(UUID tenant, UUID le, UUID le2, UUID group, UUID period, List<UUID> persons,
            List<UUID> employments, TestUser pay, TestUser hr, TestUser owner, TestUser otherLe) {

        UUID person() {
            return persons.getFirst();
        }

        UUID employment() {
            return employments.getFirst();
        }
    }

    private PayslipWorld() {
    }

    static World world(MockMvc mvc, ApplicationEventPublisher events, JdbcTemplate admin, TestFixtures fix,
            String slug, int employees) throws Exception {
        UUID tenant = fix.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID le = fix.legalEntity(tenant, "LE1");
        UUID le2 = fix.legalEntity(tenant, "LE2");
        String[] payPerms = {PayrollPermissions.PAYGROUP_VIEW, PayrollPermissions.PAYGROUP_UPDATE,
                PayrollPermissions.CALENDAR_PUBLISH, PayrollPermissions.RUN_VIEW, PayrollPermissions.RUN_UPDATE,
                PayrollPermissions.RUN_SUBMIT, PayrollPermissions.RUN_UNLOCK, PayrollPermissions.RUN_PAY,
                PayrollPermissions.PAYSLIP_VIEW, PayrollPermissions.PAYSLIP_SEND};
        List<String> all = new ArrayList<>(List.of(payPerms));
        all.addAll(fix.allCorePermissions());
        UUID payRole = fix.role(tenant, "PAY_SLIP", false, all.toArray(String[]::new));
        TestUser pay = fix.user(tenant, "slip-pay-" + suffix + "@test.local");
        TestUser other = fix.user(tenant, "slip-other-" + suffix + "@test.local");
        fix.assign(pay, payRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        fix.assign(other, payRole, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);
        List<String> hrCodes = new ArrayList<>(fix.allCorePermissions());
        hrCodes.add(PayrollPermissions.RUN_VIEW);
        UUID hrRole = fix.role(tenant, "HR_ADMIN", false, hrCodes.toArray(String[]::new));
        TestUser hr = fix.user(tenant, "slip-hr-" + suffix + "@test.local");
        fix.assign(hr, hrRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser owner = fix.owner(tenant);
        PitLedgerIT.pitLaw(tenant);

        String g = mvc.perform(post("/api/v1/payroll/pay-groups").with(as(pay))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"code":"SLIP","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
                                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID group = UUID.fromString(JsonPath.read(g, "$.id"));
        mvc.perform(post("/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate")
                .with(as(pay)).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk());
        UUID period = admin.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = ?""",
                UUID.class, tenant, group, java.sql.Date.valueOf(JAN1));

        List<UUID> persons = new ArrayList<>();
        List<UUID> employments = new ArrayList<>();
        for (int i = 0; i < employees; i++) {
            UUID p = Ids.newId();
            UUID e = Ids.newId();
            hire(events, admin, tenant, le, group, pay, p, e, "S" + i + "-" + suffix, i == 0 ? "20000000" : "15000000");
            persons.add(p);
            employments.add(e);
        }

        UUID attPeriod = Ids.newId();
        UUID attResult = Ids.newId();
        String sha = "a".repeat(64);
        admin.execute("""
                insert into att.attendance_period (tenant_id, id, legal_entity_id, pay_group_id, pay_period_id,
                       period_start, period_end, status, current_version, closed_at)
                values ('%1$s', '%2$s', '%3$s', '%4$s', '%5$s', '2027-01-01', '2027-01-31', 'CLOSED', 1, now());
                insert into att.attendance_result (tenant_id, id, period_id, period_start, result_version,
                       att_date_from, att_date_to, checksum_sha256)
                values ('%1$s', '%6$s', '%2$s', '2027-01-01', 1, '2027-01-01', '2027-01-31', '%7$s');
                %8$s""".formatted(tenant, attPeriod, le, group, period, attResult, sha,
                PayrollRunIT.lines(tenant, attResult, le, employments)));
        SimulationIT.in(pay, () -> {
            events.publishEvent(new AttendancePeriodClosed(tenant, le, attPeriod, group, JAN1, JAN31, attResult, 1,
                    "PERIOD", null, "CLOSE", sha, 1, 0));
            return null;
        });
        return new World(tenant, le, le2, group, period, persons, employments, pay, hr, owner, other);
    }

    static void hire(ApplicationEventPublisher events, JdbcTemplate admin, UUID tenant, UUID le, UUID group,
            TestUser actor, UUID person, UUID employment, String no, String base) throws Exception {
        SimulationIT.in(actor, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, JAN1.minusYears(1), false, "NEW",
                    no, "Lê Thị Lương", JAN1.minusYears(1), null, null, "EMPLOYEE", null, null, null, null,
                    null, null, null, null, null, null, List.of()));
            for (String type : List.of("SI", "HI", "UI", "OA_OD")) {
                events.publishEvent(new InsuranceParticipationChanged(tenant, le, person, employment,
                        JAN1.minusYears(1), Ids.newId(), type, true, "FIRST_CONTRACT", null, false, null, null,
                        JAN1.minusYears(1), null, "ACTIVE", "HIRE"));
            }
            events.publishEvent(PayrollRunIT.salary(tenant, le, person, employment, base));
            return null;
        });
        admin.update("""
                insert into pay.pay_group_assignment (tenant_id, employment_id, pay_group_id, legal_entity_id,
                       valid_from, source)
                values (?, ?, ?, ?, '2026-01-01', 'RULE')""", tenant, employment, group, le);
    }

    /** Creates, calculates, submits and approves (two steps) the REGULAR run of January; returns its id. */
    static UUID approvedRun(MockMvc mvc, JdbcTemplate admin, World w) throws Exception {
        String body = mvc.perform(post(RUNS).with(as(w.pay()))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"payGroupId":"%s","payPeriodId":"%s","runType":"REGULAR"}"""
                                .formatted(w.group(), w.period())))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID run = UUID.fromString(JsonPath.read(body, "$.id"));
        calculateSubmitApprove(mvc, admin, w, run);
        return run;
    }

    static void calculateSubmitApprove(MockMvc mvc, JdbcTemplate admin, World w, UUID run) throws Exception {
        mvc.perform(post(RUNS + "/" + run + "/calculate").with(as(w.pay()))
                .contentType(MediaType.APPLICATION_JSON).content("")).andExpect(status().isOk());
        mvc.perform(post(RUNS + "/" + run + "/submit").with(as(w.pay()))
                .contentType(MediaType.APPLICATION_JSON).content("")).andExpect(status().isOk());
        decide(mvc, admin, w.hr(), run, "APPROVE");
        decide(mvc, admin, w.owner(), run, "APPROVE");
    }

    static void decide(MockMvc mvc, JdbcTemplate admin, TestUser approver, UUID subjectId, String action)
            throws Exception {
        UUID task = admin.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, subjectId);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(approver))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"" + action + "\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
    }

    /** Uploads and publishes the tenant's payslip template {@code code} (HTML, a few of the merge fields). */
    static void template(MockMvc mvc, TestUser u, String code) throws Exception {
        String t = mvc.perform(post("/api/v1/core/document-templates").with(as(u))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"" + code + "\"}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID template = UUID.fromString(JsonPath.read(t, "$.id"));
        String html = """
                <html><body><h1>PHIẾU LƯƠNG / PAYSLIP {{period.month}}</h1>
                <p>{{le.legal_name}} - {{employee.no}} {{employee.name}} - Ngày trả / Pay date {{period.pay_date}}</p>
                <div style="white-space: pre-line">{{earnings.lines}}</div>
                <p>BHXH {{insurance.si}} BHYT {{insurance.hi}} BHTN {{insurance.ui}} Thuế TNCN {{pit.amount}}</p>
                <p>Thực lĩnh / Net pay: {{net.amount}}; lũy kế / YTD {{ytd.net}}; dư nợ vay {{loans.outstanding}}</p>
                </body></html>""";
        String uploaded = mvc.perform(multipart("/api/v1/core/document-templates/" + template + "/versions")
                        .file(new MockMultipartFile("file", "payslip.html", "text/html",
                                html.getBytes(StandardCharsets.UTF_8)))
                        .param("validFrom", "2025-01-01").with(as(u)))
                .andReturn().getResponse().getContentAsString();
        UUID version = UUID.fromString(JsonPath.read(uploaded, "$.versions[0].id"));
        mvc.perform(post("/api/v1/core/document-templates/" + template + "/versions/" + version + "/publish")
                .with(as(u))).andExpect(status().isOk());
    }

    /** An ESS token of {@code user}; {@code acr} null = an ordinary session (no step-up). */
    static RequestPostProcessor ess(TestUser user, String acr, java.time.Instant authTime) {
        return jwt().jwt(j -> {
            j.subject(user.identityId().toString()).claim("tenant_id", user.tenantId().toString()).jti("jti-slip");
            if (acr != null) {
                j.claim("acr", acr).claim("auth_time", authTime.getEpochSecond());
            }
        });
    }

    /** A bearer token of {@code user} (as {@code IntegrationTest.as}). */
    static RequestPostProcessor as(TestUser user) {
        return jwt().jwt(j -> j.subject(user.identityId().toString()).claim("tenant_id", user.tenantId().toString()));
    }

    static String sha256(byte[] bytes) throws Exception {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
