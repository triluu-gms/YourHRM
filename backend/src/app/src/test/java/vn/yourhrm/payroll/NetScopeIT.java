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
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.GrossUpSimulator;

/**
 * BR-PAY-021 (Phase 2): net scope rules per pay group / tenant through the REST API, People's per-employee scope
 * projected from {@code SalaryChanged.netGuaranteedScope}, and their effect on the gross-up of a NET employee in the
 * simulation and in People's gross-up SPI. Without either the fixed Phase 1 scope applies (golden unchanged).
 */
class NetScopeIT extends PayP2Dev1TestBase {

    static final String SIM_BONUS = ",\"inputs\":[{\"componentCode\":\"BONUS\",\"amount\":5000000}]";

    @Autowired
    GrossUpSimulator grossUp;

    @Test
    void rulesAndTheEmployeesOwnScopeDriveTheGrossUp() throws Exception {
        World w = world("pay-net-scope", PayrollPermissions.COMPONENT_VIEW, PayrollPermissions.COMPONENT_UPDATE);
        component(w.admin(), "BONUS", "EARNING", "MANUAL");
        UUID first = salary(w, "NET", "17460000", "17460000", null, null);

        // P1 scope: the bonus is gross, taxed on top of the agreed net
        String p1 = body(send(w.admin(), post("/api/v1/payroll/simulations"), """
                {"employmentId":"%s","payPeriodId":"%s"%s}""".formatted(w.employment(), w.period(), SIM_BONUS))
                .andExpect(status().isOk()));
        BigDecimal p1Net = new BigDecimal(JsonPath.read(p1, "$.result.totals.net").toString());
        assertThat(p1Net).isLessThan(new BigDecimal("22460000"));

        // validation and permissions
        send(w.admin(), post("/api/v1/payroll/net-scope-rules"), """
                {"componentCodes":["NOPE"],"validFrom":"2027-01-01"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("net-scope-unknown-component"));
        send(w.viewer(), post("/api/v1/payroll/net-scope-rules"), """
                {"componentCodes":["BONUS"],"validFrom":"2027-01-01"}""").andExpect(status().isForbidden());

        // a pay-group rule: the bonus is guaranteed net
        UUID rule = id(send(w.admin(), post("/api/v1/payroll/net-scope-rules"), """
                {"payGroupId":"%s","componentCodes":["bonus"],"validFrom":"2027-01-01"}""".formatted(w.payGroup()))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.componentCodes[0]").value("BONUS")));
        send(w.admin(), post("/api/v1/payroll/net-scope-rules"), """
                {"payGroupId":"%s","componentCodes":[],"validFrom":"2027-01-15"}""".formatted(w.payGroup()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("net-scope-overlap"));
        String scoped = body(send(w.admin(), post("/api/v1/payroll/simulations"), """
                {"employmentId":"%s","payPeriodId":"%s"%s}""".formatted(w.employment(), w.period(), SIM_BONUS))
                .andExpect(status().isOk()));
        BigDecimal net = new BigDecimal(JsonPath.read(scoped, "$.result.totals.net").toString());
        assertThat(net.subtract(new BigDecimal("22460000"))).isBetween(BigDecimal.ZERO, BigDecimal.ONE);

        mvc.perform(get("/api/v1/payroll/net-scope-rules").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(rule.toString()));
        send(w.admin(), put("/api/v1/payroll/net-scope-rules/" + rule), """
                {"componentCodes":[],"validFrom":"2027-01-01","version":0}""").andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1));

        // People's own scope of the employee wins over the rule (now base only)
        salary(w, first, "NET", "17460000", "17460000", null, List.of("BONUS"));
        assertThat(ADMIN.queryForObject("""
                select array_to_string(net_guaranteed_components, ',') from pay.ext_hr_salary
                 where tenant_id = ? and employment_id = ? and net_guaranteed_components is not null""",
                String.class, w.tenant(), w.employment())).isEqualTo("BONUS");
        String own = body(send(w.admin(), post("/api/v1/payroll/simulations"), """
                {"employmentId":"%s","payPeriodId":"%s"%s}""".formatted(w.employment(), w.period(), SIM_BONUS))
                .andExpect(status().isOk()));
        assertThat(new BigDecimal(JsonPath.read(own, "$.result.totals.net").toString())
                .subtract(new BigDecimal("22460000"))).isBetween(BigDecimal.ZERO, BigDecimal.ONE);

        // People's SPI with an explicit scope
        assertThat(in(w.admin(), () -> grossUp.grossForNet(w.employment(), new BigDecimal("17460000"),
                List.of("BONUS"), JAN1.plusDays(14)))).isPresent();

        mvc.perform(delete("/api/v1/payroll/net-scope-rules/" + rule).param("version", "1").with(as(w.admin())))
                .andExpect(status().isNoContent());
    }
}
