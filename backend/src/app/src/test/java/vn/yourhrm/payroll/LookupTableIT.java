package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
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

/**
 * US-PAY-004 through the REST API as {@code yhrm_app_pay}: lookup tables, their effective-dated versions
 * (DRAFT -> PUBLISHED -> RETIRED), frozen rows, the pay-scale namespace (P6-03), the approved-run guard and the run
 * config snapshot ({@code pay.component-config/2}).
 */
class LookupTableIT extends IntegrationTest {

    static final String BASE = "/api/v1/payroll/lookup-tables";

    record World(UUID tenant, TestUser admin, TestUser viewer) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID adminRole = FIX.role(tenant, "PAY_FORMULA_ADMIN", false, PayrollPermissions.FORMULA_VIEW,
                PayrollPermissions.FORMULA_UPDATE, PayrollPermissions.COMPONENT_VIEW,
                PayrollPermissions.COMPONENT_UPDATE);
        UUID viewRole = FIX.role(tenant, "PAY_FORMULA_VIEWER", false, PayrollPermissions.FORMULA_VIEW);
        TestUser admin = FIX.user(tenant, "lookup-admin-" + suffix + "@test.local");
        TestUser viewer = FIX.user(tenant, "lookup-viewer-" + suffix + "@test.local");
        FIX.assign(admin, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(viewer, viewRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return new World(tenant, admin, viewer);
    }

    ResultActions send(TestUser user, String method, String path, String json) throws Exception {
        var builder = switch (method) {
            case "POST" -> post(BASE + path);
            case "PUT" -> put(BASE + path);
            default -> throw new IllegalArgumentException(method);
        };
        return mvc.perform(builder.with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions read(TestUser user, String path) throws Exception {
        return mvc.perform(get(BASE + path).with(as(user)));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    UUID table(World w, String json) throws Exception {
        return UUID.fromString(JsonPath.read(body(send(w.admin(), "POST", "", json)
                .andExpect(status().isCreated())), "$.id"));
    }

    UUID region(World w) throws Exception {
        return table(w, """
                {"code":"REGION_MIN","nameVi":"Lương tối thiểu vùng (ví dụ)","kind":"KEYED","keyTypes":["INTEGER"],
                 "valueType":"DECIMAL"}""");
    }

    UUID draft(World w, UUID table, String json) throws Exception {
        return UUID.fromString(JsonPath.read(body(send(w.admin(), "POST", "/" + table + "/versions", json)
                .andExpect(status().isCreated())), "$.id"));
    }

    int version(World w, UUID table, UUID v) throws Exception {
        return JsonPath.read(body(read(w.admin(), "/" + table + "/versions/" + v)), "$.version");
    }

    ResultActions publish(World w, UUID table, UUID v, boolean closeOpenEnded) throws Exception {
        return send(w.admin(), "POST", "/" + table + "/versions/" + v + "/publish",
                "{\"version\":%d,\"closeOpenEnded\":%s}".formatted(version(w, table, v), closeOpenEnded));
    }

    static final String REGION_ROWS = """
            "rows":[{"keys":["1"],"value":"4960000"},{"keys":["2"],"value":"4410000"},
                    {"keys":["3"],"value":"3860000"},{"keys":["4"],"value":"3450000"}]""";

    @Test
    void aKeyedTableIsVersionedPublishedAndFrozen() throws Exception {
        World w = world("lookup-lifecycle");
        UUID t = region(w);
        read(w.viewer(), "/" + t).andExpect(status().isOk())
                .andExpect(jsonPath("$.table.code").value("REGION_MIN"))
                .andExpect(jsonPath("$.table.referenceKind").value("TABLE"))
                .andExpect(jsonPath("$.versions", hasSize(0)));

        UUID v1 = draft(w, t, "{\"validFrom\":\"2027-01-01\"," + REGION_ROWS + "}");
        read(w.admin(), "/" + t + "/versions/" + v1).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.versionNo").value(1))
                .andExpect(jsonPath("$.rowCount").value(4))
                .andExpect(jsonPath("$.rows[1].keys[0]").value("2"));

        // a DRAFT can change; numbers may also be sent as JSON numbers
        send(w.admin(), "PUT", "/" + t + "/versions/" + v1, """
                {"validFrom":"2027-01-01","rows":[{"keys":[1],"value":4960000},{"keys":["2.0"],"value":"4410000"}],
                 "version":%d}""".formatted(version(w, t, v1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rowCount").value(2))
                .andExpect(jsonPath("$.rows[1].keys[0]").value("2"));

        publish(w, t, v1, false).andExpect(status().isOk())
                .andExpect(jsonPath("$.published.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.published.rowsSha256").value(org.hamcrest.Matchers.matchesPattern(
                        "[0-9a-f]{64}")))
                .andExpect(jsonPath("$.ended").doesNotExist());

        // published: no more changes, neither through the API nor in the database
        send(w.admin(), "PUT", "/" + t + "/versions/" + v1, "{\"validFrom\":\"2027-01-01\"," + REGION_ROWS
                + ",\"version\":" + version(w, t, v1) + "}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("version-not-draft"));
        assertThatThrownBy(() -> ADMIN.update("update pay.lookup_row set value_num = 1 where table_version_id = ?",
                v1)).hasMessageContaining("never updated");
        assertThatThrownBy(() -> ADMIN.update("delete from pay.lookup_row where table_version_id = ?", v1))
                .hasMessageContaining("immutable");
        assertThatThrownBy(() -> ADMIN.update("""
                insert into pay.lookup_row (tenant_id, table_version_id, row_no, key1, value_num)
                values (?, ?, 99, '9', 1)""", w.tenant(), v1)).hasMessageContaining("immutable");
        assertThatThrownBy(() -> ADMIN.update("update pay.lookup_table_version set valid_from = '2026-01-01'"
                + " where id = ?", v1)).hasMessageContaining("immutable");

        // a new version overlapping the open-ended one: refused, or the old one is ended
        UUID v2 = draft(w, t, "{\"validFrom\":\"2027-07-01\",\"copyFromVersionId\":\"" + v1 + "\"}");
        read(w.admin(), "/" + t + "/versions/" + v2).andExpect(jsonPath("$.rowCount").value(2))
                .andExpect(jsonPath("$.versionNo").value(2));
        publish(w, t, v2, false).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("lookup-version-overlap"));
        publish(w, t, v2, true).andExpect(status().isOk())
                .andExpect(jsonPath("$.ended.id").value(v1.toString()))
                .andExpect(jsonPath("$.ended.validTo").value("2027-07-01"));

        read(w.viewer(), "/" + t + "/in-force?date=2027-03-15").andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(v1.toString())).andExpect(jsonPath("$.rows", hasSize(2)));
        read(w.viewer(), "/" + t + "/in-force?date=2027-08-01").andExpect(jsonPath("$.id").value(v2.toString()));
        read(w.viewer(), "/" + t + "/in-force?date=2026-12-31").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("no-version-in-force"));

        // a DRAFT can be deleted, a published version cannot
        UUID v3 = draft(w, t, "{\"validFrom\":\"2028-01-01\"}");
        mvc.perform(delete(BASE + "/" + t + "/versions/" + v3).param("version", "0").with(as(w.admin())))
                .andExpect(status().isNoContent());
        mvc.perform(delete(BASE + "/" + t + "/versions/" + v2).param("version",
                Integer.toString(version(w, t, v2))).with(as(w.admin())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("version-not-draft"));

        // kind and types are frozen once a version has rows; the code never changes
        send(w.admin(), "PUT", "/" + t, """
                {"nameVi":"Vùng","kind":"KEYED","keyTypes":["TEXT"],"version":0}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("table-definition-frozen"));
        send(w.admin(), "PUT", "/" + t, """
                {"code":"OTHER","nameVi":"Vùng","version":0}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("table-code-immutable"));
        send(w.admin(), "PUT", "/" + t, """
                {"nameVi":"Lương tối thiểu vùng","nameEn":"Regional minimum wage","version":0}""")
                .andExpect(status().isOk()).andExpect(jsonPath("$.nameEn").value("Regional minimum wage"))
                .andExpect(jsonPath("$.keyTypes[0]").value("INTEGER"));
    }

    @Test
    void rowsAreValidatedWithTheirRowNumbers() throws Exception {
        World w = world("lookup-rows");
        UUID t = region(w);
        send(w.admin(), "POST", "/" + t + "/versions", """
                {"validFrom":"2027-01-01","rows":[{"keys":["1"],"value":"1"},{"keys":["1.0"],"value":"2"},
                                                  {"keys":["1.5"],"value":"3"},{"keys":["2"],"value":"abc"}]}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-rows"))
                .andExpect(jsonPath("$.problems[*].row").value(org.hamcrest.Matchers.contains(2, 3, 4)));

        UUID bands = table(w, """
                {"code":"PIT_EXAMPLE","nameVi":"Biểu thuế (ví dụ)","kind":"BANDS"}""");
        send(w.admin(), "POST", "/" + bands + "/versions", """
                {"validFrom":"2027-01-01","rows":[{"from":0,"to":10000000,"rate":0.05},
                                                  {"from":10000001,"rate":0.10}]}""")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-bands"));
        UUID ok = draft(w, bands, """
                {"validFrom":"2027-01-01","rows":[{"from":10000000,"rate":0.10},
                                                  {"from":0,"to":10000000,"rate":0.05}]}""");
        read(w.admin(), "/" + bands + "/versions/" + ok).andExpect(jsonPath("$.rows[0].from").value(0))
                .andExpect(jsonPath("$.rows[1].from").value(10000000));
        publish(w, bands, ok, false).andExpect(status().isOk());

        // an empty DRAFT cannot be published
        UUID empty = draft(w, t, "{\"validFrom\":\"2027-01-01\"}");
        publish(w, t, empty, false).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("rows-required"));
    }

    @Test
    void codesAreSharedWithPayScalesAndUnique() throws Exception {
        World w = world("lookup-codes");
        ADMIN.update("insert into pay.pay_scale (tenant_id, code, name) values (?, 'SCALE_OFFICE', 'Thang VP')",
                w.tenant());
        send(w.admin(), "POST", "", """
                {"code":"SCALE_OFFICE","nameVi":"Trùng","kind":"KEYED","keyTypes":["TEXT"]}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("table-code-taken"));
        region(w);
        send(w.admin(), "POST", "", """
                {"code":"region_min","nameVi":"Trùng","kind":"KEYED","keyTypes":["TEXT"]}""")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("table-code-taken"));
    }

    @Test
    void viewersReadAndTenantsAreIsolated() throws Exception {
        World a = world("lookup-tenant-a");
        World b = world("lookup-tenant-b");
        UUID t = region(a);
        send(a.viewer(), "POST", "", """
                {"code":"X_TABLE","nameVi":"x","kind":"KEYED","keyTypes":["TEXT"]}""")
                .andExpect(status().isForbidden());
        read(a.viewer(), "").andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(1)));
        read(b.admin(), "").andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        read(b.admin(), "/" + t).andExpect(status().isNotFound());
        // the same code in another tenant is fine
        region(b);
    }

    @Test
    void versionsUsedByAnApprovedRunCannotBeRetiredOrEnded() throws Exception {
        World w = world("lookup-guard");
        UUID t = region(w);
        UUID v1 = draft(w, t, "{\"validFrom\":\"2027-01-01\"," + REGION_ROWS + "}");
        publish(w, t, v1, false).andExpect(status().isOk());
        approvedRunUsing(w, v1, "2027-01-01", "2027-01-31");

        send(w.admin(), "POST", "/" + t + "/versions/" + v1 + "/retire",
                "{\"version\":" + version(w, t, v1) + "}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("version-used-by-approved-run"))
                .andExpect(jsonPath("$.runs[0].runNo").value("LT-2027-01"));
        read(w.viewer(), "/" + t).andExpect(jsonPath("$.versions[0].usedBy[0].runNo").value("LT-2027-01"));

        // ending it inside the used period is refused, after it is allowed
        UUID mid = draft(w, t, "{\"validFrom\":\"2027-01-15\"," + REGION_ROWS + "}");
        publish(w, t, mid, true).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("version-used-by-approved-run"));
        UUID feb = draft(w, t, "{\"validFrom\":\"2027-02-01\"," + REGION_ROWS + "}");
        publish(w, t, feb, true).andExpect(status().isOk())
                .andExpect(jsonPath("$.ended.validTo").value("2027-02-01"));
    }

    @Test
    void theRunSnapshotEmbedsTheTablesItsFormulasReference() throws Exception {
        World w = world("lookup-snapshot");
        UUID t = region(w);
        UUID v1 = draft(w, t, "{\"validFrom\":\"2027-01-01\"," + REGION_ROWS + "}");
        publish(w, t, v1, false).andExpect(status().isOk());
        table(w, """
                {"code":"UNUSED_TABLE","nameVi":"Không dùng","kind":"KEYED","keyTypes":["TEXT"]}""");

        // a published formula that references the table (formula CRUD is the next slice: fixture rows)
        UUID formula = Ids.newId();
        ADMIN.update("insert into pay.formula (tenant_id, id, code, name) values (?, ?, 'F_MIN_WAGE', 'Lương tối thiểu')",
                w.tenant(), formula);
        ADMIN.update("""
                insert into pay.formula_version (tenant_id, formula_id, version_no, expression, expression_sha256,
                       language_version, dependencies, valid_from, status, published_at)
                values (?, ?, 1, 'LOOKUP("REGION_MIN", 1)', repeat('0', 64), '1.0', '{TABLE:REGION_MIN}',
                        '2027-01-01', 'PUBLISHED', now())""", w.tenant(), formula);
        String component = body(mvc.perform(post("/api/v1/payroll/components").with(as(w.admin()))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"LUONG_TOI_THIEU\",\"nameVi\":\"Lương tối thiểu\",\"type\":\"INFORMATION\"}"))
                .andExpect(status().isCreated()));
        UUID componentId = UUID.fromString(JsonPath.read(component, "$.id"));
        String versionJson = body(mvc.perform(post("/api/v1/payroll/components/" + componentId + "/versions")
                .with(as(w.admin())).contentType(MediaType.APPLICATION_JSON).content("""
                        {"validFrom":"2027-01-01","calcMethod":"FORMULA","formulaId":"%s","payslipGroup":"THONG_TIN",
                         "displayOrder":10}""".formatted(formula))).andExpect(status().isCreated()));
        UUID cv = UUID.fromString(JsonPath.read(versionJson, "$.id"));
        mvc.perform(post("/api/v1/payroll/components/" + componentId + "/versions/" + cv + "/activate")
                .with(as(w.admin())).contentType(MediaType.APPLICATION_JSON).content("{\"version\":0}"))
                .andExpect(status().isOk());

        String snap = body(mvc.perform(get("/api/v1/payroll/components/config-snapshot")
                .param("from", "2027-01-01").param("to", "2027-02-01").with(as(w.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.payload.format").value("pay.component-config/2"))
                .andExpect(jsonPath("$.payload.lookupTables", hasSize(1)))
                .andExpect(jsonPath("$.payload.lookupTables[0].code").value("REGION_MIN"))
                .andExpect(jsonPath("$.payload.lookupTables[0].versions[0].id").value(v1.toString()))
                .andExpect(jsonPath("$.payload.lookupTables[0].versions[0].rows", hasSize(4)))
                .andExpect(jsonPath("$.payload.lookupTables[0].versions[0].rows[1].value").value("4410000")));
        String rowsSha = JsonPath.read(snap, "$.payload.lookupTables[0].versions[0].rowsSha256");
        read(w.viewer(), "/" + t + "/versions/" + v1).andExpect(jsonPath("$.rowsSha256").value(rowsSha));
    }

    /** A protected run of the period {@code [first, last]} whose config snapshot embeds lookup version {@code v}. */
    void approvedRunUsing(World w, UUID v, String first, String last) {
        UUID group = Ids.newId();
        ADMIN.update("""
                insert into pay.pay_group (tenant_id, id, code, name, legal_entity_id, pay_day, std_day_value)
                values (?, ?, 'PG_LT', 'Nhóm lương', ?, 5, 26)""", w.tenant(), group, Ids.newId());
        UUID period = Ids.newId();
        LocalDate start = LocalDate.parse(first);
        ADMIN.update("""
                insert into pay.pay_period (tenant_id, id, pay_group_id, period_month, period_start, period_end,
                       pay_date, std_day_method, std_day_value)
                values (?, ?, ?, ?, ?, ?, ?, 'FIXED_DAYS', 26)""", w.tenant(), period, group, start.withDayOfMonth(1),
                start, LocalDate.parse(last), LocalDate.parse(last).plusDays(5));
        String payload = "{\"format\":\"pay.component-config/2\",\"lookupTables\":[{\"versions\":[{\"id\":\"" + v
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
                values (?, ?, 'LT-2027-01', ?, ?, ?, ?, 'OFFCYCLE', 'FINAL', 'APPROVED', 'DONE', ?, ?, ?, 1, 0, 'it',
                        'it', now(), now(), now())""",
                w.tenant(), Ids.newId(), group, period, Ids.newId(), start.withDayOfMonth(1), start.withDayOfMonth(1),
                snapshot, Ids.newId());
    }
}
