package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.InsuranceParticipationChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Off-cycle and bonus runs for a chosen set of employees (US-PAY-084, decision P14-01) through the REST API: the
 * population by imported employee numbers or a filter, only the enabled components, PIT month-cumulative with the
 * earlier runs of the tax month (BR-PAY-052), approved and paid like a regular run. No attendance is needed.
 */
class OffCycleRunIT extends IntegrationTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    static final String BASE = "/api/v1/payroll/runs";

    @Autowired
    ApplicationEventPublisher events;

    record World(UUID tenant, UUID le, UUID group, UUID period, List<UUID> employments, List<String> numbers,
            TestUser pay, TestUser hr, TestUser owner) {
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        String[] payPerms = {PayrollPermissions.PAYGROUP_VIEW, PayrollPermissions.PAYGROUP_UPDATE,
                PayrollPermissions.CALENDAR_PUBLISH, PayrollPermissions.RUN_VIEW, PayrollPermissions.RUN_UPDATE,
                PayrollPermissions.RUN_SUBMIT, PayrollPermissions.RUN_PAY, PayrollPermissions.PIT_VIEW,
                PayrollPermissions.COMPONENT_VIEW, PayrollPermissions.COMPONENT_UPDATE, PayrollPermissions.INPUT_VIEW,
                PayrollPermissions.INPUT_UPDATE};
        UUID payRole = FIX.role(tenant, "PAY_OFF", false, payPerms);
        TestUser pay = FIX.user(tenant, "off-pay-" + suffix + "@test.local");
        FIX.assign(pay, payRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        List<String> hrCodes = new ArrayList<>(FIX.allCorePermissions());
        hrCodes.add(PayrollPermissions.RUN_VIEW);
        UUID hrRole = FIX.role(tenant, "HR_ADMIN", false, hrCodes.toArray(String[]::new));
        TestUser hr = FIX.user(tenant, "off-hr-" + suffix + "@test.local");
        FIX.assign(hr, hrRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser owner = FIX.owner(tenant);
        PitLedgerIT.pitLaw(tenant);

        String g = send(pay, post("/api/v1/payroll/pay-groups"), """
                {"code":"OFF","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID group = UUID.fromString(JsonPath.read(g, "$.id"));
        send(pay, post("/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate"), "{}")
                .andExpect(status().isOk());
        UUID period = ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = ?""",
                UUID.class, tenant, group, java.sql.Date.valueOf(JAN1));
        List<UUID> employments = new ArrayList<>();
        List<String> numbers = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            UUID e = Ids.newId();
            String no = "O" + i + "-" + suffix;
            hire(tenant, le, group, pay, Ids.newId(), e, no, i == 0 ? "20000000" : "15000000");
            employments.add(e);
            numbers.add(no);
        }
        return new World(tenant, le, group, period, employments, numbers, pay, hr, owner);
    }

    void hire(UUID tenant, UUID le, UUID group, TestUser actor, UUID person, UUID employment, String no,
            String base) throws Exception {
        SimulationIT.in(actor, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, JAN1.minusYears(1), false, "NEW",
                    no, "Lê Thị Thưởng", JAN1.minusYears(1), null, null, "EMPLOYEE", null, null, null, null,
                    null, null, null, null, null, null, List.of()));
            for (String type : List.of("SI", "HI", "UI", "OA_OD")) {
                events.publishEvent(new InsuranceParticipationChanged(tenant, le, person, employment,
                        JAN1.minusYears(1), Ids.newId(), type, true, "FIRST_CONTRACT", null, false, null, null,
                        JAN1.minusYears(1), null, "ACTIVE", "HIRE"));
            }
            events.publishEvent(PayrollRunIT.salary(tenant, le, person, employment, base));
            return null;
        });
        ADMIN.update("""
                insert into pay.pay_group_assignment (tenant_id, employment_id, pay_group_id, legal_entity_id,
                       valid_from, source)
                values (?, ?, ?, ?, '2026-01-01', 'RULE')""", tenant, employment, group, le);
    }

    void component(TestUser admin, String code, String type, String method, String amount) throws Exception {
        UUID c = id(send(admin, post("/api/v1/payroll/components"), """
                {"code":"%s","nameVi":"Khoản %s","type":"%s"}""".formatted(code, code, type))
                .andExpect(status().isCreated()));
        String fixed = amount == null ? "" : "\"defaultAmount\":" + amount + ",";
        UUID v = id(send(admin, post("/api/v1/payroll/components/" + c + "/versions"), """
                {"validFrom":"2026-01-01","calcMethod":"%s",%s"payslipGroup":"THU_NHAP","displayOrder":10}"""
                .formatted(method, fixed)).andExpect(status().isCreated()));
        send(admin, post("/api/v1/payroll/components/" + c + "/versions/" + v + "/activate"),
                "{\"version\":0,\"closeOpenEnded\":false}").andExpect(status().isOk());
    }

    ResultActions send(TestUser user, MockHttpServletRequestBuilder b, String json) throws Exception {
        return mvc.perform(b.with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id"));
    }

    void decide(TestUser approver, UUID subjectId) throws Exception {
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, subjectId);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(approver))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
    }

    static BigDecimal pit(UUID run, UUID employment, String column) {
        return ADMIN.queryForObject("select " + column + " from pay.pit_withholding where run_id = ? and"
                + " employment_id = ?", BigDecimal.class, run, employment);
    }

    @Test
    void aBonusRunPaysOnlyTheEnabledComponentToTheChosenEmployeesWithMonthCumulativePit() throws Exception {
        World w = world("pay-offcycle-bonus");
        UUID a = w.employments().get(0);
        UUID b = w.employments().get(1);
        component(w.pay(), "TET_BONUS", "EARNING", "FIXED", "30000000");
        component(w.pay(), "BONUS", "EARNING", "MANUAL", null);
        String ids = "{\"payGroupId\":\"%s\",\"payPeriodId\":\"%s\",".formatted(w.group(), w.period());

        // only off-cycle / bonus / correction runs choose; only active earnings / allowances / deductions are enabled
        send(w.pay(), post(BASE), ids + """
                "runType":"REGULAR","population":{"employeeNos":["%s"]}}""".formatted(w.numbers().get(0)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("population-not-allowed"));
        send(w.pay(), post(BASE), ids + """
                "runType":"BONUS","components":["NOT_A_COMPONENT"]}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("component-not-enabled"));
        send(w.pay(), post(BASE), ids + """
                "runType":"BONUS","population":{"employeeNos":["NOPE"]}}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("population-empty"));

        // a Tết bonus run: one imported employee number (one unknown), the TET_BONUS component enabled
        UUID bonus = id(send(w.pay(), post(BASE), ids + """
                "runType":"BONUS","population":{"employeeNos":["%s","NOPE"]},"components":["tet_bonus"]}"""
                .formatted(w.numbers().get(0)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.enabledComponents[0]").value("TET_BONUS"))
                .andExpect(jsonPath("$.population.employmentIds[0]").value(a.toString())));
        send(w.pay(), post(BASE + "/" + bonus + "/calculate"), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CALCULATED"))
                .andExpect(jsonPath("$.totals.headcount").value(1))
                .andExpect(jsonPath("$.totals.gross").value(30000000));
        mvc.perform(get(BASE + "/" + bonus + "/employees/" + a).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.lines[?(@.componentCode=='TET_BONUS')].amount").value(30000000.0))
                .andExpect(jsonPath("$.lines[?(@.componentCode=='BASE_SALARY')].amount").value(0.0))
                .andExpect(jsonPath("$.contributions").isEmpty());

        // the population is replaced on a calculated run: back to DRAFT, the unknown number reported
        send(w.pay(), put(BASE + "/" + bonus + "/population"), """
                {"employeeNos":["%s","%s","NOPE"],"components":["TET_BONUS"]}"""
                .formatted(w.numbers().get(0), w.numbers().get(1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.run.status").value("DRAFT"))
                .andExpect(jsonPath("$.unknownEmployeeNos[0]").value("NOPE"));
        send(w.pay(), post(BASE + "/" + bonus + "/calculate"), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.headcount").value(2))
                .andExpect(jsonPath("$.totals.gross").value(60000000));
        send(w.pay(), put(BASE + "/" + bonus + "/population"), """
                {"employeeNos":["%s"],"components":["TET_BONUS"]}""".formatted(w.numbers().get(0)))
                .andExpect(status().isOk());
        send(w.pay(), post(BASE + "/" + bonus + "/calculate"), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.headcount").value(1));
        BigDecimal bonusPit = pit(bonus, a, "pit_amount");
        assertThat(bonusPit).isPositive();

        // approved and paid like a regular run
        send(w.pay(), post(BASE + "/" + bonus + "/submit"), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUBMITTED"));
        decide(w.hr(), bonus);
        decide(w.owner(), bonus);
        assertThat(PayrollRunIT.runStatus(bonus)).isEqualTo("APPROVED");
        send(w.pay(), post(BASE + "/" + bonus + "/paid"), "{\"paidOn\":\"2027-01-25\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PAID"));

        // an off-cycle run of variable inputs: only the inputs targeted at OFFCYCLE, filtered to the chosen ones
        send(w.pay(), post("/api/v1/payroll/pay-periods/" + w.period() + "/inputs"), """
                {"rows":[{"employmentId":"%s","componentCode":"BONUS","amount":10000000,"targetRunType":"OFFCYCLE"},
                         {"employmentId":"%s","componentCode":"BONUS","amount":4000000,"targetRunType":"OFFCYCLE"},
                         {"employmentId":"%s","componentCode":"BONUS","amount":7000000}]}"""
                .formatted(a, b, w.employments().get(2))).andExpect(status().isCreated());
        UUID offcycle = id(send(w.pay(), post(BASE), ids + """
                "runType":"OFFCYCLE","population":{"employmentIds":["%s"]}}""".formatted(a))
                .andExpect(status().isCreated()));
        send(w.pay(), post(BASE + "/" + offcycle + "/calculate"), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.headcount").value(1))
                .andExpect(jsonPath("$.totals.gross").value(10000000));
        // BR-PAY-052: the bonus run's PIT is already withheld in the tax month
        assertThat(pit(offcycle, a, "pit_already_withheld")).isEqualByComparingTo(bonusPit);
        assertThat(pit(offcycle, a, "pit_month_total")).isEqualByComparingTo(
                pit(offcycle, a, "pit_amount").add(bonusPit));
        // no filter: every employee with an OFFCYCLE input
        send(w.pay(), put(BASE + "/" + offcycle + "/population"), "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.run.population").doesNotExist());
        send(w.pay(), post(BASE + "/" + offcycle + "/calculate"), "").andExpect(status().isOk())
                .andExpect(jsonPath("$.totals.headcount").value(2))
                .andExpect(jsonPath("$.totals.gross").value(14000000));
        send(w.pay(), post(BASE + "/" + offcycle + "/submit"), "").andExpect(status().isOk());
        decide(w.hr(), offcycle);
        decide(w.owner(), offcycle);
        assertThat(PayrollRunIT.runStatus(offcycle)).isEqualTo("APPROVED");
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.variable_input where tenant_id = ? and status = 'CONSUMED'""", Integer.class,
                w.tenant())).isEqualTo(2);
    }
}
