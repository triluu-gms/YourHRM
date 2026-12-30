package vn.yourhrm.payroll;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.InsuranceParticipationChanged;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * A small payroll world for the Payroll phase 2 Dev1 tests (BR-PAY-006/013/021/029/114/124): one legal entity, a
 * pay group SIM (26 fixed standard days, calendar 2027), one insured employment, an admin with every permission
 * passed in and the BRD §5 example law of {@link SimulationIT#law} ({@code [verify-legal]}).
 */
abstract class PayP2Dev1TestBase extends IntegrationTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);

    @Autowired
    ApplicationEventPublisher events;

    record World(UUID tenant, UUID le, UUID payGroup, UUID person, UUID employment, UUID period, TestUser admin,
            TestUser viewer, String suffix) {
    }

    static <T> T in(TestUser u, Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(u.tenantId(), u.userId(), u.identityId().toString(), "t",
                "vi-VN"), call);
    }

    World world(String slug, String... permissions) throws Exception {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        List<String> perms = new ArrayList<>(List.of(PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH,
                PayrollPermissions.SIMULATION_RUN));
        perms.addAll(List.of(permissions));
        UUID adminRole = FIX.role(tenant, "PAY_DEV1", false, perms.toArray(String[]::new));
        UUID viewRole = FIX.role(tenant, "PAY_DEV1_VIEW", false, PayrollPermissions.PAYGROUP_VIEW);
        TestUser admin = FIX.user(tenant, "dev1-admin-" + suffix + "@test.local");
        TestUser viewer = FIX.user(tenant, "dev1-viewer-" + suffix + "@test.local");
        FIX.assign(admin, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(viewer, viewRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        SimulationIT.law(tenant);

        String group = mvc.perform(post("/api/v1/payroll/pay-groups").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"code":"SIM","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
                                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}"""
                                .formatted(le)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID groupId = UUID.fromString(JsonPath.read(group, "$.id"));
        mvc.perform(post("/api/v1/payroll/pay-groups/" + groupId + "/calendars/2027/generate").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
        UUID period = ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = ?""",
                UUID.class, tenant, groupId, java.sql.Date.valueOf(JAN1));

        UUID person = Ids.newId();
        UUID employment = Ids.newId();
        in(admin, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, JAN1.minusYears(1), false,
                    "NEW", "E-" + suffix, "Nguyễn Văn Thử", JAN1.minusYears(1), null, null, "EMPLOYEE", null, null,
                    null, null, null, null, null, null, null, null, List.of()));
            for (String type : List.of("SI", "HI", "UI", "OA_OD")) {
                events.publishEvent(new InsuranceParticipationChanged(tenant, le, person, employment,
                        JAN1.minusYears(1), Ids.newId(), type, true, "FIRST_CONTRACT", null, false, null, null,
                        JAN1.minusYears(1), null, "ACTIVE", "HIRE"));
            }
            return null;
        });
        return new World(tenant, le, groupId, person, employment, period, admin, viewer, suffix);
    }

    /** An ACTIVE pay component from 2026 (needs COMPONENT_UPDATE): MANUAL, IMPORT or FIXED (300,000). */
    void component(TestUser admin, String code, String type, String method) throws Exception {
        UUID c = id(send(admin, post("/api/v1/payroll/components"), """
                {"code":"%s","nameVi":"Khoản %s","type":"%s"}""".formatted(code, code, type))
                .andExpect(status().isCreated()));
        String amount = "FIXED".equals(method) ? "\"defaultAmount\":300000," : "";
        UUID v = id(send(admin, post("/api/v1/payroll/components/" + c + "/versions"), """
                {"validFrom":"2026-01-01","calcMethod":"%s",%s"payslipGroup":"THU_NHAP","displayOrder":10}"""
                .formatted(method, amount)).andExpect(status().isCreated()));
        send(admin, post("/api/v1/payroll/components/" + c + "/versions/" + v + "/activate"),
                "{\"version\":0,\"closeOpenEnded\":false}").andExpect(status().isOk());
    }

    org.springframework.test.web.servlet.ResultActions send(TestUser user,
            org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder b, String json)
            throws Exception {
        return mvc.perform(b.with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static UUID id(org.springframework.test.web.servlet.ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id"));
    }

    static String body(org.springframework.test.web.servlet.ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    /** A salary-record version from People, valid from a year before January 2027, open-ended. */
    UUID salary(World w, String basis, String base, String net, String currency, List<String> netScope)
            throws Exception {
        return salary(w, null, basis, base, net, currency, netScope);
    }

    /** As above; {@code corrects} = the version this one corrects (People's CORRECTION), null = a new one. */
    UUID salary(World w, UUID corrects, String basis, String base, String net, String currency,
            List<String> netScope) throws Exception {
        UUID record = Ids.newId();
        SalaryChanged e = new SalaryChanged(w.tenant(), w.le(), w.person(), w.employment(), JAN1.minusYears(1),
                corrects == null ? "HIRE" : "CORRECTION", record, corrects, basis, "MONTHLY", new BigDecimal(base),
                net == null ? null : new BigDecimal(net), netScope == null ? List.of() : netScope, null,
                currency == null ? "VND" : currency, null, null, null, List.of(), "HIRE", null, JAN1.minusYears(1),
                null, null, null, null, null, false, null, false);
        in(w.admin(), () -> {
            events.publishEvent(e);
            return null;
        });
        return record;
    }
}
