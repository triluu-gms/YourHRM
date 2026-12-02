package vn.yourhrm.payroll;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.pit.PitCapKeys;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * Partially PIT-exempt allowances (BR-PAY-003, US-PAY-012) through the REST API: the idempotent presets and the cap
 * resolution through the Legal Parameter Service port (test stand-in, per-tenant values), shown by the split preview.
 * Legal values are the BRD examples, all {@code [verify-legal]}.
 */
class PitExemptionIT extends IntegrationTest {

    static final String BASE = "/api/v1/payroll/components";
    static final String PRESETS = BASE + "/pit-exempt-presets";

    record World(UUID tenant, TestUser admin, TestUser viewer, TestUser nobody) {
    }

    World world(String slug, boolean withLegalValues) {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID adminRole = FIX.role(tenant, "PAY_ADMIN", false, PayrollPermissions.COMPONENT_VIEW,
                PayrollPermissions.COMPONENT_UPDATE);
        UUID viewRole = FIX.role(tenant, "PAY_VIEWER", false, PayrollPermissions.COMPONENT_VIEW);
        TestUser admin = FIX.user(tenant, "pit-admin-" + suffix + "@test.local");
        TestUser viewer = FIX.user(tenant, "pit-viewer-" + suffix + "@test.local");
        TestUser nobody = FIX.user(tenant, "pit-nobody-" + suffix + "@test.local");
        FIX.assign(admin, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(viewer, viewRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        if (withLegalValues) {
            TestLegalParameters.define(tenant, PitCapKeys.MEAL_MONTHLY, 730000);
            TestLegalParameters.define(tenant, PitCapKeys.UNIFORM_YEARLY, 5000000);
            TestLegalParameters.define(tenant, PitCapKeys.HOUSING_TAXABLE_MAX_PCT, 15);
        }
        return new World(tenant, admin, viewer, nobody);
    }

    ResultActions presets(TestUser user, String json) throws Exception {
        var req = post(PRESETS).with(as(user));
        return mvc.perform(json == null ? req : req.contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions split(TestUser user, UUID component, String query) throws Exception {
        return mvc.perform(get(BASE + "/" + component + "/pit-split?" + query).with(as(user)));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    Map<String, UUID> components(World w) throws Exception {
        List<Map<String, Object>> list = JsonPath.read(body(mvc.perform(get(BASE).with(as(w.viewer())))
                .andExpect(status().isOk())), "$");
        Map<String, UUID> ids = new java.util.HashMap<>();
        list.forEach(c -> ids.put((String) c.get("code"), UUID.fromString((String) c.get("id"))));
        return ids;
    }

    @Test
    void presetsAreCreatedOnceAndCompletedWithCompanyCaps() throws Exception {
        World w = world("pay-pit-presets", true);

        presets(w.viewer(), null).andExpect(status().isForbidden());
        presets(w.admin(), """
                {"companyCaps":{"ALW_LUNCH":1}}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("preset-cap-not-applicable"));

        presets(w.admin(), """
                {"validFrom":"2026-01-01","companyCaps":{"ALW_PHONE":1000000}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.validFrom").value("2026-01-01"))
                .andExpect(jsonPath("$.created", containsInAnyOrder("ALW_LUNCH", "ALW_UNIFORM", "ALW_HOUSING",
                        "ALW_PHONE", "ALW_FUEL", "ALW_TRAVEL")))
                .andExpect(jsonPath("$.existing", empty()))
                .andExpect(jsonPath("$.incomplete[*].code", containsInAnyOrder("ALW_FUEL", "ALW_TRAVEL")))
                .andExpect(jsonPath("$.warnings", empty()));

        Map<String, UUID> ids = components(w);
        mvc.perform(get(BASE + "/" + ids.get("ALW_LUNCH") + "/versions/in-force?date=2026-03-31").with(as(w.viewer())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.calcMethod").value("MANUAL"))
                .andExpect(jsonPath("$.flags.pitTreatment").value("PARTIAL_EXEMPT"))
                .andExpect(jsonPath("$.flags.pitCapParamKey").value(PitCapKeys.MEAL_MONTHLY))
                .andExpect(jsonPath("$.flags.pitCapPeriod").value("MONTH"));
        mvc.perform(get(BASE + "/" + ids.get("ALW_FUEL") + "/versions").with(as(w.viewer())))
                .andExpect(jsonPath("$", hasSize(0)));
        mvc.perform(get(BASE + "/" + ids.get("ALW_LUNCH")).with(as(w.viewer())))
                .andExpect(jsonPath("$.type").value("ALLOWANCE"))
                .andExpect(jsonPath("$.contractAllowance").value(true));

        // idempotent: nothing new, nothing changed
        presets(w.admin(), null).andExpect(status().isOk())
                .andExpect(jsonPath("$.created", empty()))
                .andExpect(jsonPath("$.completed", empty()))
                .andExpect(jsonPath("$.existing", hasSize(6)));
        mvc.perform(get(BASE + "/" + ids.get("ALW_LUNCH") + "/versions").with(as(w.viewer())))
                .andExpect(jsonPath("$", hasSize(1)));

        // a company cap given later completes a preset still without a version; one with versions is left alone
        presets(w.admin(), """
                {"validFrom":"2026-01-01","companyCaps":{"ALW_FUEL":2000000,"ALW_PHONE":5}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created", empty()))
                .andExpect(jsonPath("$.completed", containsInAnyOrder("ALW_FUEL")))
                .andExpect(jsonPath("$.existing", hasSize(5)));
        mvc.perform(get(BASE + "/" + ids.get("ALW_PHONE") + "/versions").with(as(w.viewer())))
                .andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].flags.pitCapAmount").value(1000000));
        split(w.viewer(), ids.get("ALW_FUEL"), "date=2026-02-28&amount=2500000")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.exempt").value(2000000))
                .andExpect(jsonPath("$.taxable").value(500000));
    }

    @Test
    void capsResolveThroughTheLegalParameterService() throws Exception {
        World w = world("pay-pit-split", true);
        presets(w.admin(), """
                {"validFrom":"2026-01-01","companyCaps":{"ALW_PHONE":1000000}}""").andExpect(status().isOk());
        Map<String, UUID> ids = components(w);

        // monthly legal cap (meal)
        split(w.viewer(), ids.get("ALW_LUNCH"), "date=2026-03-31&amount=1000000")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.componentCode").value("ALW_LUNCH"))
                .andExpect(jsonPath("$.capKind").value("AMOUNT"))
                .andExpect(jsonPath("$.cap").value(730000))
                .andExpect(jsonPath("$.capPeriod").value("MONTH"))
                .andExpect(jsonPath("$.capSource").value("LEGAL"))
                .andExpect(jsonPath("$.capKey").value(PitCapKeys.MEAL_MONTHLY))
                .andExpect(jsonPath("$.legalPackId").value(TestLegalParameters.PACK_ID.toString()))
                .andExpect(jsonPath("$.exempt").value(730000))
                .andExpect(jsonPath("$.taxable").value(270000));
        split(w.viewer(), ids.get("ALW_LUNCH"), "date=2026-03-31&amount=730000")
                .andExpect(jsonPath("$.exempt").value(730000)).andExpect(jsonPath("$.taxable").value(0));

        // yearly cap with the year to date crossing it this month (uniform)
        split(w.viewer(), ids.get("ALW_UNIFORM"), "date=2026-06-30&amount=3000000&usedInPeriod=3000000")
                .andExpect(jsonPath("$.capPeriod").value("YEAR"))
                .andExpect(jsonPath("$.capRemainingBefore").value(2000000))
                .andExpect(jsonPath("$.exempt").value(2000000))
                .andExpect(jsonPath("$.taxable").value(1000000))
                .andExpect(jsonPath("$.usedInPeriodAfter").value(5000000));

        // housing: taxable part at most 15% of the other taxable income
        split(w.viewer(), ids.get("ALW_HOUSING"), "date=2026-03-31&amount=5000000&otherTaxableIncome=20000000")
                .andExpect(jsonPath("$.capKind").value("TAXABLE_SHARE_OF_OTHER_INCOME"))
                .andExpect(jsonPath("$.maxTaxablePct").value(15))
                .andExpect(jsonPath("$.taxableLimit").value(3000000))
                .andExpect(jsonPath("$.exempt").value(2000000))
                .andExpect(jsonPath("$.taxable").value(3000000));
        split(w.viewer(), ids.get("ALW_HOUSING"), "date=2026-03-31&amount=5000000")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("other-taxable-income-required"));

        // company-policy cap (phone)
        split(w.viewer(), ids.get("ALW_PHONE"), "date=2026-03-31&amount=1500000")
                .andExpect(jsonPath("$.capSource").value("COMPANY"))
                .andExpect(jsonPath("$.exempt").value(1000000))
                .andExpect(jsonPath("$.taxable").value(500000));

        // key and amount both set: the lower wins
        UUID canteen = UUID.fromString(JsonPath.read(body(mvc.perform(post(BASE).with(as(w.admin()))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"code":"ALW_CANTEEN","nameVi":"Ăn ca theo quy chế","type":"ALLOWANCE"}"""))
                .andExpect(status().isCreated())), "$.id"));
        UUID draft = UUID.fromString(JsonPath.read(body(mvc.perform(post(BASE + "/" + canteen + "/versions")
                .with(as(w.admin())).contentType(MediaType.APPLICATION_JSON).content("""
                        {"validFrom":"2026-01-01","calcMethod":"MANUAL","flags":{"pitTreatment":"PARTIAL_EXEMPT",
                         "pitCapParamKey":"%s","pitCapAmount":500000,"pitCapPeriod":"MONTH"}}"""
                        .formatted(PitCapKeys.MEAL_MONTHLY)))
                .andExpect(status().isCreated())), "$.id"));
        // a DRAFT can be previewed by id; without it there is no version in force
        split(w.viewer(), canteen, "date=2026-03-31&amount=730000")
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("no-version-in-force"));
        split(w.viewer(), canteen, "date=2026-03-31&amount=730000&versionId=" + draft)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.versionStatus").value("DRAFT"))
                .andExpect(jsonPath("$.capSource").value("LOWER_OF_LEGAL_AND_COMPANY"))
                .andExpect(jsonPath("$.legalValue").value(730000))
                .andExpect(jsonPath("$.companyAmount").value(500000))
                .andExpect(jsonPath("$.exempt").value(500000))
                .andExpect(jsonPath("$.taxable").value(230000));

        // refused inputs and access
        split(w.viewer(), ids.get("ALW_LUNCH"), "date=2026-03-31&amount=-1")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-pit-split-amount"));
        split(w.viewer(), ids.get("ALW_LUNCH"), "amount=1")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("date-required"));
        split(w.viewer(), ids.get("ALW_LUNCH"), "date=2025-12-31&amount=1")
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("no-version-in-force"));
        split(w.nobody(), ids.get("ALW_LUNCH"), "date=2026-03-31&amount=1").andExpect(status().isForbidden());
    }

    @Test
    void aMissingLegalParameterFailsClosed() throws Exception {
        World w = world("pay-pit-nolps", false);
        presets(w.admin(), """
                {"validFrom":"2026-01-01"}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created", hasSize(6)))
                .andExpect(jsonPath("$.warnings", hasSize(3)));
        Map<String, UUID> ids = components(w);
        split(w.viewer(), ids.get("ALW_LUNCH"), "date=2026-03-31&amount=100")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("legal-parameter-missing"));

        TestLegalParameters.define(w.tenant(), PitCapKeys.MEAL_MONTHLY, "not a number");
        split(w.viewer(), ids.get("ALW_LUNCH"), "date=2026-03-31&amount=100")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("legal-parameter-invalid"));
        TestLegalParameters.undefine(w.tenant(), PitCapKeys.MEAL_MONTHLY);
    }
}
