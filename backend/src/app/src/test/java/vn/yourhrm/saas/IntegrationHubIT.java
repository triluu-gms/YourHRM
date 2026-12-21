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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.integration.IntegrationWorker;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Integration hub (BR-SAAS-068): connections per tenant, credentials encrypted and never returned, masked execution
 * log, retry, failure alert to the Tenant Admins, tenant isolation; runs go through the integration worker and a
 * connector hosted outside Vietnam waits for the transfer assessment (D-dev4-15).
 */
class IntegrationHubIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    @Autowired
    IntegrationWorker worker;

    record World(UUID tenant, TestUser admin) {
    }

    /** A test / run / retry answers 202 with the RUNNING run; the worker executes it; the run as it ended. */
    ResultActions executed(TestUser user, ResultActions queued) throws Exception {
        String body = queued.andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("RUNNING"))
                .andReturn().getResponse().getContentAsString();
        String runId = JsonPath.read(body, "$.id");
        assertThat(ADMIN.queryForObject("select input_enc is not null and job_id is not null from saas.integration_run"
                + " where id = ?::uuid", Boolean.class, runId)).isTrue();
        worker.drain(10);
        assertThat(ADMIN.queryForObject("select input_enc is null from saas.integration_run where id = ?::uuid",
                Boolean.class, runId)).as("the queued input is erased").isTrue();
        assertThat(ADMIN.queryForObject("select j.state from saas.job j join saas.integration_run r on r.job_id = j.id"
                + " where r.id = ?::uuid", String.class, runId)).isEqualTo("SUCCEEDED");
        return mvc.perform(get("/api/v1/saas/integrations/runs/" + runId).with(as(user))).andExpect(status().isOk());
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
        executed(a.admin(), mvc.perform(post("/api/v1/saas/integrations/connections/" + id + "/test")
                .with(as(a.admin())))).andExpect(jsonPath("$.status").value("FAILED"));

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

        executed(a.admin(), mvc.perform(post("/api/v1/saas/integrations/connections/" + id + "/test")
                .with(as(a.admin())))).andExpect(jsonPath("$.status").value("SUCCEEDED"));
        // a run: the log masks personal data (name, national id, long digit runs) but keeps amounts
        executed(a.admin(), json(a.admin(), post("/api/v1/saas/integrations/connections/" + id + "/runs"),
                "{\"operation\":\"push_gl_journal\",\"input\":{\"period\":\"2027-01\",\"items\":[{\"account\":\"334\","
                        + "\"amount\":15000000,\"employeeName\":\"Nguyễn Văn A\",\"note\":\"CCCD 001095000777\"}]}}"))
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.response.items").value(1))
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
        String failed = executed(w.admin(), json(w.admin(), post("/api/v1/saas/integrations/connections/" + id
                + "/runs"), "{\"operation\":\"submit_declaration\",\"input\":{\"simulate\":\"FAIL\"}}"))
                .andExpect(jsonPath("$.status").value("FAILED")).andExpect(jsonPath("$.error").isNotEmpty())
                .andReturn().getResponse().getContentAsString();
        String runId = JsonPath.read(failed, "$.id");
        assertThat(ADMIN.queryForObject("select count(*) from core.notification where tenant_id = ? and event_code = "
                + "'saas.IntegrationRunFailed' and recipient_user_id = ?", Integer.class, w.tenant(),
                w.admin().userId())).isEqualTo(1);

        executed(w.admin(), json(w.admin(), post("/api/v1/saas/integrations/runs/" + runId + "/retry"),
                "{\"input\":{}}")).andExpect(jsonPath("$.status").value("SUCCEEDED"))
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

    @Test
    void aConnectorHostedAbroadWaitsForTheTransferAssessment() throws Exception {
        World w = world("hub-abroad");
        mvc.perform(get("/api/v1/saas/integrations/connectors").with(as(w.admin())))
                .andExpect(jsonPath("$[?(@.code == 'intl-esign')].dataResidency").value("OUTSIDE_VN"))
                .andExpect(jsonPath("$[?(@.code == 'misa-amis')].dataResidency").value("VN"));
        String id = JsonPath.read(json(w.admin(), post("/api/v1/saas/integrations/connections"),
                "{\"connectorCode\":\"intl-esign\",\"name\":\"Intl\"}").andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DISABLED"))
                .andExpect(jsonPath("$.transferAssessmentRequired").value(true))
                .andReturn().getResponse().getContentAsString(), "$.id");
        json(w.admin(), put("/api/v1/saas/integrations/connections/" + id + "/credentials"), "{\"apiKey\":\"k\"}")
                .andExpect(status().isOk());
        json(w.admin(), put("/api/v1/saas/integrations/connections/" + id), "{\"status\":\"ACTIVE\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("transfer-assessment-required"));
        mvc.perform(post("/api/v1/saas/integrations/connections/" + id + "/test").with(as(w.admin())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("transfer-assessment-required"));
        json(w.admin(), put("/api/v1/saas/integrations/connections/" + id + "/transfer-assessment"),
                "{\"reference\":\" \"}").andExpect(status().isUnprocessableContent());

        json(w.admin(), put("/api/v1/saas/integrations/connections/" + id + "/transfer-assessment"),
                "{\"reference\":\"TIA-2027-001\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.transferAssessmentRequired").value(false))
                .andExpect(jsonPath("$.transferAssessmentRef").value("TIA-2027-001"))
                .andExpect(jsonPath("$.status").value("DISABLED"));
        json(w.admin(), put("/api/v1/saas/integrations/connections/" + id), "{\"status\":\"ACTIVE\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        executed(w.admin(), json(w.admin(), post("/api/v1/saas/integrations/connections/" + id + "/runs"),
                "{\"operation\":\"send_for_signature\",\"input\":{}}")).andExpect(jsonPath("$.status").value("SUCCEEDED"));

        // a connector of Vietnam needs no assessment
        String vn = JsonPath.read(json(w.admin(), post("/api/v1/saas/integrations/connections"),
                "{\"connectorCode\":\"esign\",\"name\":\"VN\"}").andExpect(jsonPath("$.status").value("ACTIVE"))
                .andReturn().getResponse().getContentAsString(), "$.id");
        json(w.admin(), put("/api/v1/saas/integrations/connections/" + vn + "/transfer-assessment"),
                "{\"reference\":\"x\"}").andExpect(status().isUnprocessableContent());
        // a run queued before the connection is disabled fails in the worker
        json(w.admin(), put("/api/v1/saas/integrations/connections/" + vn + "/credentials"), "{\"apiKey\":\"k\"}");
        String queued = json(w.admin(), post("/api/v1/saas/integrations/connections/" + vn + "/runs"),
                "{\"operation\":\"send_for_signature\"}").andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        json(w.admin(), put("/api/v1/saas/integrations/connections/" + vn), "{\"status\":\"DISABLED\"}");
        worker.drain(10);
        mvc.perform(get("/api/v1/saas/integrations/runs/" + JsonPath.read(queued, "$.id")).with(as(w.admin())))
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.error").value("The connection is disabled"));
    }
}
