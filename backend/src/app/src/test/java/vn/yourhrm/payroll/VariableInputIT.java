package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.core.api.ImportType.ImportContext;
import vn.yourhrm.core.api.ImportType.ImportRow;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Variable inputs (BR-PAY-029, US-PAY-052) through the REST API as {@code yhrm_app_pay}: a manual batch in the grid,
 * the row checks, single-row changes, the rollback of a batch, the lock of a cut-off period, the data scope, the
 * kernel reading them, and the Excel import type ({@code PAY_VARIABLE_INPUT}) with its rollback.
 */
class VariableInputIT extends IntegrationTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    List<ImportType> importTypes;

    record World(UUID tenant, UUID le, UUID employment, String employeeNo, UUID group, UUID period, TestUser admin,
            TestUser otherLe, TestUser none) {
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        UUID role = FIX.role(tenant, "PAY_INPUT", false, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH,
                PayrollPermissions.COMPONENT_VIEW, PayrollPermissions.COMPONENT_UPDATE, PayrollPermissions.INPUT_VIEW,
                PayrollPermissions.INPUT_UPDATE, PayrollPermissions.SIMULATION_RUN);
        UUID weak = FIX.role(tenant, "PAY_WEAK", false, PayrollPermissions.PAYGROUP_VIEW);
        TestUser admin = FIX.user(tenant, "in-admin-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "in-other-" + suffix + "@test.local");
        TestUser none = FIX.user(tenant, "in-none-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);
        FIX.assign(none, weak, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        SimulationIT.law(tenant);

        UUID group = id(send(admin, post("/api/v1/payroll/pay-groups"), """
                {"code":"VP","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,"payDayMonthOffset":1,
                 "stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le)).andExpect(status().isCreated()));
        send(admin, post("/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate"), "{}")
                .andExpect(status().isOk());
        UUID period = ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = ?""",
                UUID.class, tenant, group, java.sql.Date.valueOf(JAN1));

        component(admin, "BONUS", "EARNING", "MANUAL");
        component(admin, "DED_DAMAGE", "DEDUCTION", "IMPORT");
        component(admin, "ALW_FIX", "ALLOWANCE", "FIXED");

        UUID person = Ids.newId();
        UUID employment = Ids.newId();
        String no = "NV-" + suffix;
        SimulationIT.in(admin, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, JAN1.minusYears(1), false, "NEW",
                    no, "Trần Thị Nhập", JAN1.minusYears(1), null, null, "EMPLOYEE", null, null, null, null, null,
                    null, null, null, null, null, List.of()));
            events.publishEvent(new SalaryChanged(tenant, le, person, employment, JAN1.minusYears(1), "HIRE",
                    Ids.newId(), null, "GROSS", "MONTHLY", new BigDecimal("20000000"), null, List.of(), null, "VND",
                    null, null, null, List.of(), "HIRE", null, JAN1.minusYears(1), null, null, null, null, null,
                    false, null, false));
            return null;
        });
        return new World(tenant, le, employment, no, group, period, admin, other, none);
    }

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

    ResultActions send(TestUser user, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder b,
            String json) throws Exception {
        return mvc.perform(b.with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id"));
    }

    String inputs(World w) {
        return "/api/v1/payroll/pay-periods/" + w.period() + "/inputs";
    }

    ResultActions simulate(World w) throws Exception {
        return send(w.admin(), post("/api/v1/payroll/simulations"), """
                {"employmentId":"%s","payPeriodId":"%s"}""".formatted(w.employment(), w.period()));
    }

    @Test
    void gridBatchesChangesRollbackAndLock() throws Exception {
        World w = world("pay-inputs");
        String batch = send(w.admin(), post(inputs(w)), """
                {"rows":[{"employmentId":"%s","componentCode":"bonus","amount":5000000},
                         {"employeeNo":"%s","componentCode":"DED_DAMAGE","qty":2,"rate":50000,
                          "effectiveDate":"2027-01-10"}]}""".formatted(w.employment(), w.employeeNo()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.source").value("MANUAL"))
                .andExpect(jsonPath("$.rowCount").value(2))
                .andExpect(jsonPath("$.rows[1].value").value(100000))
                .andReturn().getResponse().getContentAsString();
        UUID batchId = UUID.fromString(JsonPath.read(batch, "$.id"));
        UUID bonusId = UUID.fromString(JsonPath.read(batch, "$.rows[0].id"));

        // row checks: all or nothing, the first bad row named
        send(w.admin(), post(inputs(w)), """
                {"rows":[{"employmentId":"%s","componentCode":"BONUS","amount":1},
                         {"employmentId":"%s","componentCode":"ALW_FIX","amount":1}]}"""
                .formatted(w.employment(), w.employment()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("component-not-variable"))
                .andExpect(jsonPath("$.row").value(2));
        send(w.admin(), post(inputs(w)), """
                {"rows":[{"employmentId":"%s","componentCode":"BONUS","amount":1,"effectiveDate":"2027-02-01"}]}"""
                .formatted(w.employment())).andExpect(jsonPath("$.code").value("date-outside-period"));
        send(w.admin(), post(inputs(w)), """
                {"rows":[{"employeeNo":"NOPE","componentCode":"BONUS","amount":1}]}""")
                .andExpect(jsonPath("$.code").value("employment-not-found"));
        send(w.admin(), post(inputs(w)), """
                {"rows":[{"employmentId":"%s","componentCode":"BONUS"}]}""".formatted(w.employment()))
                .andExpect(jsonPath("$.code").value("amount-or-quantity"));
        mvc.perform(get(inputs(w)).with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        // the kernel reads them: bonus earned, damage deducted
        simulate(w).andExpect(jsonPath("$.result.totals.gross").value(25000000))
                .andExpect(jsonPath("$.result.totals.deductions").value(100000));

        // a single change, a cancellation, then the batch rollback
        send(w.admin(), put("/api/v1/payroll/inputs/" + bonusId), "{\"amount\":6000000,\"version\":0}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.amount").value(6000000));
        send(w.admin(), put("/api/v1/payroll/inputs/" + bonusId), "{\"amount\":7000000,\"version\":0}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("stale-version"));
        UUID single = id(send(w.admin(), post(inputs(w)), """
                {"rows":[{"employmentId":"%s","componentCode":"BONUS","amount":1000}]}""".formatted(w.employment())));
        UUID singleRow = UUID.fromString(JsonPath.read(mvc.perform(get(inputs(w)).with(as(w.admin()))
                .param("status", "ACTIVE")).andReturn().getResponse().getContentAsString(),
                "$[?(@.batchId=='" + single + "')].id").toString().replaceAll("[\\[\\]\"]", ""));
        mvc.perform(delete("/api/v1/payroll/inputs/" + singleRow).param("version", "0").with(as(w.admin())))
                .andExpect(status().isNoContent());
        int batchVersion = ADMIN.queryForObject("select version from pay.input_batch where id = ?", Integer.class,
                batchId);
        send(w.admin(), post("/api/v1/payroll/input-batches/" + batchId + "/rollback"),
                "{\"version\":" + batchVersion + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ROLLED_BACK"))
                .andExpect(jsonPath("$.rows[0].status").value("CANCELLED"));
        simulate(w).andExpect(jsonPath("$.result.totals.gross").value(20000000));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where object_type = 'variable_input'""", Integer.class))
                .isPositive();

        // scope, then the cut-off lock
        mvc.perform(get(inputs(w)).with(as(w.none()))).andExpect(status().isForbidden());
        mvc.perform(get(inputs(w)).with(as(w.otherLe()))).andExpect(status().isNotFound());
        ADMIN.update("update pay.pay_period set status = 'INPUT_CUTOFF', input_cutoff_at = now() where id = ?", w.period());
        send(w.admin(), post(inputs(w)), """
                {"rows":[{"employmentId":"%s","componentCode":"BONUS","amount":1}]}""".formatted(w.employment()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("inputs-locked"));
    }

    @Test
    void excelImportTypeValidatesCommitsAndRollsBack() throws Exception {
        World w = world("pay-inputs-import");
        ImportType type = importTypes.stream().filter(t -> "PAY_VARIABLE_INPUT".equals(t.definition().code()))
                .findFirst().orElseThrow();
        UUID job = Ids.newId();
        ImportContext ctx = new ImportContext(w.tenant(), job, "PAY_VARIABLE_INPUT", "NORMAL", w.le(), null,
                Set.of());
        Map<String, Object> good = new HashMap<>();
        good.put("employee_no", w.employeeNo());
        good.put("pay_group_code", "VP");
        good.put("period_month", JAN1);
        good.put("component_code", "BONUS");
        good.put("amount", new BigDecimal("2500000"));
        Map<String, Object> bad = new HashMap<>(good);
        bad.put("pay_group_code", "NOPE");

        assertThat(SimulationIT.in(w.admin(), () -> type.validate(ctx, new ImportRow(1, "k1", null, good))))
                .isEmpty();
        assertThat(SimulationIT.in(w.admin(), () -> type.validate(ctx, new ImportRow(2, "k2", null, bad))))
                .extracting(ImportType.RowMessage::code).containsExactly("period-not-found");
        // validation wrote nothing
        assertThat(ADMIN.queryForObject("select count(*) from pay.variable_input where tenant_id = ?",
                Integer.class, w.tenant())).isZero();

        ImportType.CommitResult r = SimulationIT.in(w.admin(), () -> type.commit(ctx, new ImportRow(1, "k1", null,
                good)));
        assertThat(r.targetEntity()).isEqualTo("pay.variable_input");
        assertThat(ADMIN.queryForMap("""
                select b.source, b.status, b.row_count from pay.input_batch b
                 where b.tenant_id = ? and b.import_job_id = ?""", w.tenant(), job))
                .containsEntry("source", "IMPORT").containsEntry("status", "APPLIED").containsEntry("row_count", 1);
        simulate(w).andExpect(jsonPath("$.result.totals.gross").value(22500000));

        assertThat(SimulationIT.in(w.admin(), () -> type.undoBlockers(ctx, List.of()))).isEmpty();
        SimulationIT.in(w.admin(), () -> {
            type.undo(ctx, List.of());
            return null;
        });
        assertThat(ADMIN.queryForObject("""
                select status from pay.input_batch where tenant_id = ? and import_job_id = ?""", String.class,
                w.tenant(), job)).isEqualTo("ROLLED_BACK");
        simulate(w).andExpect(jsonPath("$.result.totals.gross").value(20000000));
    }
}
