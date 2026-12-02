package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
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
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * US-PAY-014/015/016 through the REST API as {@code yhrm_app_pay}: pay scales (AMOUNT and COEFFICIENT of an LPS base)
 * with effective-dated steps, grade bands per Core grade, the read API (allowance components, step amount, band), the
 * {@code pay.CompensationCatalogueChanged} events, and salary structures with lines and their resolution by priority.
 */
class CompensationIT extends IntegrationTest {

    static final String BASE = "/api/v1/payroll";

    record World(UUID tenant, UUID le, UUID grade, TestUser admin, TestUser viewer) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID gs = Ids.newId();
        ADMIN.update("insert into core.grade_structure (tenant_id, id, code, name) values (?, ?, 'GS', 'Ngạch')",
                tenant, gs);
        UUID grade = Ids.newId();
        ADMIN.update("""
                insert into core.grade (tenant_id, id, grade_structure_id, code, name, rank_order)
                values (?, ?, ?, 'G3', 'Chuyên viên', 3)""", tenant, grade, gs);
        UUID adminRole = FIX.role(tenant, "PAY_COMP_ADMIN", false, PayrollPermissions.COMPENSATION_VIEW,
                PayrollPermissions.COMPENSATION_UPDATE, PayrollPermissions.COMPONENT_VIEW,
                PayrollPermissions.COMPONENT_UPDATE);
        UUID viewRole = FIX.role(tenant, "PAY_COMP_VIEWER", false, PayrollPermissions.COMPENSATION_VIEW);
        TestUser admin = FIX.user(tenant, "comp-admin-" + suffix + "@test.local");
        TestUser viewer = FIX.user(tenant, "comp-viewer-" + suffix + "@test.local");
        FIX.assign(admin, adminRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(viewer, viewRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return new World(tenant, le, grade, admin, viewer);
    }

    ResultActions send(TestUser user, String method, String path, String json) throws Exception {
        var b = "PUT".equals(method) ? put(BASE + path) : post(BASE + path);
        return mvc.perform(b.with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    ResultActions read(TestUser user, String path) throws Exception {
        return mvc.perform(get(BASE + path).with(as(user)));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(body(r), "$.id"));
    }

    long events(UUID tenant, String kind) {
        return ADMIN.queryForObject("""
                select count(*) from pay.outbox_event where tenant_id = ?
                   and event_type = 'pay.CompensationCatalogueChanged' and payload ->> 'kind' = ?""", Long.class,
                tenant, kind);
    }

    @Test
    void payScalesStepsAndBands() throws Exception {
        World w = world("pay-comp-scales");
        UUID amount = id(send(w.admin(), "POST", "/pay-scales", """
                {"code":"TBL_VP","name":"Thang lương văn phòng","scaleType":"AMOUNT"}""")
                .andExpect(status().isCreated()));
        send(w.admin(), "POST", "/pay-scales/" + amount + "/steps", """
                {"gradeId":"%s","stepCode":"B1","stepNo":1,"amount":9000000,"monthsToNextStep":24,
                 "validFrom":"2027-01-01"}""".formatted(w.grade())).andExpect(status().isCreated());
        // a new value from July, ending the one in force
        send(w.admin(), "POST", "/pay-scales/" + amount + "/steps", """
                {"gradeId":"%s","stepCode":"B1","stepNo":1,"amount":9500000,"validFrom":"2027-07-01"}"""
                .formatted(w.grade())).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("pay-scale-step-overlap"));
        send(w.admin(), "POST", "/pay-scales/" + amount + "/steps", """
                {"gradeId":"%s","stepCode":"B1","stepNo":1,"amount":9500000,"validFrom":"2027-07-01",
                 "closePrevious":true}""".formatted(w.grade())).andExpect(status().isCreated());
        read(w.viewer(), "/pay-scales/" + amount + "/steps").andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].validTo").value("2027-07-01"));
        read(w.viewer(), "/compensation-catalogue/pay-scale-step?payScaleCode=TBL_VP&stepCode=B1&gradeId="
                + w.grade() + "&asOf=2027-03-01").andExpect(jsonPath("$.amount").value(9000000));
        read(w.viewer(), "/compensation-catalogue/pay-scale-step?payScaleCode=TBL_VP&stepCode=B1&gradeId="
                + w.grade() + "&asOf=2027-08-01").andExpect(jsonPath("$.amount").value(9500000));

        // a coefficient scale on an LPS base (the reference level), never a constant
        TestLegalParameters.defineFrom(w.tenant(), "salary.reference_level", LocalDate.of(2026, 1, 1), 2340000);
        UUID coef = id(send(w.admin(), "POST", "/pay-scales", """
                {"code":"TBL_HS","name":"Thang hệ số","scaleType":"COEFFICIENT",
                 "baseParamKey":"salary.reference_level"}""").andExpect(status().isCreated()));
        send(w.admin(), "POST", "/pay-scales/" + coef + "/steps", """
                {"stepCode":"B2","stepNo":2,"coefficient":2.67,"validFrom":"2027-01-01"}""")
                .andExpect(status().isCreated());
        read(w.viewer(), "/compensation-catalogue/pay-scale-step?payScaleCode=TBL_HS&stepCode=B2&asOf=2027-03-01")
                .andExpect(jsonPath("$.amount").value(6247800.0))
                .andExpect(jsonPath("$.baseSource").value("PARAM:salary.reference_level"));

        // pay scale codes share the lookup-table namespace; a step needs an existing Core grade
        send(w.admin(), "POST", "/pay-scales", """
                {"code":"TBL_VP","name":"x"}""").andExpect(status().isConflict());
        send(w.admin(), "POST", "/pay-scales/" + amount + "/steps", """
                {"gradeId":"%s","stepCode":"B9","stepNo":9,"amount":1,"validFrom":"2027-01-01"}"""
                .formatted(UUID.randomUUID())).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("unknown-grade"));

