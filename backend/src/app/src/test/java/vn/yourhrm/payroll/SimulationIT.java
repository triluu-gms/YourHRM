package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.attendance.api.AttendancePeriodClosed;
import vn.yourhrm.attendance.api.AttendancePeriodReopened;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.InsuranceParticipationChanged;
import vn.yourhrm.people.api.FamilyEvents;
import vn.yourhrm.people.api.FamilyEvents.DependantChanged;
import vn.yourhrm.people.api.GrossUpSimulator;
import vn.yourhrm.people.api.PersonEvents.PersonalDataChanged;
import vn.yourhrm.people.api.PersonEvents.TaxResidency;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * US-PAY-022/023 (People and T&amp;A facts projected into Payroll through the inbox) and the simulation of one employee
 * for a pay period (US-PAY-043..054) through the REST API as {@code yhrm_app_pay}, plus People's gross-up SPI.
 * Legal values are BRD §5 examples ({@code [verify-legal]}); the expected amounts match {@code PayrollKernelTest}.
 */
class SimulationIT extends IntegrationTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    GrossUpSimulator grossUp;

    record World(UUID tenant, UUID le, UUID otherLe, UUID person, UUID employment, UUID period, TestUser admin,
            TestUser otherLeAdmin, TestUser noSimulation) {
    }

    static <T> T in(TestUser u, Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(u.tenantId(), u.userId(), u.identityId().toString(), "t",
                "vi-VN"), call);
    }

    static Map<String, Object> bracket(String upTo, String rate) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("upTo", upTo == null ? null : new BigDecimal(upTo));
        b.put("rate", new BigDecimal(rate));
        return b;
    }

    static void law(UUID tenant) {
        TestLegalParameters.define(tenant, PayrollLegalKeys.INSURANCE_EE_RATE,
                Map.of("SI", new BigDecimal("8"), "HI", new BigDecimal("1.5"), "UI", new BigDecimal("1")));
        TestLegalParameters.define(tenant, PayrollLegalKeys.INSURANCE_ER_RATE, Map.of("SI", new BigDecimal("17"),
                "HI", new BigDecimal("3"), "UI", new BigDecimal("1"), "OA_OD", new BigDecimal("0.5")));
        TestLegalParameters.define(tenant, PayrollLegalKeys.INSURANCE_REFERENCE_LEVEL, new BigDecimal("2340000"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.INSURANCE_CAP_MULTIPLIER,
                Map.of("SI", new BigDecimal("20"), "HI", new BigDecimal("20"), "UI", new BigDecimal("20")));
        TestLegalParameters.define(tenant, PayrollLegalKeys.INSURANCE_EXEMPT_NONWORK_DAYS, new BigDecimal("14"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.PIT_BRACKETS, List.of(bracket("5000000", "5"),
                bracket("10000000", "10"), bracket("18000000", "15"), bracket("32000000", "20"),
                bracket("52000000", "25"), bracket("80000000", "30"), bracket(null, "35")));
        TestLegalParameters.define(tenant, PayrollLegalKeys.PIT_DEDUCTION_SELF, new BigDecimal("11000000"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.PIT_DEDUCTION_DEPENDANT, new BigDecimal("4400000"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.PIT_NON_RESIDENT_RATE, new BigDecimal("20"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.OT_MIN_MULTIPLIER_PCT, Map.of("OT-WD",
                new BigDecimal("150"), "OT-RD", new BigDecimal("200"), "OT-PH", new BigDecimal("300")));
        TestLegalParameters.define(tenant, PayrollLegalKeys.OT_NIGHT_PREMIUM_PCT, new BigDecimal("30"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.OT_NIGHT_OT_DAY_PREMIUM_PCT, new BigDecimal("20"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.MIN_WAGE_MONTHLY, Map.of("I", new BigDecimal("4960000")));
        TestLegalParameters.define(tenant, PayrollLegalKeys.MIN_WAGE_HOURLY, Map.of("I", new BigDecimal("23800")));
        TestLegalParameters.define(tenant, "LABOUR.NORMAL_HOURS.MAX_DAY", new BigDecimal("8"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.INSURANCE_OA_OD_ALLOWED_PCT,
                List.of(new BigDecimal("0.5"), new BigDecimal("0.3")));
        TestLegalParameters.define(tenant, PayrollLegalKeys.TRADE_UNION_ER_RATE, new BigDecimal("2"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.TRADE_UNION_EE_RATE, new BigDecimal("1"));
        TestLegalParameters.define(tenant, PayrollLegalKeys.TRADE_UNION_EE_CAP_REFERENCE_PCT, new BigDecimal("10"));
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID otherLe = FIX.legalEntity(tenant, "LE2");
        UUID adminRole = FIX.role(tenant, "PAY_SIM", false, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH,
                PayrollPermissions.SIMULATION_RUN);
        UUID viewRole = FIX.role(tenant, "PAY_VIEW", false, PayrollPermissions.PAYGROUP_VIEW);
        TestUser admin = FIX.user(tenant, "sim-admin-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "sim-other-" + suffix + "@test.local");
        TestUser viewer = FIX.user(tenant, "sim-viewer-" + suffix + "@test.local");
        FIX.assign(admin, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, adminRole, "LEGAL_ENTITY", List.of(otherLe), true, TestFixtures.EPOCH, null);
        FIX.assign(viewer, viewRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        law(tenant);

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
        TestUser actor = admin;
        in(actor, () -> {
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
        return new World(tenant, le, otherLe, person, employment, period, admin, other, viewer);
    }

    SalaryChanged salary(World w, UUID record, String basis, String base, String net) {
        return new SalaryChanged(w.tenant(), w.le(), w.person(), w.employment(), JAN1.minusYears(1), "HIRE", record,
                null, basis, "MONTHLY", new BigDecimal(base), net == null ? null : new BigDecimal(net), List.of(),
                null, "VND", null, null, null, List.of(), "HIRE", null, JAN1.minusYears(1), null, null, null, null,
                null, false, null, false);
    }

    ResultActions simulate(TestUser user, World w, String extra) throws Exception {
        return mvc.perform(post("/api/v1/payroll/simulations").with(as(user)).contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"employmentId":"%s","payPeriodId":"%s"%s}""".formatted(w.employment(), w.period(), extra)));
    }

    @Test
    void peopleFactsAreProjectedAndTheEmployeeIsSimulated() throws Exception {
        World w = world("pay-simulation");
        // US-PAY-062: People's multi-contract basis rule is projected with the participation
        assertThat(ADMIN.queryForList("""
                select distinct basis_rule from pay.ext_hr_insurance_participation
                 where tenant_id = ? and employment_id = ?""", String.class, w.tenant(), w.employment()))
                .containsExactly("FIRST_CONTRACT");
        UUID record = Ids.newId();
        SalaryChanged gross = salary(w, record, "GROSS", "20000000", null);
        in(w.admin(), () -> {
            events.publishEvent(gross);
            events.publishEvent(gross); // redelivered: DUPLICATE
            return null;
        });
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.ext_hr_salary where tenant_id = ? and employment_id = ?""", Integer.class,
                w.tenant(), w.employment())).isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.inbox_message where tenant_id = ? and consumer = 'pay.PeopleProjection'
                   and event_type = 'people.SalaryChanged' and status = 'PROCESSED'""", Integer.class, w.tenant()))
                .isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select pay_basis from pay.employee_pay_profile where tenant_id = ? and employment_id = ?""",
                String.class, w.tenant(), w.employment())).isEqualTo("GROSS");

        // full month, no timesheet: 20,000,000 gross -> 17,460,000 net
        simulate(w.admin(), w, "").andExpect(status().isOk())
                .andExpect(jsonPath("$.stdDays").value(26))
                .andExpect(jsonPath("$.sources.salaryRecordIds[0]").value(record.toString()))
                .andExpect(jsonPath("$.result.totals.gross").value(20000000))
                .andExpect(jsonPath("$.result.totals.employeeInsurance").value(2100000))
                .andExpect(jsonPath("$.result.totals.pit").value(440000))
                .andExpect(jsonPath("$.result.totals.net").value(17460000));
        // §4.3: KPCĐ of the legal entity (employer only), a contribution status per type
        simulate(w.admin(), w, "").andExpect(jsonPath("$.result.lines[?(@.code=='TU_ER')].amount").value(400000))
                .andExpect(jsonPath("$.result.contributions[?(@.type=='SI')].status").value("CONTRIBUTE"));

        // a dependant from January lowers the PIT: assessable 2,500,000 x 5%
        in(w.admin(), () -> {
            events.publishEvent(new DependantChanged(w.tenant(), w.le(), w.person(), w.employment(), JAN1,
                    FamilyEvents.REGISTERED, Ids.newId(), Ids.newId(), "CHILD", "CHILD_UNDER_AGE", JAN1, null, null,
                    null, null, false));
            return null;
        });
        simulate(w.admin(), w, "").andExpect(jsonPath("$.result.totals.pit").value(125000))
                .andExpect(jsonPath("$.result.totals.net").value(17775000));

        // what-if: overtime and a NET agreement grossed up
        simulate(w.admin(), w, ",\"attendance\":[{\"category\":\"WORKED_DAYS\",\"quantity\":26},"
                + "{\"category\":\"OT_HOURS.OT-WD\",\"quantity\":10}]")
                .andExpect(jsonPath("$.stdHours").value(208))
                .andExpect(jsonPath("$.result.lines[?(@.code=='OT_PAY')].amount").value(1442308));
        simulate(w.admin(), w, ",\"salary\":{\"payBasis\":\"NET\",\"agreedNetAmount\":17775000}")
                .andExpect(jsonPath("$.result.grossedUp.base").value(20000000))
                .andExpect(jsonPath("$.result.totals.net").value(17775000));

        // non-resident from People: flat 20%, no deductions
        in(w.admin(), () -> {
            events.publishEvent(new PersonalDataChanged(w.tenant(), w.person(), JAN1, List.of("taxResidency"),
                    "US", new TaxResidency(Ids.newId(), "NON_RESIDENT", "DAYS", JAN1, null, null, null, "HR"), null,
                    null));
            return null;
        });
        simulate(w.admin(), w, "").andExpect(jsonPath("$.result.totals.pit").value(4000000));

        // People's gross-up SPI (full month, Payroll's data): back to resident for the check
        in(w.admin(), () -> {
            events.publishEvent(new PersonalDataChanged(w.tenant(), w.person(), JAN1, List.of("taxResidency"),
                    "VN", new TaxResidency(Ids.newId(), "RESIDENT", "DAYS", JAN1, null, null, null, "HR"), null,
                    null));
            return null;
        });
        assertThat(in(w.admin(), () -> grossUp.grossForNet(w.employment(), new BigDecimal("17775000"), List.of(),
                LocalDate.of(2027, 1, 15)))).hasValueSatisfying(g -> assertThat(g).isEqualByComparingTo("20000000"));
        assertThat(in(w.admin(), () -> grossUp.grossForNet(Ids.newId(), new BigDecimal("17775000"), List.of(),
                LocalDate.of(2027, 1, 15)))).isEmpty();
    }

    @Test
    void scopeErrorsAndAttendancePointers() throws Exception {
        World w = world("pay-simulation-scope");
        in(w.admin(), () -> {
            events.publishEvent(salary(w, Ids.newId(), "GROSS", "20000000", null));
            return null;
        });
        simulate(w.noSimulation(), w, "").andExpect(status().isForbidden());
        simulate(w.otherLeAdmin(), w, "").andExpect(status().isNotFound());
        // a missing legal parameter is a calculation error
        TestLegalParameters.undefine(w.tenant(), PayrollLegalKeys.PIT_BRACKETS);
        simulate(w.admin(), w, "").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("legal-parameter-missing"));

        // T&A result versions: closed -> current, reopened -> withdrawn
        UUID attPeriod = Ids.newId();
        UUID result = Ids.newId();
        UUID group = ADMIN.queryForObject("select pay_group_id from pay.pay_period where id = ?", UUID.class,
                w.period());
        in(w.admin(), () -> {
            events.publishEvent(new AttendancePeriodClosed(w.tenant(), w.le(), attPeriod, group, JAN1,
                    LocalDate.of(2027, 1, 31), result, 1, "PERIOD", null, "CLOSE", "sum", 10, 0));
            return null;
        });
        assertThat(ADMIN.queryForMap("""
                select result_kind, is_current, result_status from pay.ext_att_result
                 where tenant_id = ? and att_result_id = ?""", w.tenant(), result))
                .containsEntry("result_kind", "REGULAR").containsEntry("is_current", true)
                .containsEntry("result_status", "PUBLISHED");
        in(w.admin(), () -> {
            events.publishEvent(new AttendancePeriodReopened(w.tenant(), w.le(), attPeriod, group, JAN1,
                    LocalDate.of(2027, 1, 31), 1, "CORRECTION", false));
            return null;
        });
        assertThat(ADMIN.queryForMap("""
                select is_current, result_status from pay.ext_att_result where tenant_id = ? and att_result_id = ?""",
                w.tenant(), result)).containsEntry("is_current", false).containsEntry("result_status", "WITHDRAWN");
    }

    UUID created(TestUser u, String path, String json) throws Exception {
        String body = mvc.perform(post(path).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    void ok(TestUser u, String path, String json) throws Exception {
        mvc.perform(post(path).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isOk());
    }

    @Test
    void structureFormulaComponentsReadPayScalesThroughLookup() throws Exception {
        World w = world("pay-simulation-formula");
        UUID config = FIX.role(w.tenant(), "PAY_CONFIG", false, PayrollPermissions.COMPONENT_VIEW,
                PayrollPermissions.COMPONENT_UPDATE, PayrollPermissions.FORMULA_VIEW, PayrollPermissions.FORMULA_UPDATE,
                PayrollPermissions.COMPENSATION_VIEW, PayrollPermissions.COMPENSATION_UPDATE);
        TestUser cfg = FIX.user(w.tenant(), "sim-cfg-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(cfg, config, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        in(w.admin(), () -> {
            events.publishEvent(salary(w, Ids.newId(), "GROSS", "20000000", null));
            return null;
        });
        // a gradeless step of 3,000,000, read by a formula as LOOKUP(scale, grade code, step code) (P6-03)
        UUID scale = created(cfg, "/api/v1/payroll/pay-scales", """
                {"code":"TBL_SIM","name":"Thang thử","scaleType":"AMOUNT"}""");
        created(cfg, "/api/v1/payroll/pay-scales/" + scale + "/steps", """
                {"stepCode":"B1","stepNo":1,"amount":3000000,"validFrom":"2026-01-01"}""");
        UUID formula = created(cfg, "/api/v1/payroll/formulas", """
                {"code":"F_SCALE","name":"Phụ cấp theo thang","resultType":"DECIMAL"}""");
        UUID fv = created(cfg, "/api/v1/payroll/formulas/" + formula + "/versions", """
                {"validFrom":"2026-01-01","expression":"LOOKUP(\\"TBL_SIM\\", \\"G9\\", \\"B1\\") * 0.1 + ELEMENT(\\"BASE_SALARY\\") * 0.01"}""");
        ok(cfg, "/api/v1/payroll/formulas/" + formula + "/versions/" + fv + "/publish",
                "{\"version\":0,\"closeOpenEnded\":false}");
        UUID component = created(cfg, "/api/v1/payroll/components", """
                {"code":"ALW_SCALE","nameVi":"Phụ cấp thang","type":"ALLOWANCE"}""");
        UUID cv = created(cfg, "/api/v1/payroll/components/" + component + "/versions", """
                {"validFrom":"2026-01-01","calcMethod":"FORMULA","formulaId":"%s","payslipGroup":"THU_NHAP",
                 "displayOrder":10}""".formatted(formula));
        ok(cfg, "/api/v1/payroll/components/" + component + "/versions/" + cv + "/activate",
                "{\"version\":0,\"closeOpenEnded\":false}");
        UUID structure = created(cfg, "/api/v1/payroll/salary-structures", """
                {"code":"VP","name":"Văn phòng","criteria":{"legalEntityId":"%s"},"validFrom":"2026-01-01"}"""
                .formatted(w.le()));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .put("/api/v1/payroll/salary-structures/" + structure + "/lines").with(as(cfg))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"version":0,"lines":[{"componentId":"%s","calcOrder":1}]}""".formatted(component)))
                .andExpect(status().isOk());
        ok(cfg, "/api/v1/payroll/salary-structures/" + structure + "/status",
                "{\"status\":\"ACTIVE\",\"version\":1}");

        // 3,000,000 x 10% + 20,000,000 x 1%
        simulate(w.admin(), w, "")
                .andExpect(jsonPath("$.result.lines[?(@.code=='ALW_SCALE')].amount").value(500000))
                .andExpect(jsonPath("$.result.totals.gross").value(20500000));
    }
}
