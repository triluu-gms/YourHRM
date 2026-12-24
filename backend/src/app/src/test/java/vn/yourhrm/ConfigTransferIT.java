package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.TestUser;

/** Export / import of the tenant configuration between environments (NFR-CORE-013). */
class ConfigTransferIT extends IntegrationTest {

    private ResultActions json(TestUser u, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder b,
            String body) throws Exception {
        return mvc.perform(b.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String export(TestUser owner) throws Exception {
        return mvc.perform(post("/api/v1/core/config-transfer/export").param("sourceEnv", "UAT").with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.format").value("yourhrm.core.config"))
                .andReturn().getResponse().getContentAsString();
    }

    private ResultActions importBundle(TestUser owner, String bundle, boolean dryRun) throws Exception {
        return mvc.perform(post("/api/v1/core/config-transfer/import").param("dryRun", String.valueOf(dryRun))
                .with(as(owner)).contentType(MediaType.APPLICATION_JSON).content(bundle));
    }

    @Test
    void configurationMovesFromOneEnvironmentToAnotherWithADryRunFirst() throws Exception {
        UUID uat = FIX.tenant("cfg-uat");
        TestUser uatOwner = FIX.owner(uat);
        FIX.role(uat, "PAYROLL_CLERK", false, "core.legal_entity.view", "core.org_unit.view");
        json(uatOwner, post("/api/v1/core/sod-rules"), """
                {"code":"CLERK_SOD","name":"Clerk","ruleType":"PERMISSION_PAIR",
                 "permissionA":"core.legal_entity.view","permissionB":"core.role.update",
                 "enforcement":"WARN","status":"ACTIVE"}""").andExpect(status().isCreated());
        json(uatOwner, put("/api/v1/core/settings/core.role_grant_expiry_reminder_days"),
                "{\"level\":\"TENANT\",\"value\":3}").andExpect(status().is2xxSuccessful());
        json(uatOwner, post("/api/v1/core/sequences"), """
                {"code":"CFG_SERIES","name":"Series","scopeLevel":"TENANT","pattern":"CF{SEQ:4}","resetRule":"NEVER",
                 "gapFree":false,"startValue":1,"incrementBy":1}""").andExpect(status().isCreated());
        json(uatOwner, post("/api/v1/core/code-list-admin"), "{\"listCode\":\"T_CFG\",\"nameVi\":\"Cfg\",\"nameEn\":\"Cfg\"}")
                .andExpect(status().isCreated());
        json(uatOwner, post("/api/v1/core/code-list-admin/T_CFG/values"),
                "{\"valueCode\":\"ONE\",\"labelVi\":\"Một\",\"labelEn\":\"One\"}").andExpect(status().isCreated());
        json(uatOwner, post("/api/v1/core/custom-fields"), """
                {"targetSchema":"core","targetTable":"location","code":"cfg_zone","labelVi":"Khu","labelEn":"Zone",
                 "dataType":"CODE","codeListCode":"T_CFG","piiClass":"P1"}""").andExpect(status().isCreated());

        String draft = json(uatOwner, post("/api/v1/core/workflow-definitions/drafts"), """
                {"processTypeCode":"core.ROLE_GRANT","code":"CFG-GRANT","nameVi":"Cấp quyền (2 bước)",
                 "reresolveOnOrgChange":true,"steps":[
                   {"stepKey":"owner","nameVi":"Chủ sở hữu","resolver":{"type":"ROLE_IN_SCOPE",
                    "params":{"roleCode":"TENANT_OWNER"}},"allowReturn":true}]}""")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        json(uatOwner, post("/api/v1/core/workflow-definitions/" + JsonPath.read(draft, "$.id") + "/versions/"
                + JsonPath.read(draft, "$.versions[0].id") + "/publish"), "{\"validFrom\":\"2020-01-01\"}")
                .andExpect(status().isOk());

        String bundle = export(uatOwner);
        assertThat((List<?>) JsonPath.read(bundle, "$.sections.ROLES[?(@.code == 'PAYROLL_CLERK')]")).hasSize(1);
        assertThat((List<?>) JsonPath.read(bundle, "$.sections.WORKFLOW_DEFINITIONS[?(@.code == 'CFG-GRANT')]"))
                .hasSize(1);
        // the source environment already has it as published: nothing to import there
        importBundle(uatOwner, bundle, true).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.key == 'CFG-GRANT')].action", hasItem("UNCHANGED")));
        assertThat((List<?>) JsonPath.read(bundle, "$.sections.ROLES[?(@.code == 'TENANT_OWNER')]")).isEmpty();

        UUID prod = FIX.tenant("cfg-prod");
        TestUser prodOwner = FIX.owner(prod);
        importBundle(prodOwner, bundle, true)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dryRun").value(true))
                .andExpect(jsonPath("$.applied").value(false))
                .andExpect(jsonPath("$.items[?(@.key == 'PAYROLL_CLERK')].action", hasItem("CREATE")))
                .andExpect(jsonPath("$.items[?(@.key == 'CFG_SERIES')].action", hasItem("CREATE")))
                .andExpect(jsonPath("$.items[?(@.key == 'core.location.cfg_zone')].action", hasItem("CREATE")))
                .andExpect(jsonPath("$.items[?(@.key == 'CFG-GRANT')].action", hasItem("CREATE")));
        assertThat(ADMIN.queryForObject("select count(*) from core.role where tenant_id = ? and code = 'PAYROLL_CLERK'",
                Integer.class, prod)).isZero();

        importBundle(prodOwner, bundle, false)
                .andExpect(status().isOk()).andExpect(jsonPath("$.applied").value(true));
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.role_permission rp join core.role r on r.tenant_id = rp.tenant_id and r.id = rp.role_id
                 where r.tenant_id = ? and r.code = 'PAYROLL_CLERK'""", Integer.class, prod)).isEqualTo(2);
        assertThat(ADMIN.queryForObject("select count(*) from core.sod_rule where tenant_id = ? and code = 'CLERK_SOD'",
                Integer.class, prod)).isOne();
        assertThat(ADMIN.queryForObject("select count(*) from core.code_value where tenant_id = ? and list_code = 'T_CFG'",
                Integer.class, prod)).isOne();
        assertThat(ADMIN.queryForObject("""
                select value::text from core.setting_value where tenant_id = ?
                   and setting_key = 'core.role_grant_expiry_reminder_days' and valid_to is null""", String.class, prod))
                .isEqualTo("3");
        // the workflow definition arrives as a designer draft (BR-CORE-051), never published by the import
        assertThat(ADMIN.queryForList("""
                select v.status from core.workflow_definition d
                  join core.workflow_definition_version v on v.tenant_id = d.tenant_id and v.workflow_definition_id = d.id
                 where d.tenant_id = ? and d.code = 'CFG-GRANT'""", String.class, prod)).containsExactly("DRAFT");

        // importing the same bundle again changes nothing
        String again = importBundle(prodOwner, bundle, true).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        List<String> actions = JsonPath.read(again, "$.items[?(@.section != 'WORKFLOW_DEFINITIONS')].action");
        assertThat(actions).isNotEmpty().allMatch(a -> a.equals("UNCHANGED") || a.equals("SKIPPED"));
        // the draft is not in force yet: the definition would update the draft again
        assertThat((List<String>) JsonPath.read(again, "$.items[?(@.key == 'CFG-GRANT')].action"))
                .containsExactly("UPDATE");

        mvc.perform(get("/api/v1/core/config-transfer/history").with(as(prodOwner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].direction", hasItem("IMPORT")));
    }

    @Test
    void tamperedOrInvalidBundlesAreRefused() throws Exception {
        UUID t = FIX.tenant("cfg-bad");
        TestUser owner = FIX.owner(t);
        FIX.role(t, "CLERK_X", false, "core.legal_entity.view");
        String bundle = export(owner);

        importBundle(owner, bundle.replace("CLERK_X", "CLERK_Y"), true)
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("checksum-mismatch"));
        importBundle(owner, "{\"format\":\"other\"}", true)
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-bundle"));

        String unknownPermission = """
                {"format":"yourhrm.core.config","formatVersion":1,"sections":{"ROLES":[
                  {"code":"GHOST","nameVi":"Ma","nameEn":"Ghost","permissions":[{"code":"core.ghost.view"}]}]}}""";
        importBundle(owner, unknownPermission, true).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].action").value("ERROR"));
        importBundle(owner, unknownPermission, false).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("import-plan-has-errors"));

        TestUser plain = FIX.user(t, "cfg-plain-" + UUID.randomUUID() + "@test.local");
        mvc.perform(post("/api/v1/core/config-transfer/export").with(as(plain))).andExpect(status().isForbidden());
    }
}
