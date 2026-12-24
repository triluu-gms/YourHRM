package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.PayCostEstimates;
import vn.yourhrm.dev.DevReleaseJob;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.common.entitlement.Entitlements.Access;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestEntitlements;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-PAY-124 / IF-PAY-P-15 (Phase 2): the pay cost estimate through REST and the published in-process API. BRD §5
 * example law ({@code [verify-legal]}): 20,000,000 gross nets 17,460,000 and costs the employer 24,700,000 (SI 17%,
 * HI 3%, UI 1%, TNLĐ-BNN 0.5%, KPCĐ 2%); the same net grosses back up to 20,000,000.
 */
class CostEstimateIT extends IntegrationTest {

    @Autowired
    PayCostEstimates estimates;

    ResultActions estimate(TestUser u, String json) throws Exception {
        return mvc.perform(post("/api/v1/payroll/cost-estimates").with(as(u)).contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    @Test
    void grossNetAndEmployerCost() throws Exception {
        UUID tenant = FIX.tenant("pay-estimate");
        String suffix = tenant.toString().substring(24);
        SimulationIT.law(tenant);
        UUID role = FIX.role(tenant, "PAY_EST", false, PayrollPermissions.ESTIMATE_RUN);
        TestUser user = FIX.user(tenant, "est-" + suffix + "@test.local");
        TestUser none = FIX.user(tenant, "est-none-" + suffix + "@test.local");
        FIX.assign(user, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);

        estimate(user, """
                {"basis":"GROSS","amount":20000000,"region":"I","asOf":"2027-01-15"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gross").value(20000000))
                .andExpect(jsonPath("$.net").value(17460000))
                .andExpect(jsonPath("$.employeeInsurance").value(2100000))
                .andExpect(jsonPath("$.pit").value(440000))
                .andExpect(jsonPath("$.employerInsurance").value(4300000))
                .andExpect(jsonPath("$.tradeUnionFee").value(400000))
                .andExpect(jsonPath("$.employerCost").value(24700000))
                .andExpect(jsonPath("$.asOf").value("2027-01-31"))
                .andExpect(jsonPath("$.engineVersion").exists());
        estimate(user, """
                {"basis":"NET","amount":17460000,"region":"I","asOf":"2027-01-15"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.gross").value(20000000))
                .andExpect(jsonPath("$.net").value(17460000))
                .andExpect(jsonPath("$.employerPit").value(440000));
        // a dependant and a non-resident
        estimate(user, """
                {"basis":"GROSS","amount":20000000,"region":"I","dependants":1,"asOf":"2027-01-15"}""")
                .andExpect(jsonPath("$.pit").value(125000));
        estimate(user, """
                {"basis":"GROSS","amount":20000000,"region":"I","taxResidency":"NON_RESIDENT","asOf":"2027-01-15"}""")
                .andExpect(jsonPath("$.pit").value(4000000));

        estimate(user, """
                {"basis":"BOTH","amount":1,"region":"I"}""").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-estimate-request"));
        estimate(user, """
                {"basis":"GROSS","amount":20000000,"asOf":"2027-01-15"}""").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("region-unknown"));
        estimate(none, """
                {"basis":"GROSS","amount":20000000,"region":"I"}""").andExpect(status().isForbidden());

        // the in-process API Recruitment / People call
        PayCostEstimates.Estimate e = SimulationIT.in(user, () -> estimates.estimate(new PayCostEstimates.Request(
                "NET", new BigDecimal("17460000"), List.of(), null, null, null, "I", null, null, null, null,
                LocalDate.of(2027, 1, 15))));
        assertThat(e.gross()).isEqualByComparingTo("20000000");
        assertThat(e.employerCost()).isEqualByComparingTo("24700000");
    }

    /** PAY-P2-04: the estimate is its own always-on capability, open without a payroll subscription. */
    @Test
    void ownBaselineCapabilityWithoutAPayrollSubscription() throws Exception {
        UUID tenant = FIX.tenant("pay-estimate-baseline");
        String suffix = tenant.toString().substring(24);
        SimulationIT.law(tenant);
        UUID role = FIX.role(tenant, "PAY_EST", false, PayrollPermissions.ESTIMATE_RUN);
        TestUser user = FIX.user(tenant, "est-b-" + suffix + "@test.local");
        FIX.assign(user, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestEntitlements.set(tenant, "module.pay", Access.NONE);

        estimate(user, """
                {"basis":"GROSS","amount":20000000,"region":"I","asOf":"2027-01-15"}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.net").value(17460000));
        assertThat(Class.forName("vn.yourhrm.payroll.internal.web.estimate.CostEstimateController")
                .getAnnotation(Baseline.class).value()).isEqualTo("baseline.pay.cost_estimate");
        assertThat(DevReleaseJob.entitlementSeedSql(tenant)).contains("'baseline.pay.cost_estimate', 'pay'");
    }
}
