package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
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
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Pay component catalogue (BRD 04 §4.1: BR-PAY-001 with BR-PAY-004 effective dating and BR-PAY-012 rounding;
 * US-PAY-009) through the REST API, connected as {@code yhrm_app_pay} with RLS.
 */
class ComponentCatalogueIT extends IntegrationTest {

    static final String BASE = "/api/v1/payroll/components";

    record World(UUID tenant, TestUser admin, TestUser viewer, TestUser nobody) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID adminRole = FIX.role(tenant, "PAY_ADMIN", false, PayrollPermissions.COMPONENT_VIEW,
                PayrollPermissions.COMPONENT_UPDATE);
        UUID viewRole = FIX.role(tenant, "PAY_VIEWER", false, PayrollPermissions.COMPONENT_VIEW);
        TestUser admin = FIX.user(tenant, "pay-admin-" + suffix + "@test.local");
        TestUser viewer = FIX.user(tenant, "pay-viewer-" + suffix + "@test.local");
        TestUser nobody = FIX.user(tenant, "pay-nobody-" + suffix + "@test.local");
        FIX.assign(admin, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(viewer, viewRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return new World(tenant, admin, viewer, nobody);
    }

    ResultActions postJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(post(BASE + path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions putJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(put(BASE + path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions getAs(TestUser user, String path) throws Exception {
        return mvc.perform(get(BASE + path).with(as(user)));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    UUID component(World w, String code, String type) throws Exception {
        return UUID.fromString(JsonPath.read(body(postJson(w.admin(), "", """
                {"code":"%s","nameVi":"Khoản %s","nameEn":"Item %s","type":"%s"}""".formatted(code, code, code, type))
                .andExpect(status().isCreated())), "$.id"));
    }

    UUID draft(World w, UUID component, String json) throws Exception {
        return UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/" + component + "/versions", json)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("DRAFT"))), "$.id"));
    }

    static String fixed(String from, String to, String amount) {
        return """
                {"validFrom":"%s",%s"calcMethod":"FIXED","defaultAmount":%s,"roundingMode":"HALF_UP",
                 "roundingUnit":1000,"payslipGroup":"thu_nhap","displayOrder":10}"""
                .formatted(from, to == null ? "" : "\"validTo\":\"" + to + "\",", amount);
    }

    int version(World w, UUID component, UUID versionId) throws Exception {
        return JsonPath.read(body(getAs(w.admin(), "/" + component + "/versions/" + versionId)), "$.version");
    }

    @Test
    void componentsAreCreatedListedAndChanged() throws Exception {
        World w = world("pay-comp");
        UUID basic = UUID.fromString(JsonPath.read(body(postJson(w.admin(), "", """
                {"code":" luong_co_ban ","nameVi":"Lương cơ bản","nameEn":"Basic salary","type":"earning",
                 "contractAllowance":false}""")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("LUONG_CO_BAN"))
                .andExpect(jsonPath("$.type").value("EARNING"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.system").value(false))
                .andExpect(jsonPath("$.version").value(0))), "$.id"));
        UUID meal = component(w, "PC_AN_TRUA", "ALLOWANCE");
        component(w, "BHXH_NLD", "DEDUCTION");

        // code rules: unique per tenant, DDL pattern
        postJson(w.admin(), "", """
                {"code":"LUONG_CO_BAN","nameVi":"Trùng","type":"EARNING"}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("component-code-taken"));
        postJson(w.admin(), "", """
                {"code":"9X","nameVi":"Sai mã","type":"EARNING"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-component-code"));
        postJson(w.admin(), "", """
                {"code":"THUONG","nameVi":"Thưởng","type":"BONUS"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-component-type"));

        // list and filters
        getAs(w.viewer(), "").andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(3)))
                .andExpect(jsonPath("$[0].code").value("BHXH_NLD"));
        getAs(w.viewer(), "?type=ALLOWANCE").andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].id").value(meal.toString()));

        // update: names, type, contract-allowance flag; the code never changes
        putJson(w.admin(), "/" + meal, """
                {"code":"PC_AN_TRUA","nameVi":"Phụ cấp ăn giữa ca","nameEn":"Meal allowance","type":"ALLOWANCE",
                 "contractAllowance":true,"version":0}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.nameVi").value("Phụ cấp ăn giữa ca"))
                .andExpect(jsonPath("$.contractAllowance").value(true)).andExpect(jsonPath("$.version").value(1));
        putJson(w.admin(), "/" + meal, """
                {"nameVi":"Cũ","type":"ALLOWANCE","version":0}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("stale-version"));
        putJson(w.admin(), "/" + meal, """
                {"code":"PC_AN","nameVi":"Đổi mã","type":"ALLOWANCE","version":1}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("component-code-immutable"));
        putJson(w.admin(), "/" + meal, """
                {"nameVi":"Thiếu version","type":"ALLOWANCE"}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("version-required"));

        // deactivate / reactivate
        postJson(w.admin(), "/" + basic + "/deactivate", "{\"version\":0}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("INACTIVE"));
        getAs(w.viewer(), "?status=ACTIVE").andExpect(jsonPath("$", hasSize(2)));
        getAs(w.viewer(), "?status=inactive").andExpect(jsonPath("$", hasSize(1)))
                .andExpect(jsonPath("$[0].code").value("LUONG_CO_BAN"));
        postJson(w.admin(), "/" + basic + "/reactivate", "{\"version\":1}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));

        // another tenant sees nothing of this catalogue
        World other = world("pay-comp-other");
        getAs(other.admin(), "").andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        getAs(other.admin(), "/" + basic).andExpect(status().isNotFound());
        component(other, "LUONG_CO_BAN", "EARNING"); // codes are unique per tenant only

        // every change is row-audited (BR-PAY-121)
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event
                 where tenant_id = ? and object_schema = 'pay' and object_type = 'salary_component'
                   and actor_id = ?""", Integer.class, w.tenant(), w.admin().userId())).isGreaterThanOrEqualTo(6);
    }

    @Test
    void systemComponentsCannotBeDeactivatedNorRetyped() throws Exception {
        World w = world("pay-sys");
        UUID pit = Ids.newId();
        ADMIN.update("""
                insert into pay.salary_component (tenant_id, id, code, name, component_type, is_system)
                values (?, ?, 'PIT', 'Thuế TNCN', 'DEDUCTION', true)""", w.tenant(), pit);
        getAs(w.viewer(), "/" + pit).andExpect(jsonPath("$.system").value(true));
        postJson(w.admin(), "/" + pit + "/deactivate", "{\"version\":0}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("system-component-protected"));
        putJson(w.admin(), "/" + pit, """
                {"nameVi":"Thuế TNCN","type":"EARNING","version":0}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("system-component-protected"));
        putJson(w.admin(), "/" + pit, """
                {"nameVi":"Thuế TNCN","type":"DEDUCTION","status":"INACTIVE","version":0}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("system-component-protected"));
        // names stay editable
        putJson(w.admin(), "/" + pit, """
                {"nameVi":"Thuế thu nhập cá nhân","nameEn":"Personal income tax","type":"DEDUCTION","version":0}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.nameEn").value("Personal income tax"));
    }

    @Test
    void versionsAreEffectiveDatedWithoutOverlap() throws Exception {
        World w = world("pay-ver");
        UUID meal = component(w, "PC_AN_TRUA", "ALLOWANCE");
        String path = "/" + meal + "/versions";

        // a FIXED version: exact decimal amount, VND, rounding, payslip settings
        UUID v1 = draft(w, meal, fixed("2026-01-01", null, "730000.5"));
        getAs(w.viewer(), path + "/" + v1).andExpect(status().isOk())
                .andExpect(jsonPath("$.calcMethod").value("FIXED"))
                .andExpect(jsonPath("$.defaultAmount").value(730000.5))
                .andExpect(jsonPath("$.currencyCode").value("VND"))
                .andExpect(jsonPath("$.roundingMode").value("HALF_UP"))
                .andExpect(jsonPath("$.roundingUnit").value(1000))
                .andExpect(jsonPath("$.payslipGroup").value("THU_NHAP"))
                .andExpect(jsonPath("$.displayOrder").value(10))
                .andExpect(jsonPath("$.showOnPayslip").value(true));
        assertThat(ADMIN.queryForObject("select default_amount::text from pay.component_version where id = ?",
                String.class, v1)).isEqualTo("730000.5000");
        // omitted BR-PAY-002 flags take the DDL defaults (US-PAY-010), stored and shown
        assertThat(ADMIN.queryForMap("""
                select pit_treatment, is_si_basis, is_prorated, gross_net_scope from pay.component_version
                 where id = ?""", v1)).isEqualTo(Map.of("pit_treatment", "TAXABLE", "is_si_basis", false,
                "is_prorated", false, "gross_net_scope", "BOTH"));
        getAs(w.viewer(), path + "/" + v1).andExpect(jsonPath("$.flags.pitTreatment").value("TAXABLE"))
                .andExpect(jsonPath("$.flags.siBasis").value(false))
                .andExpect(jsonPath("$.flags.grossNetScope").value("BOTH"))
                .andExpect(jsonPath("$.flags.pitCapParamKey").doesNotExist());

        // validation problems
        postJson(w.admin(), path, """
                {"validFrom":"2026-01-01","calcMethod":"FIXED"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("default-amount-required"));
        postJson(w.admin(), path, """
                {"validFrom":"2026-01-01","validTo":"2026-01-01","calcMethod":"MANUAL"}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-period"));
        postJson(w.admin(), path, """
                {"validFrom":"2026-01-01","calcMethod":"MANUAL","roundingUnit":5}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-rounding"));
        postJson(w.admin(), path, """
                {"validFrom":"2026-01-01","calcMethod":"MANUAL","currencyCode":"USD"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("currency-not-supported"));
        postJson(w.admin(), path, """
                {"validFrom":"2026-01-01","calcMethod":"FORMULA"}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("formula-required"));
        postJson(w.admin(), path, """
                {"validFrom":"2026-01-01","calcMethod":"FORMULA","formulaId":"%s"}""".formatted(Ids.newId()))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("formula-not-found"));

        // activate the first version
        postJson(w.admin(), path + "/" + v1 + "/activate", "{\"version\":0}").andExpect(status().isOk())
                .andExpect(jsonPath("$.activated.status").value("ACTIVE"))
                .andExpect(jsonPath("$.ended").doesNotExist());
        putJson(w.admin(), path + "/" + v1, fixed("2026-01-01", null, "800000").replace("}", ",\"version\":1}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("version-not-draft"));

        // a new rate from 2027: overlapping the open-ended version is refused with the conflicting version named
        UUID v2 = draft(w, meal, fixed("2027-01-01", null, "1000000"));
        postJson(w.admin(), path + "/" + v2 + "/activate", "{\"version\":0}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("component-version-overlap"))
                .andExpect(jsonPath("$.conflicts", hasSize(1)))
                .andExpect(jsonPath("$.conflicts[0].id").value(v1.toString()));
        // ... unless the open-ended version is ended on the new start date
        postJson(w.admin(), path + "/" + v2 + "/activate", "{\"version\":0,\"closeOpenEnded\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activated.id").value(v2.toString()))
                .andExpect(jsonPath("$.ended.id").value(v1.toString()))
                .andExpect(jsonPath("$.ended.validTo").value("2027-01-01"));

        // resolution by date (valid_to exclusive)
        getAs(w.viewer(), path + "/in-force?date=2026-12-31").andExpect(jsonPath("$.id").value(v1.toString()));
        getAs(w.viewer(), path + "/in-force?date=2027-01-01").andExpect(jsonPath("$.id").value(v2.toString()))
                .andExpect(jsonPath("$.defaultAmount").value(1000000));
        getAs(w.viewer(), path + "/in-force?date=2025-12-31").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("no-version-in-force"));

        // a bounded draft inside an active period stays refused even with closeOpenEnded
        UUID v3 = draft(w, meal, fixed("2026-06-01", "2026-07-01", "900000"));
        postJson(w.admin(), path + "/" + v3 + "/activate", "{\"version\":0,\"closeOpenEnded\":true}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("component-version-overlap"));
        // drafts may be changed and deleted
        putJson(w.admin(), path + "/" + v3, """
                {"validFrom":"2026-06-01","validTo":"2026-07-01","calcMethod":"MANUAL","showOnPayslip":false,
                 "version":0}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.calcMethod").value("MANUAL"))
                .andExpect(jsonPath("$.defaultAmount").doesNotExist())
                .andExpect(jsonPath("$.showOnPayslip").value(false));
        mvc.perform(delete(BASE + path + "/" + v3).param("version", "0").with(as(w.admin())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("stale-version"));
        mvc.perform(delete(BASE + path + "/" + v3).param("version", "1").with(as(w.admin())))
                .andExpect(status().isNoContent());

        // retire: the version no longer resolves
        postJson(w.admin(), path + "/" + v2 + "/retire", "{\"version\":%d}".formatted(version(w, meal, v2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RETIRED"));
        getAs(w.viewer(), path + "/in-force?date=2027-03-01").andExpect(status().isNotFound());
        postJson(w.admin(), path + "/" + v2 + "/retire", "{\"version\":%d}".formatted(version(w, meal, v2)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("version-not-active"));
        getAs(w.viewer(), path).andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].status").value("ACTIVE")).andExpect(jsonPath("$[1].status").value("RETIRED"));

        // versions of an INACTIVE component cannot be activated
        UUID v4 = draft(w, meal, fixed("2028-01-01", null, "1"));
        int cv = JsonPath.read(body(getAs(w.admin(), "/" + meal)), "$.version");
        postJson(w.admin(), "/" + meal + "/deactivate", "{\"version\":%d}".formatted(cv)).andExpect(status().isOk());
        postJson(w.admin(), path + "/" + v4 + "/activate", "{\"version\":0}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("component-inactive"));

        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event
                 where tenant_id = ? and object_schema = 'pay' and object_type = 'component_version'""",
                Integer.class, w.tenant())).isGreaterThanOrEqualTo(8);
    }

    @Test
    void flagsAreStoredReadBackAndValidated() throws Exception {
        World w = world("pay-flags");
        UUID phone = component(w, "PC_DIEN_THOAI", "ALLOWANCE");
        String path = "/" + phone + "/versions";

        // BR-PAY-002: PIT-exempt yet in the SI and KPCĐ basis; a company-policy cap is not needed when EXEMPT
        UUID v = draft(w, phone, """
                {"validFrom":"2027-01-01","calcMethod":"FIXED","defaultAmount":500000,
                 "flags":{"pitTreatment":"exempt","siBasis":true,"tuBasis":true,"prorated":true,
                          "prorationBasis":"std_days","grossNetScope":"net","netGuaranteed":true,
                          "thirteenthMonthBasis":true,"leavePayBasis":true,"severanceBasis":true,
                          "otRateBasis":true}}""");
        getAs(w.viewer(), path + "/" + v).andExpect(status().isOk())
                .andExpect(jsonPath("$.flags.pitTreatment").value("EXEMPT"))
                .andExpect(jsonPath("$.flags.siBasis").value(true))
                .andExpect(jsonPath("$.flags.tuBasis").value(true))
                .andExpect(jsonPath("$.flags.prorated").value(true))
                .andExpect(jsonPath("$.flags.prorationBasis").value("STD_DAYS"))
                .andExpect(jsonPath("$.flags.nonProratedRule").doesNotExist())
                .andExpect(jsonPath("$.flags.grossNetScope").value("NET"))
                .andExpect(jsonPath("$.flags.netGuaranteed").value(true))
                .andExpect(jsonPath("$.flags.thirteenthMonthBasis").value(true))
                .andExpect(jsonPath("$.flags.leavePayBasis").value(true))
                .andExpect(jsonPath("$.flags.severanceBasis").value(true))
                .andExpect(jsonPath("$.flags.otRateBasis").value(true));
        assertThat(ADMIN.queryForMap("""
                select pit_treatment, is_si_basis, is_tu_basis, is_prorated, proration_basis, gross_net_scope,
                       is_net_guaranteed, is_13th_month_basis, is_leave_pay_basis, is_severance_basis,
                       is_ot_rate_basis
                  from pay.component_version where id = ?""", v))
                .containsEntry("pit_treatment", "EXEMPT").containsEntry("is_si_basis", true)
                .containsEntry("is_tu_basis", true).containsEntry("is_prorated", true)
                .containsEntry("proration_basis", "STD_DAYS").containsEntry("gross_net_scope", "NET")
                .containsEntry("is_net_guaranteed", true).containsEntry("is_13th_month_basis", true)
                .containsEntry("is_leave_pay_basis", true).containsEntry("is_severance_basis", true)
                .containsEntry("is_ot_rate_basis", true);

        // a DRAFT's flags are replaced by a PUT: partially exempt with a legal cap key, not prorated, threshold
        putJson(w.admin(), path + "/" + v, """
                {"validFrom":"2027-01-01","calcMethod":"FIXED","defaultAmount":500000,"version":0,
                 "flags":{"pitTreatment":"PARTIAL_EXEMPT","pitCapParamKey":"PIT.EXEMPT.PHONE_MONTHLY",
                          "pitCapAmount":300000.50,"pitCapPeriod":"MONTH","siBasis":true,
                          "nonProratedRule":"THRESHOLD","nonProratedThresholdDays":15,"grossNetScope":"GROSS"}}""")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.flags.pitTreatment").value("PARTIAL_EXEMPT"))
                .andExpect(jsonPath("$.flags.pitCapParamKey").value("PIT.EXEMPT.PHONE_MONTHLY"))
                .andExpect(jsonPath("$.flags.pitCapAmount").value(300000.5))
                .andExpect(jsonPath("$.flags.pitCapPeriod").value("MONTH"))
                .andExpect(jsonPath("$.flags.siBasis").value(true))
                .andExpect(jsonPath("$.flags.tuBasis").value(false))
                .andExpect(jsonPath("$.flags.prorated").value(false))
                .andExpect(jsonPath("$.flags.prorationBasis").doesNotExist())
                .andExpect(jsonPath("$.flags.nonProratedRule").value("THRESHOLD"))
                .andExpect(jsonPath("$.flags.nonProratedThresholdDays").value(15))
                .andExpect(jsonPath("$.flags.grossNetScope").value("GROSS"))
                .andExpect(jsonPath("$.flags.netGuaranteed").value(false))
                .andExpect(jsonPath("$.flags.otRateBasis").value(false))
                .andExpect(jsonPath("$.version").value(1));
        assertThat(ADMIN.queryForMap("""
                select pit_cap_param_key, pit_cap_amount::text as cap, pit_cap_period, is_prorated,
                       non_prorated_rule, non_prorated_threshold_days::text as days, is_net_guaranteed
                  from pay.component_version where id = ?""", v))
                .containsEntry("pit_cap_param_key", "PIT.EXEMPT.PHONE_MONTHLY").containsEntry("cap", "300000.5000")
                .containsEntry("pit_cap_period", "MONTH").containsEntry("is_prorated", false)
                .containsEntry("non_prorated_rule", "THRESHOLD").containsEntry("days", "15.00")
                .containsEntry("is_net_guaranteed", false);
        // omitting the flags on a PUT resets them to the defaults (a PUT replaces the whole DRAFT)
        putJson(w.admin(), path + "/" + v, """
                {"validFrom":"2027-01-01","calcMethod":"FIXED","defaultAmount":500000,"version":1}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.flags.pitTreatment").value("TAXABLE"))
                .andExpect(jsonPath("$.flags.pitCapParamKey").doesNotExist())
                .andExpect(jsonPath("$.flags.siBasis").value(false));

        // invalid combinations are refused with readable codes before any DDL check fires
        Map<String, String> refused = Map.ofEntries(
                Map.entry("{\"pitTreatment\":\"PARTIAL_EXEMPT\",\"pitCapPeriod\":\"MONTH\"}", "pit-cap-required"),
                Map.entry("{\"pitTreatment\":\"PARTIAL_EXEMPT\",\"pitCapAmount\":1000}", "pit-cap-period-required"),
                Map.entry("{\"pitTreatment\":\"TAXABLE\",\"pitCapAmount\":1000}", "pit-cap-not-applicable"),
                Map.entry("{\"pitTreatment\":\"PARTIAL_EXEMPT\",\"pitCapAmount\":0,\"pitCapPeriod\":\"MONTH\"}",
                        "invalid-pit-cap-amount"),
                Map.entry("{\"pitTreatment\":\"PARTIAL_EXEMPT\",\"pitCapParamKey\":\"730000\","
                        + "\"pitCapPeriod\":\"MONTH\"}", "invalid-pit-cap-param-key"),
                Map.entry("{\"pitTreatment\":\"PARTIAL_EXEMPT\",\"pitCapAmount\":1,\"pitCapPeriod\":\"DAY\"}",
                        "invalid-pit-cap-period"),
                Map.entry("{\"pitTreatment\":\"HALF\"}", "invalid-pit-treatment"),
                Map.entry("{\"prorated\":true}", "proration-basis-required"),
                Map.entry("{\"prorationBasis\":\"STD_DAYS\"}", "proration-basis-not-applicable"),
                Map.entry("{\"prorated\":true,\"prorationBasis\":\"STD_DAYS\",\"nonProratedRule\":\"FULL\"}",
                        "non-prorated-rule-not-applicable"),
                Map.entry("{\"nonProratedRule\":\"THRESHOLD\"}", "non-prorated-threshold-required"),
                Map.entry("{\"nonProratedRule\":\"THRESHOLD\",\"nonProratedThresholdDays\":0}",
                        "invalid-non-prorated-threshold"),
                Map.entry("{\"nonProratedRule\":\"FULL\",\"nonProratedThresholdDays\":15}",
                        "non-prorated-threshold-not-applicable"),
                Map.entry("{\"grossNetScope\":\"GROSS\",\"netGuaranteed\":true}", "net-guarantee-not-applicable"),
                Map.entry("{\"grossNetScope\":\"ALL\"}", "invalid-gross-net-scope"));
        for (var e : refused.entrySet()) {
            postJson(w.admin(), path, """
                    {"validFrom":"2028-01-01","calcMethod":"MANUAL","flags":%s}""".formatted(e.getKey()))
                    .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value(e.getValue()));
        }

        // the component type: a deduction is in no salary basis and never net-guaranteed
        UUID loan = component(w, "TRU_VAY", "DEDUCTION");
        postJson(w.admin(), "/" + loan + "/versions", """
                {"validFrom":"2027-01-01","calcMethod":"MANUAL","flags":{"siBasis":true,"severanceBasis":true}}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("flag-not-applicable-to-type"))
                .andExpect(jsonPath("$.flags", hasSize(2)))
                .andExpect(jsonPath("$.flags[0]").value("siBasis"));
        draft(w, loan, """
                {"validFrom":"2027-01-01","calcMethod":"MANUAL","flags":{"prorated":true,
                 "prorationBasis":"CALENDAR_DAYS"}}""");
        // ... and an allowance with SI-basis versions cannot become a deduction
        int cv = JsonPath.read(body(getAs(w.admin(), "/" + phone)), "$.version");
        UUID v2 = draft(w, phone, """
                {"validFrom":"2028-01-01","calcMethod":"MANUAL","flags":{"otRateBasis":true}}""");
        putJson(w.admin(), "/" + phone, """
                {"nameVi":"Khoản trừ","type":"DEDUCTION","version":%d}""".formatted(cv))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("component-type-conflicts-with-flags"))
                .andExpect(jsonPath("$.conflicts", hasSize(1)))
                .andExpect(jsonPath("$.conflicts[0].id").value(v2.toString()))
                .andExpect(jsonPath("$.conflicts[0].flags[0]").value("otRateBasis"));
        // EARNING is paid salary too: the change is allowed
        putJson(w.admin(), "/" + phone, """
                {"nameVi":"Thu nhập điện thoại","type":"EARNING","version":%d}""".formatted(cv))
                .andExpect(status().isOk()).andExpect(jsonPath("$.type").value("EARNING"));
    }

    @Test
    void formulaVersionsNeedAnExistingFormula() throws Exception {
        World w = world("pay-formula");
        UUID ot = component(w, "TIEN_OT", "EARNING");
        UUID formula = Ids.newId();
        ADMIN.update("insert into pay.formula (tenant_id, id, code, name) values (?, ?, 'OT_PAY', 'Tiền làm thêm')",
                w.tenant(), formula);
        UUID v = draft(w, ot, """
                {"validFrom":"2026-01-01","calcMethod":"FORMULA","formulaId":"%s"}""".formatted(formula));
        getAs(w.viewer(), "/" + ot + "/versions/" + v).andExpect(jsonPath("$.formulaId").value(formula.toString()));
        // a formula of another tenant is not visible
        World other = world("pay-formula-other");
        UUID otherOt = component(other, "TIEN_OT", "EARNING");
        postJson(other.admin(), "/" + otherOt + "/versions", """
                {"validFrom":"2026-01-01","calcMethod":"FORMULA","formulaId":"%s"}""".formatted(formula))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("formula-not-found"));
    }

    @Test
    void permissionsAreEnforced() throws Exception {
        World w = world("pay-perm");
        UUID c = component(w, "PC_XANG_XE", "ALLOWANCE");
        getAs(w.viewer(), "/" + c).andExpect(status().isOk());
        getAs(w.viewer(), "/" + c + "/versions").andExpect(status().isOk());
        postJson(w.viewer(), "", """
                {"code":"PC_DT","nameVi":"Phụ cấp điện thoại","type":"ALLOWANCE"}""")
                .andExpect(status().isForbidden());
        postJson(w.viewer(), "/" + c + "/versions", fixed("2026-01-01", null, "500000"))
                .andExpect(status().isForbidden());
        postJson(w.viewer(), "/" + c + "/deactivate", "{\"version\":0}").andExpect(status().isForbidden());
        getAs(w.nobody(), "").andExpect(status().isForbidden());
        assertThat(ADMIN.queryForObject("select count(*) from pay.salary_component where tenant_id = ?",
                Integer.class, w.tenant())).isEqualTo(1);
    }
}
