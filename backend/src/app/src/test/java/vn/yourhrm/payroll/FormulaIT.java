package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * BR-PAY-005 / US-PAY-001..006 through the REST API as {@code yhrm_app_pay}: formulas and their versions, compile on
 * publish against the tenant's real references (components, lookup tables, pay scales, T&amp;A categories, legal
 * parameters), the tenant-wide cycle check (P9-01) on formula publication and component activation, and the guards.
 */
class FormulaIT extends IntegrationTest {

    static final String BASE = "/api/v1/payroll/formulas";

    record World(UUID tenant, TestUser admin, TestUser viewer) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID adminRole = FIX.role(tenant, "PAY_FORMULA_ADMIN", false, PayrollPermissions.FORMULA_VIEW,
                PayrollPermissions.FORMULA_UPDATE, PayrollPermissions.COMPONENT_VIEW,
                PayrollPermissions.COMPONENT_UPDATE);
        UUID viewRole = FIX.role(tenant, "PAY_FORMULA_VIEWER", false, PayrollPermissions.FORMULA_VIEW);
        TestUser admin = FIX.user(tenant, "formula-admin-" + suffix + "@test.local");
        TestUser viewer = FIX.user(tenant, "formula-viewer-" + suffix + "@test.local");
        FIX.assign(admin, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(viewer, viewRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return new World(tenant, admin, viewer);
    }

    ResultActions send(TestUser user, String method, String path, String json) throws Exception {
        var b = "PUT".equals(method) ? put(path) : post(path);
        return mvc.perform(b.with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(body(r), "$.id"));
    }

    UUID formula(World w, String code, String resultType) throws Exception {
        return id(send(w.admin(), "POST", BASE, """
                {"code":"%s","name":"Công thức %s","resultType":"%s"}""".formatted(code, code, resultType))
                .andExpect(status().isCreated()));
    }

    UUID draft(World w, UUID formula, String from, String expression) throws Exception {
        return id(send(w.admin(), "POST", BASE + "/" + formula + "/versions", """
                {"validFrom":"%s","expression":%s}""".formatted(from, json(expression)))
                .andExpect(status().isCreated()));
    }

    int version(World w, String path) throws Exception {
        return JsonPath.read(body(mvc.perform(get(path).with(as(w.admin())))), "$.version");
    }

    ResultActions publish(World w, UUID formula, UUID v, boolean closeOpenEnded) throws Exception {
        String path = BASE + "/" + formula + "/versions/" + v;
        return send(w.admin(), "POST", path + "/publish",
                "{\"version\":%d,\"closeOpenEnded\":%s}".formatted(version(w, path), closeOpenEnded));
    }

    UUID published(World w, String code, String expression) throws Exception {
        UUID f = formula(w, code, "DECIMAL");
        UUID v = draft(w, f, "2027-01-01", expression);
        publish(w, f, v, false).andExpect(status().isOk());
        return f;
    }

    UUID component(World w, String code) throws Exception {
        return id(send(w.admin(), "POST", "/api/v1/payroll/components", """
                {"code":"%s","nameVi":"Khoản %s","type":"EARNING"}""".formatted(code, code))
                .andExpect(status().isCreated()));
    }

    /** Activates a FORMULA version of {@code component} from {@code from}. */
    ResultActions useFormula(World w, UUID component, UUID formula, String from) throws Exception {
        UUID v = id(send(w.admin(), "POST", "/api/v1/payroll/components/" + component + "/versions", """
                {"validFrom":"%s","calcMethod":"FORMULA","formulaId":"%s","payslipGroup":"THU_NHAP",
                 "displayOrder":10}""".formatted(from, formula)).andExpect(status().isCreated()));
        return send(w.admin(), "POST", "/api/v1/payroll/components/" + component + "/versions/" + v + "/activate",
                "{\"version\":0,\"closeOpenEnded\":true}");
    }

    static String json(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    @Test
    void aDraftIsSavedWithItsErrorsAndPublishedOnlyWhenItCompiles() throws Exception {
        World w = world("formula-lifecycle");
        component(w, "BASIC");
        UUID f = formula(w, "CT_LUONG_CONG", "DECIMAL");
        UUID v = draft(w, f, "2027-01-01", "ROUND(BASIC / STD_DAYS() * ATT(\"WORKED_DAYZ\"), 0, \"HALF_UP\") + BONUS_X");
        String path = BASE + "/" + f + "/versions/" + v;
        mvc.perform(get(path).with(as(w.viewer()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.diagnostics", hasSize(2)))
                .andExpect(jsonPath("$.diagnostics[0].code").value("YFL-REF-002"))
                .andExpect(jsonPath("$.diagnostics[0].column").value(32))
                .andExpect(jsonPath("$.diagnostics[0].messageVi").value(matchesPattern(".*WORKED_DAYZ.*")))
                .andExpect(jsonPath("$.dependencies", hasItem("ELEMENT:BONUS_X")));
        publish(w, f, v, false).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("formula-invalid"))
                .andExpect(jsonPath("$.errors", hasSize(2)));

        send(w.admin(), "PUT", path, """
                {"validFrom":"2027-01-01","expression":"ROUND(BASIC / STD_DAYS() * ATT(\\"STD_DAYS\\"), 0, \\"HALF_UP\\")",
                 "version":%d}""".formatted(version(w, path)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.diagnostics", hasSize(0)));
        publish(w, f, v, false).andExpect(status().isOk())
                .andExpect(jsonPath("$.published.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.published.languageVersion").value("1.0"))
                .andExpect(jsonPath("$.published.expressionSha256").value(matchesPattern("[0-9a-f]{64}")))
                .andExpect(jsonPath("$.published.dependencies", contains("ATT:STD_DAYS", "ELEMENT:BASIC")));

        // frozen, through the API and in the database
        send(w.admin(), "PUT", path, """
                {"validFrom":"2027-01-01","expression":"BASIC","version":%d}""".formatted(version(w, path)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("version-not-draft"));
        assertThatThrownBy(() -> ADMIN.update("update pay.formula_version set expression = 'BASIC' where id = ?", v))
                .hasMessageContaining("immutable");

        // a second version over the same dates: refused, or it ends the first one
        UUID v2 = draft(w, f, "2027-07-01", "BASIC");
        publish(w, f, v2, false).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("formula-version-overlap"));
        publish(w, f, v2, true).andExpect(status().isOk())
                .andExpect(jsonPath("$.ended.id").value(v.toString()))
                .andExpect(jsonPath("$.ended.validTo").value("2027-07-01"))
                .andExpect(jsonPath("$.published.versionNo").value(2));

        // the result type is fixed once published; the code never changes
        send(w.admin(), "PUT", BASE + "/" + f, """
                {"name":"x","resultType":"TEXT","version":0}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("formula-type-frozen"));
        send(w.admin(), "PUT", BASE + "/" + f, """
                {"code":"OTHER","name":"x","version":0}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("formula-code-immutable"));
    }

    @Test
    void validateChecksTextAgainstTheTenantsReferences() throws Exception {
        World w = world("formula-validate");
        component(w, "BASIC");
        TestLegalParameters.define(w.tenant(), "pit.meal_cap", new BigDecimal("730000"));
        ADMIN.update("insert into pay.pay_scale (tenant_id, code, name) values (?, 'SCALE_OFFICE', 'Thang VP')",
                w.tenant());
        send(w.admin(), "POST", "/api/v1/payroll/lookup-tables", """
                {"code":"REGION_MIN","nameVi":"Vùng","kind":"KEYED","keyTypes":["INTEGER"]}""")
                .andExpect(status().isCreated());

        validate(w, "MIN(BASIC, PARAM(\"pit.meal_cap\")) + LOOKUP(\"REGION_MIN\", 1)"
                + " + LOOKUP(\"SCALE_OFFICE\", \"G3\", \"S1\") + ATT(\"OT_HOURS.OT-WD\")", "DECIMAL")
                .andExpect(jsonPath("$.ok").value(true)).andExpect(jsonPath("$.type").value("DECIMAL"))
                .andExpect(jsonPath("$.dependencies", contains("ATT:OT_HOURS.OT-WD", "ELEMENT:BASIC",
                        "PARAM:pit.meal_cap", "TABLE:REGION_MIN", "TABLE:SCALE_OFFICE")));
        validate(w, "PARAM(\"pit.not_defined\") + ATT(\"NO_SUCH_CATEGORY\") + LOOKUP(\"REGION_MIN\", \"1\")",
                "DECIMAL")
                .andExpect(jsonPath("$.ok").value(false))
                .andExpect(jsonPath("$.errors[*].code").value(contains("YFL-REF-002", "YFL-REF-002", "YFL-TYP-003")));
        validate(w, "ROUND(BASIC; 0; \"HALF_UP\")", "DECIMAL")
                .andExpect(jsonPath("$.errors[0].code").value("YFL-SYN-004"))
                .andExpect(jsonPath("$.errors[0].line").value(1)).andExpect(jsonPath("$.errors[0].column").value(12));
        validate(w, "BASIC > 0", "DECIMAL").andExpect(jsonPath("$.errors[0].code").value("YFL-TYP-005"));
        validate(w, "BASIC > 0", "BOOLEAN").andExpect(jsonPath("$.ok").value(true));
    }

    ResultActions validate(World w, String expression, String type) throws Exception {
        return send(w.viewer(), "POST", BASE + "/validate", """
                {"expression":%s,"resultType":"%s","asOf":"2027-01-01"}""".formatted(json(expression), type))
                .andExpect(status().isOk());
    }

    @Test
    void circularComponentsAreRefusedWithTheirPath() throws Exception {
        World w = world("formula-cycle");
        UUID a = component(w, "A_COMP");
        UUID b = component(w, "B_COMP");
        UUID self = component(w, "SELF_COMP");
        UUID fa = published(w, "F_A", "B_COMP * 2");
        UUID fb = published(w, "F_B", "A_COMP + 1");
        useFormula(w, a, fa, "2027-01-01").andExpect(status().isOk());
        useFormula(w, b, fb, "2027-01-01").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("formula-cycle"))
                .andExpect(jsonPath("$.path", contains("A_COMP", "B_COMP", "A_COMP")));

        // a component may not use itself
        UUID fs = published(w, "F_SELF", "SELF_COMP + 1");
        useFormula(w, self, fs, "2027-01-01").andExpect(status().isConflict())
                .andExpect(jsonPath("$.path", contains("SELF_COMP", "SELF_COMP")));

        // a cycle created by publishing a new formula version, only from its start date
        UUID fb2 = published(w, "F_B2", "500000");
        useFormula(w, b, fb2, "2027-01-01").andExpect(status().isOk());
        UUID later = draft(w, fb2, "2027-07-01", "A_COMP / 2");
        publish(w, fb2, later, true).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("formula-cycle"))
                .andExpect(jsonPath("$.detail").value(matchesPattern(".*2027-07-01.*")));
    }

    @Test
    void versionsInUseCannotBeRetired() throws Exception {
        World w = world("formula-guards");
        UUID c = component(w, "A_COMP");
        component(w, "BASIC");
        UUID f = published(w, "F_A", "BASIC * 2");
        UUID v = UUID.fromString(JsonPath.read(body(mvc.perform(get(BASE + "/" + f).with(as(w.admin())))),
                "$.versions[0].id"));
        String path = BASE + "/" + f + "/versions/" + v;
        useFormula(w, c, f, "2027-01-01").andExpect(status().isOk());
        send(w.admin(), "POST", path + "/retire", "{\"version\":" + version(w, path) + "}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("formula-in-use"))
                .andExpect(jsonPath("$.components", contains("A_COMP")));

        approvedRunUsing(w, v);
        send(w.admin(), "POST", path + "/retire", "{\"version\":" + version(w, path) + "}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("version-used-by-approved-run"));
        UUID mid = draft(w, f, "2027-01-15", "BASIC * 3");
        publish(w, f, mid, true).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("version-used-by-approved-run"));
        mvc.perform(get(path).with(as(w.viewer()))).andExpect(jsonPath("$.usedBy[0].runNo").value("F-2027-01"));
    }

    @Test
    void aPublishedFormulaBringsItsLookupTablesIntoTheRunSnapshot() throws Exception {
        World w = world("formula-snapshot");
        UUID table = id(send(w.admin(), "POST", "/api/v1/payroll/lookup-tables", """
                {"code":"REGION_MIN","nameVi":"Vùng","kind":"KEYED","keyTypes":["INTEGER"]}""")
                .andExpect(status().isCreated()));
        UUID tv = id(send(w.admin(), "POST", "/api/v1/payroll/lookup-tables/" + table + "/versions", """
                {"validFrom":"2027-01-01","rows":[{"keys":["1"],"value":"4960000"}]}""")
                .andExpect(status().isCreated()));
        send(w.admin(), "POST", "/api/v1/payroll/lookup-tables/" + table + "/versions/" + tv + "/publish",
                "{\"version\":1}").andExpect(status().isOk());
        UUID c = component(w, "LUONG_TOI_THIEU");
        UUID f = published(w, "F_MIN_WAGE", "LOOKUP(\"REGION_MIN\", 1)");
        useFormula(w, c, f, "2027-01-01").andExpect(status().isOk());
        mvc.perform(get("/api/v1/payroll/components/config-snapshot").param("from", "2027-01-01")
                .param("to", "2027-02-01").with(as(w.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payload.formulas[0].code").value("F_MIN_WAGE"))
                .andExpect(jsonPath("$.payload.lookupTables[0].code").value("REGION_MIN"))
                .andExpect(jsonPath("$.payload.lookupTables[0].versions[0].rows[0].value").value("4960000"));
    }

    @Test
    void viewersReadAndTenantsAreIsolated() throws Exception {
        World a = world("formula-tenant-a");
        World b = world("formula-tenant-b");
        UUID f = formula(a, "F_ONE", "DECIMAL");
        send(a.viewer(), "POST", BASE, "{\"code\":\"F_TWO\",\"name\":\"x\"}").andExpect(status().isForbidden());
        mvc.perform(get(BASE).with(as(a.viewer()))).andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
        mvc.perform(get(BASE + "/" + f).with(as(b.admin()))).andExpect(status().isNotFound());
        // tenant A's component is not a reference tenant B's formulas can use
        component(a, "ONLY_IN_A");
        validate(b, "ONLY_IN_A", "DECIMAL").andExpect(jsonPath("$.errors[0].code").value("YFL-REF-002"));
    }

    @Test
    void theCatalogueOffersEverythingAFormulaMayReference() throws Exception {
        World w = world("formula-catalogue");
        component(w, "LUONG_CO_BAN");
        component(w, "PC_AN_TRUA");
        TestLegalParameters.define(w.tenant(), "pit.meal_cap", new BigDecimal("730000"));
        TestLegalParameters.define(w.tenant(), "pit.meal_rule", "CASH");
        TestLegalParameters.define(w.tenant(), "pit.brackets", List.of(1, 2));   // a list: not usable in a formula
        ADMIN.update("insert into pay.pay_scale (tenant_id, code, name) values (?, 'SCALE_OFFICE', 'Thang VP')",
                w.tenant());
        send(w.admin(), "POST", "/api/v1/payroll/lookup-tables", """
                {"code":"PIT_EXAMPLE","nameVi":"Biểu thuế","kind":"BANDS"}""").andExpect(status().isCreated());

        mvc.perform(get(BASE + "/catalogue").param("asOf", "2027-01-01").with(as(w.viewer())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.languageVersion").value("1.0"))
                .andExpect(jsonPath("$.bareCodes").value(true))
                .andExpect(jsonPath("$.functions[?(@.name=='LOOKUP')].signature").value(hasItem(
                        "LOOKUP(\"TABLE\", key1, [key2], [key3])")))
                .andExpect(jsonPath("$.functions[?(@.name=='ROUND')].descriptionVi").isNotEmpty())
                .andExpect(jsonPath("$.components[*].code", contains("LUONG_CO_BAN", "PC_AN_TRUA")))
                .andExpect(jsonPath("$.params[?(@.key=='pit.meal_cap')].type").value(hasItem("DECIMAL")))
                .andExpect(jsonPath("$.params[?(@.key=='pit.meal_rule')].type").value(hasItem("TEXT")))
                .andExpect(jsonPath("$.params[?(@.key=='pit.brackets')]", hasSize(0)))
                .andExpect(jsonPath("$.attendance", hasItem("OT_HOURS.OT-WD")))
                .andExpect(jsonPath("$.employeeAttributes[?(@.code=='hire_date')].type").value(hasItem("DATE")))
                .andExpect(jsonPath("$.ytd", hasItem("UNIFORM_EXEMPT_YTD")))
                .andExpect(jsonPath("$.tables[*].code", contains("PIT_EXAMPLE", "SCALE_OFFICE")))
                .andExpect(jsonPath("$.tables[0].function").value("BRACKET"))
                .andExpect(jsonPath("$.tables[1].source").value("PAY_SCALE"));

        // a prefix narrows every list
        mvc.perform(get(BASE + "/catalogue").param("asOf", "2027-01-01").param("prefix", "pc_")
                .with(as(w.viewer())))
                .andExpect(jsonPath("$.components[*].code", contains("PC_AN_TRUA")))
                .andExpect(jsonPath("$.functions", hasSize(0)))
                .andExpect(jsonPath("$.tables", hasSize(0)));
        mvc.perform(get(BASE + "/catalogue").param("asOf", "2027-01-01").param("prefix", "ro")
                .with(as(w.viewer())))
                .andExpect(jsonPath("$.functions[*].name", contains("ROUND")));
    }

    @Test
    void aComponentShowsWhatItDependsOnAndWhatDependsOnIt() throws Exception {
        World w = world("formula-dependencies");
        UUID basic = component(w, "BASIC");
        UUID hourly = component(w, "HOURLY_RATE");
        UUID ot = component(w, "OT_PAY");
        UUID gross = component(w, "GROSS");
        TestLegalParameters.define(w.tenant(), "ot.weekday_rate", new BigDecimal("1.5"));
        useFormula(w, hourly, published(w, "F_HOURLY", "BASIC / STD_DAYS() / 8"), "2027-01-01")
                .andExpect(status().isOk());
        useFormula(w, ot, published(w, "F_OT", "ROUND(HOURLY_RATE * ATT(\"OT_HOURS.OT-WD\")"
                + " * PARAM(\"ot.weekday_rate\"), 0, \"HALF_UP\")"), "2027-01-01").andExpect(status().isOk());
        useFormula(w, gross, published(w, "F_GROSS", "BASIC + OT_PAY"), "2027-01-01").andExpect(status().isOk());

        mvc.perform(get("/api/v1/payroll/components/" + ot + "/dependencies").param("asOf", "2027-03-01")
                .with(as(w.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.component").value("OT_PAY"))
                .andExpect(jsonPath("$.calcMethod").value("FORMULA"))
                .andExpect(jsonPath("$.formula.formulaCode").value("F_OT"))
                .andExpect(jsonPath("$.formula.versionNo").value(1))
                .andExpect(jsonPath("$.formula.dependencies", contains("ATT:OT_HOURS.OT-WD", "ELEMENT:HOURLY_RATE",
                        "PARAM:ot.weekday_rate")))
                .andExpect(jsonPath("$.dependsOn", contains("HOURLY_RATE")))
                .andExpect(jsonPath("$.dependsOnTransitive", contains("BASIC", "HOURLY_RATE")))
                .andExpect(jsonPath("$.usedBy", contains("GROSS")))
                .andExpect(jsonPath("$.usedByTransitive", contains("GROSS")));
        mvc.perform(get("/api/v1/payroll/components/" + basic + "/dependencies").param("asOf", "2027-03-01")
                .with(as(w.admin())))
                .andExpect(jsonPath("$.formula").doesNotExist())
                .andExpect(jsonPath("$.usedBy", contains("GROSS", "HOURLY_RATE")))
                .andExpect(jsonPath("$.usedByTransitive", contains("GROSS", "HOURLY_RATE", "OT_PAY")));
        // before the formulas apply there is nothing
        mvc.perform(get("/api/v1/payroll/components/" + ot + "/dependencies").param("asOf", "2026-12-31")
                .with(as(w.admin())))
                .andExpect(jsonPath("$.calcMethod").doesNotExist())
                .andExpect(jsonPath("$.dependsOn", hasSize(0)));
    }

    /** An APPROVED run whose config snapshot embeds formula version {@code v} (pay period January 2027). */
    void approvedRunUsing(World w, UUID v) {
        UUID group = Ids.newId();
        ADMIN.update("""
                insert into pay.pay_group (tenant_id, id, code, name, legal_entity_id, pay_day, std_day_value)
                values (?, ?, 'PG_F', 'Nhóm lương', ?, 5, 26)""", w.tenant(), group, Ids.newId());
        UUID period = Ids.newId();
        LocalDate start = LocalDate.of(2027, 1, 1);
        ADMIN.update("""
                insert into pay.pay_period (tenant_id, id, pay_group_id, period_month, period_start, period_end,
                       pay_date, std_day_method, std_day_value)
                values (?, ?, ?, ?, ?, ?, ?, 'FIXED_DAYS', 26)""", w.tenant(), period, group, start, start,
                LocalDate.of(2027, 1, 31), LocalDate.of(2027, 2, 5));
        String payload = "{\"format\":\"pay.component-config/2\",\"formulas\":[{\"versions\":[{\"id\":\"" + v
                + "\"}]}]}";
        UUID snapshot = Ids.newId();
        ADMIN.update("""
                insert into pay.run_config_snapshot (tenant_id, id, config_sha256, legal_pack_id, legal_pack_version,
                       config_version, payload)
                values (?, ?, ?, ?, 1, 'it', cast(? as jsonb))""", w.tenant(), snapshot,
                CanonicalJson.sha256Hex(payload), Ids.newId(), payload);
        ADMIN.update("""
                insert into pay.payroll_run (tenant_id, id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                       period_month, run_type, calc_mode, status, calc_phase, tax_month, config_snapshot_id,
                       legal_pack_id, legal_pack_version, override_version, config_version, code_version,
                       people_watermark, submitted_at, approved_at)
                values (?, ?, 'F-2027-01', ?, ?, ?, ?, 'OFFCYCLE', 'FINAL', 'APPROVED', 'DONE', ?, ?, ?, 1, 0, 'it',
                        'it', now(), now(), now())""",
                w.tenant(), Ids.newId(), group, period, Ids.newId(), start, start, snapshot, Ids.newId());
    }
}
