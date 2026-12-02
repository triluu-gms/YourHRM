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
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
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
 * BR-PAY-004 / US-PAY-011 through the REST API as {@code yhrm_app_pay}: every change is a new version, the history and
 * the catalogue as of a date are readable, the compiled configuration is deterministic and hashed, and versions used by
 * submitted / approved runs cannot be altered. Runs do not exist yet: they are fixture rows inserted as superuser,
 * bound to a {@code pay.run_config_snapshot} holding the payload the API builds.
 */
class ComponentVersioningIT extends IntegrationTest {

    static final String BASE = "/api/v1/payroll/components";

    record World(UUID tenant, TestUser admin, TestUser viewer) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID adminRole = FIX.role(tenant, "PAY_ADMIN", false, PayrollPermissions.COMPONENT_VIEW,
                PayrollPermissions.COMPONENT_UPDATE);
        UUID viewRole = FIX.role(tenant, "PAY_VIEWER", false, PayrollPermissions.COMPONENT_VIEW);
        TestUser admin = FIX.user(tenant, "pay-admin-" + suffix + "@test.local");
        TestUser viewer = FIX.user(tenant, "pay-viewer-" + suffix + "@test.local");
        FIX.assign(admin, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(viewer, viewRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return new World(tenant, admin, viewer);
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
                {"code":"%s","nameVi":"Khoản %s","type":"%s"}""".formatted(code, code, type))
                .andExpect(status().isCreated())), "$.id"));
    }

    static String fixed(String from, String to, String amount) {
        return """
                {"validFrom":"%s",%s"calcMethod":"FIXED","defaultAmount":%s,"payslipGroup":"THU_NHAP",
                 "displayOrder":10}""".formatted(from, to == null ? "" : "\"validTo\":\"" + to + "\",", amount);
    }

    UUID draft(World w, UUID component, String json) throws Exception {
        return UUID.fromString(JsonPath.read(body(postJson(w.admin(), "/" + component + "/versions", json)
                .andExpect(status().isCreated())), "$.id"));
    }

    int version(World w, UUID component, UUID versionId) throws Exception {
        return JsonPath.read(body(getAs(w.admin(), "/" + component + "/versions/" + versionId)), "$.version");
    }

    ResultActions activate(World w, UUID component, UUID versionId, boolean closeOpenEnded) throws Exception {
        return postJson(w.admin(), "/" + component + "/versions/" + versionId + "/activate",
                "{\"version\":%d,\"closeOpenEnded\":%s}".formatted(version(w, component, versionId), closeOpenEnded));
    }

    UUID active(World w, UUID component, String json) throws Exception {
        UUID v = draft(w, component, json);
        activate(w, component, v, false).andExpect(status().isOk());
        return v;
    }

    /** The configuration snapshot of {@code [from, to)} as served: its hash and payload. */
    record Snapshot(String sha, Map<String, Object> payload, int components, int versions) {
    }

    Snapshot snapshot(World w, String from, String to) throws Exception {
        String json = body(getAs(w.viewer(), "/config-snapshot?from=" + from + "&to=" + to)
                .andExpect(status().isOk()));
        return new Snapshot(JsonPath.read(json, "$.configSha256"), JsonPath.read(json, "$.payload"),
                JsonPath.read(json, "$.componentCount"), JsonPath.read(json, "$.versionCount"));
    }

    /**
     * A payroll run of the pay period {@code [first, last]} in {@code status}, bound to a config snapshot row holding
     * {@code s} (inserted with ON CONFLICT on the hash, as run orchestration will).
     */
    UUID run(World w, String runNo, String status, String first, String last, Snapshot s) {
        UUID group = Ids.newId();
        ADMIN.update("""
                insert into pay.pay_group (tenant_id, id, code, name, legal_entity_id, pay_day, std_day_value)
                values (?, ?, ?, 'Nhóm lương', ?, 5, 26)""", w.tenant(), group, "PG_" + runNo.replace('-', '_'),
                Ids.newId());
        UUID period = Ids.newId();
        LocalDate start = LocalDate.parse(first);
        ADMIN.update("""
                insert into pay.pay_period (tenant_id, id, pay_group_id, period_month, period_start, period_end,
                       pay_date, std_day_method, std_day_value)
                values (?, ?, ?, ?, ?, ?, ?, 'FIXED_DAYS', 26)""", w.tenant(), period, group, start.withDayOfMonth(1),
                start, LocalDate.parse(last), LocalDate.parse(last).plusDays(5));
        String payload = CanonicalJson.write(s.payload());
        assertThat(CanonicalJson.sha256Hex(payload)).isEqualTo(s.sha());
        ADMIN.update("""
                insert into pay.run_config_snapshot (tenant_id, config_sha256, legal_pack_id, legal_pack_version,
                       config_version, payload)
                values (?, ?, ?, 1, 'it', cast(? as jsonb))
                on conflict (tenant_id, config_sha256) do nothing""", w.tenant(), s.sha(), Ids.newId(), payload);
        UUID snapshotId = ADMIN.queryForObject("""
                select id from pay.run_config_snapshot where tenant_id = ? and config_sha256 = ?""", UUID.class,
                w.tenant(), s.sha());
        UUID run = Ids.newId();
        boolean submitted = List.of("SUBMITTED", "APPROVED", "PAID", "CLOSED").contains(status);
        boolean approved = List.of("APPROVED", "PAID", "CLOSED").contains(status);
        ADMIN.update("""
                insert into pay.payroll_run (tenant_id, id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                       period_month, run_type, calc_mode, status, calc_phase, tax_month, config_snapshot_id,
                       legal_pack_id, legal_pack_version, override_version, config_version, code_version,
                       people_watermark, submitted_at, approved_at, paid_at)
                values (?, ?, ?, ?, ?, ?, ?, 'OFFCYCLE', 'FINAL', ?, 'DONE', ?, ?, ?, 1, 0, 'it', 'it', now(),
                        case when ? then now() end, case when ? then now() end,
                        case when ? in ('PAID','CLOSED') then now() end)""",
                w.tenant(), run, runNo, group, period, Ids.newId(), start.withDayOfMonth(1), status,
                start.withDayOfMonth(1), snapshotId, Ids.newId(), submitted, approved, status);
        return run;
    }

    @Test
    void everyChangeIsANewVersionAndTheConfigurationIsHashedDeterministically() throws Exception {
        World w = world("pay-versioning");
        UUID basic = component(w, "LUONG_CO_BAN", "EARNING");
        UUID meal = component(w, "PC_AN_TRUA", "ALLOWANCE");
        component(w, "PC_CHUA_DUNG", "ALLOWANCE"); // no version: not in the configuration
        active(w, basic, fixed("2027-01-01", null, "10000000"));
        UUID v1 = active(w, meal, fixed("2027-01-01", null, "730000"));
        String path = "/" + meal + "/versions";

        // the compiled configuration: deterministic, canonical, the period itself not part of it
        Snapshot jan = snapshot(w, "2027-01-01", "2027-02-01");
        assertThat(jan.sha()).matches("^[0-9a-f]{64}$");
        assertThat(jan.components()).isEqualTo(2);
        assertThat(snapshot(w, "2027-01-01", "2027-02-01").sha()).isEqualTo(jan.sha());
        assertThat(snapshot(w, "2027-02-01", "2027-03-01").sha()).isEqualTo(jan.sha());
        assertThat(CanonicalJson.sha256Hex(CanonicalJson.write(jan.payload()))).isEqualTo(jan.sha());
        getAs(w.viewer(), "/config-snapshot?from=2027-01-15").andExpect(status().isOk())
                .andExpect(jsonPath("$.configSha256").value(jan.sha()))
                .andExpect(jsonPath("$.to").value("2027-01-16"))
                .andExpect(jsonPath("$.payload.format").value("pay.component-config/2"))
                .andExpect(jsonPath("$.payload.components", hasSize(2)))
                .andExpect(jsonPath("$.payload.components[0].code").value("LUONG_CO_BAN"))
                .andExpect(jsonPath("$.payload.components[1].versions[0].defaultAmount").value("730000"))
                .andExpect(jsonPath("$.payload.components[1].versions[0].flags.pit.treatment").value("TAXABLE"));
        getAs(w.viewer(), "/config-snapshot?from=2026-01-01").andExpect(jsonPath("$.componentCount").value(0));
        getAs(w.viewer(), "/config-snapshot?from=2027-02-01&to=2027-01-01")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-period"));

        // supersede: a DRAFT copy of the version in force from the change date
        postJson(w.admin(), path + "/" + v1 + "/supersede", "{\"validFrom\":\"2027-01-01\"}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-supersede-date"));
        postJson(w.admin(), path + "/" + v1 + "/supersede", "{}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("date-required"));
        UUID v2 = UUID.fromString(JsonPath.read(body(postJson(w.admin(), path + "/" + v1 + "/supersede",
                "{\"validFrom\":\"2027-03-01\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.validFrom").value("2027-03-01"))
                .andExpect(jsonPath("$.validTo").doesNotExist())
                .andExpect(jsonPath("$.defaultAmount").value(730000))
                .andExpect(jsonPath("$.payslipGroup").value("THU_NHAP"))), "$.id"));
        postJson(w.admin(), path + "/" + v2 + "/supersede", "{\"validFrom\":\"2027-04-01\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("version-not-active"));
        putJson(w.admin(), path + "/" + v2, fixed("2027-03-01", null, "900000").replace("}", ",\"version\":0}"))
                .andExpect(status().isOk());
        // the history shows which version the draft would end
        getAs(w.viewer(), path + "/history").andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[1].version.id").value(v2.toString()))
                .andExpect(jsonPath("$[1].endsOnActivation").value(v1.toString()))
                .andExpect(jsonPath("$[0].inUse").value(false))
                .andExpect(jsonPath("$[0].createdBy").value(w.admin().userId().toString()));
        activate(w, meal, v2, true).andExpect(status().isOk())
                .andExpect(jsonPath("$.ended.id").value(v1.toString()))
                .andExpect(jsonPath("$.ended.validTo").value("2027-03-01"));

        // history: the timeline neighbours
        getAs(w.viewer(), path + "/history").andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].version.id").value(v1.toString()))
                .andExpect(jsonPath("$[0].successorId").value(v2.toString()))
                .andExpect(jsonPath("$[0].predecessorId").doesNotExist())
                .andExpect(jsonPath("$[1].predecessorId").value(v1.toString()))
                .andExpect(jsonPath("$[1].usedBy", hasSize(0)));

        // the catalogue as of a date
        getAs(w.viewer(), "/as-of?date=2027-02-28").andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(3)))
                .andExpect(jsonPath("$[0].component.code").value("LUONG_CO_BAN"))
                .andExpect(jsonPath("$[1].version.id").value(v1.toString()))
                .andExpect(jsonPath("$[2].component.code").value("PC_CHUA_DUNG"))
                .andExpect(jsonPath("$[2].version").doesNotExist());
        getAs(w.viewer(), "/as-of?date=2027-03-01").andExpect(jsonPath("$[1].version.id").value(v2.toString()))
                .andExpect(jsonPath("$[1].version.defaultAmount").value(900000));

        // the configuration follows: v1 now ends on 1 March (its dates are part of it), March has the new amount
        Snapshot janAfter = snapshot(w, "2027-01-01", "2027-02-01");
        assertThat(janAfter.sha()).isNotEqualTo(jan.sha());
        Snapshot mar = snapshot(w, "2027-03-01", "2027-04-01");
        assertThat(mar.sha()).isNotEqualTo(janAfter.sha());
        Snapshot feb15ToMar15 = snapshot(w, "2027-02-15", "2027-03-15");
        assertThat(feb15ToMar15.versions()).isEqualTo(3); // basic + both meal versions (mid-period change)
    }

    @Test
    void versionsUsedBySubmittedOrApprovedRunsCannotBeAltered() throws Exception {
        World w = world("pay-guard");
        UUID meal = component(w, "PC_AN_TRUA", "ALLOWANCE");
        UUID phone = component(w, "PC_DIEN_THOAI", "ALLOWANCE");
        UUID v1 = active(w, meal, fixed("2027-01-01", null, "730000"));
        UUID p1 = active(w, phone, fixed("2027-01-01", null, "300000"));
        String path = "/" + meal + "/versions";

        // January is approved with this configuration; a CALCULATED (not yet submitted) run does not protect
        Snapshot jan = snapshot(w, "2027-01-01", "2027-02-01");
        run(w, "PR-2027-01", "APPROVED", "2027-01-01", "2027-01-31", jan);
        run(w, "PR-2027-02", "CALCULATED", "2027-02-01", "2027-02-28", jan);
        assertThat(ADMIN.queryForObject("select count(*) from pay.run_config_snapshot where tenant_id = ?",
                Integer.class, w.tenant())).isEqualTo(1); // dedup by config_sha256

        getAs(w.viewer(), path + "/history").andExpect(jsonPath("$[0].inUse").value(true))
                .andExpect(jsonPath("$[0].usedBy", hasSize(1)))
                .andExpect(jsonPath("$[0].usedBy[0].runNo").value("PR-2027-01"))
                .andExpect(jsonPath("$[0].usedBy[0].status").value("APPROVED"))
                .andExpect(jsonPath("$[0].usedBy[0].periodFrom").value("2027-01-01"))
                .andExpect(jsonPath("$[0].usedBy[0].periodTo").value("2027-02-01"));

        // retiring it is refused, naming the run
        postJson(w.admin(), path + "/" + v1 + "/retire", "{\"version\":%d}".formatted(version(w, meal, v1)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("version-used-by-approved-run"))
                .andExpect(jsonPath("$.runs", hasSize(1)))
                .andExpect(jsonPath("$.runs[0].runNo").value("PR-2027-01"));
        // ending it inside January is refused (activation of a successor, supersede)
        UUID mid = draft(w, meal, fixed("2027-01-15", null, "800000"));
        activate(w, meal, mid, true).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("version-used-by-approved-run"));
        postJson(w.admin(), path + "/" + v1 + "/supersede", "{\"validFrom\":\"2027-01-20\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("version-used-by-approved-run"));
        mvc.perform(delete(BASE + path + "/" + mid).param("version", "0").with(as(w.admin())))
                .andExpect(status().isNoContent());
        // ... while a change from February on (after the approved period) is a new version as usual
        UUID feb = UUID.fromString(JsonPath.read(body(postJson(w.admin(), path + "/" + v1 + "/supersede",
                "{\"validFrom\":\"2027-02-01\"}").andExpect(status().isCreated())), "$.id"));
        activate(w, meal, feb, true).andExpect(status().isOk())
                .andExpect(jsonPath("$.ended.validTo").value("2027-02-01"));
        // the approved run's configuration is untouched: its snapshot still holds v1 as it was
        assertThat(ADMIN.queryForObject("""
                select s.payload #>> '{components,0,versions,0,id}' from pay.payroll_run r
                  join pay.run_config_snapshot s on s.tenant_id = r.tenant_id and s.id = r.config_snapshot_id
                 where r.tenant_id = ? and r.run_no = 'PR-2027-01'""", String.class, w.tenant()))
                .isEqualTo(v1.toString());

        // the type of a component an approved run used cannot change; names can
        int cv = JsonPath.read(body(getAs(w.admin(), "/" + meal)), "$.version");
        putJson(w.admin(), "/" + meal, """
                {"nameVi":"Thu nhập ăn trưa","type":"EARNING","version":%d}""".formatted(cv))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("component-used-by-approved-run"));
        putJson(w.admin(), "/" + meal, """
                {"nameVi":"Phụ cấp ăn giữa ca","type":"ALLOWANCE","version":%d}""".formatted(cv))
                .andExpect(status().isOk());

        // SUBMITTED protects too (D2: results freeze at SUBMITTED); a CANCELLED-free other tenant is unaffected
        Snapshot mar = snapshot(w, "2027-03-01", "2027-04-01");
        UUID submitted = run(w, "PR-2027-03", "SUBMITTED", "2027-03-01", "2027-03-31", mar);
        postJson(w.admin(), "/" + phone + "/versions/" + p1 + "/retire",
                "{\"version\":%d}".formatted(version(w, phone, p1)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.runs", hasSize(2)));
        // once withdrawn to CALCULATED (or rejected) the run no longer protects: it will be recalculated
        ADMIN.update("update pay.payroll_run set status = 'CALCULATED' where tenant_id = ? and id = ?", w.tenant(),
                submitted);
        postJson(w.admin(), "/" + phone + "/versions/" + p1 + "/retire",
                "{\"version\":%d}".formatted(version(w, phone, p1)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.runs", hasSize(1)))
                .andExpect(jsonPath("$.runs[0].runNo").value("PR-2027-01"));

        // a version no protected run used can be retired
        UUID other = component(w, "PC_XANG_XE", "ALLOWANCE");
        UUID x1 = active(w, other, fixed("2027-06-01", null, "500000"));
        postJson(w.admin(), "/" + other + "/versions/" + x1 + "/retire",
                "{\"version\":%d}".formatted(version(w, other, x1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("RETIRED"));

        // usage is per tenant: another tenant's approved runs never block this one
        World t2 = world("pay-guard-other");
        UUID meal2 = component(t2, "PC_AN_TRUA", "ALLOWANCE");
        UUID m2 = active(t2, meal2, fixed("2027-01-01", null, "730000"));
        postJson(t2.admin(), "/" + meal2 + "/versions/" + m2 + "/retire",
                "{\"version\":%d}".formatted(version(t2, meal2, m2)))
                .andExpect(status().isOk());
    }
}