        // grade bands: tenant-wide, overridden by the legal entity's own
        send(w.admin(), "POST", "/grade-bands", """
                {"gradeId":"%s","min":8000000,"mid":10000000,"max":12000000,"validFrom":"2027-01-01"}"""
                .formatted(w.grade())).andExpect(status().isCreated());
        send(w.admin(), "POST", "/grade-bands", """
                {"gradeId":"%s","legalEntityId":"%s","min":9000000,"max":13000000,"validFrom":"2027-01-01"}"""
                .formatted(w.grade(), w.le())).andExpect(status().isCreated());
        read(w.viewer(), "/compensation-catalogue/band?gradeId=" + w.grade() + "&asOf=2027-03-01")
                .andExpect(jsonPath("$.min").value(8000000));
        read(w.viewer(), "/compensation-catalogue/band?gradeId=" + w.grade() + "&legalEntityId=" + w.le()
                + "&asOf=2027-03-01").andExpect(jsonPath("$.min").value(9000000));
        // a scale step gives the band itself
        read(w.viewer(), "/compensation-catalogue/band?payScaleCode=TBL_VP&stepCode=B1&gradeId=" + w.grade()
                + "&asOf=2027-03-01").andExpect(jsonPath("$.min").value(9000000))
                .andExpect(jsonPath("$.max").value(9000000));
        send(w.admin(), "POST", "/grade-bands", """
                {"gradeId":"%s","min":8000000,"max":12000000,"validFrom":"2027-06-01"}""".formatted(w.grade()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("grade-band-overlap"));

        assertThat(events(w.tenant(), "PAY_SCALE")).isEqualTo(2);
        assertThat(events(w.tenant(), "PAY_SCALE_STEP")).isEqualTo(3);
        assertThat(events(w.tenant(), "GRADE_BAND")).isEqualTo(2);
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.outbox_event where tenant_id = ? and payload::text like '%9000000%'""",
                Integer.class, w.tenant())).isZero();
        send(w.viewer(), "POST", "/pay-scales", "{\"code\":\"X1\",\"name\":\"x\"}").andExpect(status().isForbidden());
    }

    @Test
    void allowanceComponentsAndStructuresResolveByPriority() throws Exception {
        World w = world("pay-comp-structures");
        // the PIT presets create contract allowances with versions from 2027-01-01
        mvc.perform(post(BASE + "/components/pit-exempt-presets").with(as(w.admin()))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"validFrom":"2027-01-01","companyCaps":{"ALW_PHONE":1000000}}"""))
                .andExpect(status().isOk());
        String allowances = body(read(w.viewer(), "/compensation-catalogue/allowance-components?asOf=2027-03-01")
                .andExpect(status().isOk()));
        List<String> codes = JsonPath.read(allowances, "$[*].code");
        assertThat(codes).contains("ALW_LUNCH", "ALW_PHONE").doesNotContain("ALW_FUEL");
        read(w.viewer(), "/compensation-catalogue/allowance-components?asOf=2026-12-31")
                .andExpect(jsonPath("$", hasSize(0)));
        assertThat(events(w.tenant(), "COMPONENT")).isPositive();

        List<String> ids = JsonPath.read(allowances, "$[?(@.code in ['ALW_LUNCH','ALW_PHONE'])].id");
        UUID office = id(send(w.admin(), "POST", "/salary-structures", """
                {"code":"VP","name":"Văn phòng","criteria":{"legalEntityId":"%s"},"validFrom":"2027-01-01"}"""
                .formatted(w.le())).andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("DRAFT")));
        send(w.admin(), "POST", "/salary-structures/" + office + "/status", "{\"status\":\"ACTIVE\",\"version\":0}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("structure-without-lines"));
        send(w.admin(), "PUT", "/salary-structures/" + office + "/lines", """
                {"version":0,"lines":[{"componentId":"%s","defaultAmount":730000,"calcOrder":1},
                                      {"componentId":"%s","defaultAmount":500000,"calcOrder":2,"mandatory":false}]}"""
                .formatted(ids.get(0), ids.get(1)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.lines", hasSize(2)));
        send(w.admin(), "POST", "/salary-structures/" + office + "/status", "{\"status\":\"ACTIVE\",\"version\":1}")
                .andExpect(status().isOk());

        UUID grade = id(send(w.admin(), "POST", "/salary-structures", """
                {"code":"VP_G3","name":"Văn phòng G3","criteria":{"legalEntityId":"%s","gradeId":"%s"},
                 "validFrom":"2027-01-01"}""".formatted(w.le(), w.grade())).andExpect(status().isCreated()));
        send(w.admin(), "PUT", "/salary-structures/" + grade + "/lines", """
                {"version":0,"lines":[{"componentId":"%s","defaultAmount":800000}]}""".formatted(ids.get(0)))
                .andExpect(status().isOk());
        // same priority as VP and both can apply to a G3 employee of the legal entity: refused (decision P6-01)
        send(w.admin(), "POST", "/salary-structures/" + grade + "/status", "{\"status\":\"ACTIVE\",\"version\":1}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("structure-priority-conflict"));
        send(w.admin(), "PUT", "/salary-structures/" + grade, """
                {"name":"Văn phòng G3","criteria":{"legalEntityId":"%s","gradeId":"%s"},"priority":50,
                 "validFrom":"2027-01-01","version":1}""".formatted(w.le(), w.grade())).andExpect(status().isOk());
        send(w.admin(), "POST", "/salary-structures/" + grade + "/status", "{\"status\":\"ACTIVE\",\"version\":2}")
                .andExpect(status().isOk());
        // an active structure cannot be changed into the tie either
        send(w.admin(), "PUT", "/salary-structures/" + grade, """
                {"name":"Văn phòng G3","criteria":{"legalEntityId":"%s","gradeId":"%s"},"priority":100,
                 "validFrom":"2027-01-01","version":3}""".formatted(w.le(), w.grade()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("structure-priority-conflict"));

        // the lower priority wins; another grade falls back to the office one
        read(w.admin(), "/salary-structures/resolve?legalEntityId=" + w.le() + "&gradeId=" + w.grade()
                + "&date=2027-03-01").andExpect(status().isOk())
                .andExpect(jsonPath("$.structure.code").value("VP_G3"))
                .andExpect(jsonPath("$.matchedCodes", contains("VP_G3", "VP")))
                .andExpect(jsonPath("$.ambiguous").value(false));
        read(w.admin(), "/salary-structures/resolve?legalEntityId=" + w.le() + "&gradeId=" + UUID.randomUUID()
                + "&date=2027-03-01").andExpect(jsonPath("$.structure.code").value("VP"))
                .andExpect(jsonPath("$.structure.lines[0].componentCode").value("ALW_LUNCH"));
        read(w.admin(), "/salary-structures/resolve?legalEntityId=" + UUID.randomUUID() + "&date=2027-03-01")
                .andExpect(jsonPath("$.structure").doesNotExist());

        send(w.admin(), "PUT", "/salary-structures/" + office + "/lines", """
                {"version":2,"lines":[{"componentId":"%s"},{"componentId":"%s"}]}""".formatted(ids.get(0), ids.get(0)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("duplicate-line"));
        send(w.admin(), "POST", "/salary-structures", """
                {"code":"VP","name":"dup","validFrom":"2027-01-01"}""").andExpect(status().isConflict());
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where object_type = 'salary_structure' and object_id = ?""",
                Integer.class, office)).isPositive();
    }
}
