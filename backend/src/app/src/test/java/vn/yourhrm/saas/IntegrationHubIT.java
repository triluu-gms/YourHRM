package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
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
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Integration hub (BR-SAAS-068): connections per tenant, credentials encrypted and never returned, masked execution
 * log, retry, failure alert to the Tenant Admins, tenant isolation.
 */
class IntegrationHubIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    record World(UUID tenant, TestUser admin) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        TestUser admin = PPL.userWith(tenant, "TENANT", List.of(), SaasPermissions.INTEGRATION_VIEW,
                SaasPermissions.INTEGRATION_UPDATE);
        return new World(tenant, admin);
    }

    ResultActions json(TestUser user, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder b,
            String body) throws Exception {
        return mvc.perform(b.with(as(user)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void credentialsAreEncryptedNeverReturnedAndRunsAreLoggedMasked() throws Exception {
        World a = world("hub-a");
        World b = world("hub-b");
        mvc.perform(get("/api/v1/saas/integrations/connectors").with(as(a.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.code == 'misa-amis')].category").value("ACCOUNTING"))
                .andExpect(jsonPath("$[?(@.code == 'vss-ivan')]").exists());

        String created = json(a.admin(), post("/api/v1/saas/integrations/connections"),
                "{\"connectorCode\":\"misa-amis\",\"name\":\"AMIS HQ\",\"config\":{\"companyCode\":\"CTY01\"}}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.credentialsComplete").value(false))
                .andExpect(jsonPath("$.stub").value(true))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(created, "$.id");
        // a secret in the settings is refused: credentials have their own store
        json(a.admin(), put("/api/v1/saas/integrations/connections/" + id),
                "{\"config\":{\"companyCode\":\"CTY01\",\"accessCode\":\"x\"}}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("unknown-config-field"));
        // without credentials the test fails
        mvc.perform(post("/api/v1/saas/integrations/connections/" + id + "/test").with(as(a.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("FAILED"));

        json(a.admin(), put("/api/v1/saas/integrations/connections/" + id + "/credentials"),
                "{\"appId\":\"app-123\",\"accessCode\":\"TOP-SECRET-CODE\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.credentialsComplete").value(true))
                .andExpect(jsonPath("$.credentialFields.length()").value(2));
        String stored = ADMIN.queryForObject("select encode(credentials_enc, 'escape') from saas.integration_connection"
                + " where id = ?::uuid", String.class, id);
        assertThat(stored).doesNotContain("TOP-SECRET-CODE");
        String view = mvc.perform(get("/api/v1/saas/integrations/connections/" + id).with(as(a.admin())))
                .andReturn().getResponse().getContentAsString();
        assertThat(view).doesNotContain("TOP-SECRET-CODE").doesNotContain("app-123");
        json(a.admin(), put("/api/v1/saas/integrations/connections/" + id + "/credentials"), "{\"pin\":\"1\"}")
                .andExpect(status().isUnprocessableContent());

        mvc.perform(post("/api/v1/saas/integrations/connections/" + id + "/test").with(as(a.admin())))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));
        // a run: the log masks personal data (name, national id, long digit runs) but keeps amounts
        json(a.admin(), post("/api/v1/saas/integrations/connections/" + id + "/runs"),
                "{\"operation\":\"push_gl_journal\",\"input\":{\"period\":\"2027-01\",\"items\":[{\"account\":\"334\","
                        + "\"amount\":15000000,\"employeeName\":\"Nguyễn Văn A\",\"note\":\"CCCD 001095000777\"}]}}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.externalRef").isNotEmpty())
                .andExpect(jsonPath("$.request.items[0].amount").value(15000000))
                .andExpect(jsonPath("$.request.items[0].employeeName").value("***"))
                .andExpect(jsonPath("$.request.items[0].note").value("CCCD ***0777"));
        String log = ADMIN.queryForObject("select request_summary::text from saas.integration_run where connection_id = "
                + "?::uuid and operation = 'push_gl_journal'", String.class, id);
        assertThat(log).doesNotContain("Nguyễn").doesNotContain("001095000777");
        json(a.admin(), post("/api/v1/saas/integrations/connections/" + id + "/runs"),
                "{\"operation\":\"wire_money\"}").andExpect(status().isUnprocessableContent());

        // isolation
        mvc.perform(get("/api/v1/saas/integrations/connections/" + id).with(as(b.admin())))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/saas/integrations/connections").with(as(b.admin())))
                .andExpect(jsonPath("$.length()").value(0));
        // the credential change is audited without the value
        String change = ADMIN.queryForObject("""
                select string_agg(change::text, ' ') from audit.audit_event where tenant_id = ?
                   and object_type = 'integration_connection' and object_id = ?::uuid""", String.class, a.tenant(), id);
        assertThat(change).contains("<encrypted:changed>").doesNotContain("TOP-SECRET-CODE");
    }

    @Test
    void aFailedRunAlertsTheAdminsAndIsRetriedOnce() throws Exception {
        World w = world("hub-fail");
        String id = JsonPath.read(json(w.admin(), post("/api/v1/saas/integrations/connections"),
                "{\"connectorCode\":\"vss-ivan\",\"name\":\"I-VAN\",\"config\":{\"siUnitCode\":\"TA1234\"}}")
                .andReturn().getResponse().getContentAsString(), "$.id");
        json(w.admin(), put("/api/v1/saas/integrations/connections/" + id + "/credentials"),
                "{\"username\":\"u\",\"password\":\"p\"}").andExpect(status().isOk());
        String failed = json(w.admin(), post("/api/v1/saas/integrations/connections/" + id + "/runs"),
                "{\"operation\":\"submit_declaration\",\"input\":{\"simulate\":\"FAIL\"}}")
                .andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.error").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        String runId = JsonPath.read(failed, "$.id");
        assertThat(ADMIN.queryForObject("select count(*) from core.notification where tenant_id = ? and event_code = "
                + "'saas.IntegrationRunFailed' and recipient_user_id = ?", Integer.class, w.tenant(),
                w.admin().userId())).isEqualTo(1);

        json(w.admin(), post("/api/v1/saas/integrations/runs/" + runId + "/retry"), "{\"input\":{}}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.attempt").value(2)).andExpect(jsonPath("$.retryOf").value(runId));
        json(w.admin(), post("/api/v1/saas/integrations/runs/" + runId + "/retry"), "{}")
                .andExpect(status().isConflict());
        mvc.perform(get("/api/v1/saas/integrations/runs?connectionId=" + id).with(as(w.admin())))
                .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[1].retried").value(true));

        // disabled connections do not run; deleting drops the credentials
        json(w.admin(), put("/api/v1/saas/integrations/connections/" + id), "{\"status\":\"DISABLED\"}")
                .andExpect(status().isOk());
        json(w.admin(), post("/api/v1/saas/integrations/connections/" + id + "/runs"),
                "{\"operation\":\"submit_declaration\"}").andExpect(status().isConflict());
        mvc.perform(delete("/api/v1/saas/integrations/connections/" + id).with(as(w.admin())))
                .andExpect(status().isNoContent());
        assertThat(ADMIN.queryForObject("select credentials_enc is null from saas.integration_connection where id = "
                + "?::uuid", Boolean.class, id)).isTrue();
        TestUser viewer = PPL.userWith(w.tenant(), "TENANT", List.of(), SaasPermissions.INTEGRATION_VIEW);
        json(viewer, post("/api/v1/saas/integrations/connections"), "{\"connectorCode\":\"esign\",\"name\":\"x\"}")
                .andExpect(status().isForbidden());
    }
}
