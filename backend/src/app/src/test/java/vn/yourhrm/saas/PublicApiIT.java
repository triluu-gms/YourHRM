package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.integration.ApiRateLimiter;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Public REST API and API clients (BR-SAAS-055, 056, 057): the Tenant Admin creates API keys / OAuth clients (secret
 * shown once), the public API answers only with a valid credential, only the client's own tenant (isolation), only
 * the resources its scopes name, masks personal data without {@code personal_data:read}, pages with a cursor, keeps
 * to the legal-entity restriction, rotates and revokes, counts usage, and answers 429 with Retry-After over the limit.
 */
class PublicApiIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    @Autowired
    ApiRateLimiter limiter;

    record World(UUID tenant, UUID le1, UUID le2, OrgUnit unit, Employee e1, Employee e2, Employee e3,
            TestUser admin) {
    }

    @BeforeEach
    void resetWindows() {
        limiter.reset();
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID le1 = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        OrgUnit u1 = FIX.orgUnit(tenant, "U1", null, le1, null, TestFixtures.EPOCH, null);
        OrgUnit u2 = FIX.orgUnit(tenant, "U2", null, le2, null, TestFixtures.EPOCH, null);
        Employee e1 = PPL.employee(tenant, le1, u1, "Nguyễn Thị", "Ánh", LocalDate.of(2025, 1, 6));
        Employee e2 = PPL.employee(tenant, le1, u1, "Lê Văn", "Bình", LocalDate.of(2025, 2, 3));
        Employee e3 = PPL.employee(tenant, le2, u2, "Trần Văn", "Đức", LocalDate.of(2025, 3, 3));
        TestUser admin = PPL.userWith(tenant, "TENANT", List.of(), SaasPermissions.API_CLIENT_VIEW,
                SaasPermissions.API_CLIENT_UPDATE);
        return new World(tenant, le1, le2, u1, e1, e2, e3, admin);
    }

    ResultActions create(TestUser admin, String json) throws Exception {
        return mvc.perform(post("/api/v1/saas/api-clients").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    String apiKey(TestUser admin, String scopes, String extra) throws Exception {
        String body = create(admin, "{\"name\":\"HRIS sync\",\"kind\":\"API_KEY\",\"scopes\":[" + scopes + "]"
                + (extra == null ? "" : "," + extra) + "}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.apiKey");
    }

    ResultActions call(String credential, String path) throws Exception {
        return mvc.perform(get(path).header("Authorization", "Bearer " + credential));
    }

    @Test
    void anApiKeyReadsItsOwnTenantOnlyWithinItsScopes() throws Exception {
        World a = world("papi-a");
        World b = world("papi-b");
        String keyA = apiKey(a.admin(), "\"employees:read\",\"org_units:read\"", null);
        String keyB = apiKey(b.admin(), "\"employees:read\"", null);

        // the secret is shown once: the list never carries it
        mvc.perform(get("/api/v1/saas/api-clients").with(as(a.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].client.name").value("HRIS sync"))
                .andExpect(jsonPath("$[0].secret").doesNotExist())
                .andExpect(jsonPath("$[0].client.secretLast4").value(keyA.substring(keyA.length() - 4)));

        call(keyA, "/api/public/v1/employees").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[*].id").value(hasItem(a.e1().employmentId().toString())))
                .andExpect(jsonPath("$.data[*].id").value(not(hasItem(b.e1().employmentId().toString()))))
                .andExpect(jsonPath("$.data[0].fullName").isNotEmpty())
                // personal data needs personal_data:read
                .andExpect(jsonPath("$.data[0].birthDate").isEmpty())
                .andExpect(jsonPath("$.page.hasMore").value(false))
                .andExpect(header().exists("X-RateLimit-Limit"));
        // tenant isolation: B's key never sees A's rows, even by id
        call(keyB, "/api/public/v1/employees").andExpect(jsonPath("$.data.length()").value(3))
                .andExpect(jsonPath("$.data[*].id").value(not(hasItem(a.e1().employmentId().toString()))));
        call(keyB, "/api/public/v1/employees/" + a.e1().employmentId()).andExpect(status().isNotFound());
        call(keyA, "/api/public/v1/employees/" + a.e1().employmentId()).andExpect(status().isOk())
                .andExpect(jsonPath("$.employeeNo").isNotEmpty())
                .andExpect(jsonPath("$.legalEntityId").value(a.le1().toString()))
                .andExpect(jsonPath("$.orgUnitId").value(a.unit().id().toString()));

        // scopes
        call(keyA, "/api/public/v1/org-units").andExpect(status().isOk()).andExpect(jsonPath("$.data.length()").value(2));
        call(keyB, "/api/public/v1/org-units").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("insufficient-scope"));
        call(keyA, "/api/public/v1/nothing-here").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("unknown-resource"));
        call(keyA, "/api/public/v1/employees?colour=red").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("unknown-parameter"));

        // no / wrong credential
        mvc.perform(get("/api/public/v1/employees")).andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", org.hamcrest.Matchers.containsString("Bearer")));
        call(keyA.substring(0, keyA.length() - 2) + "xx", "/api/public/v1/employees")
                .andExpect(status().isUnauthorized());
        // a tenant user's JWT is not an API credential
        mvc.perform(get("/api/public/v1/employees").with(as(a.admin()))).andExpect(status().isUnauthorized());
    }

    @Test
    void personalDataScopeLegalEntityRestrictionAndPaging() throws Exception {
        World w = world("papi-scope");
        String pii = apiKey(w.admin(), "\"employees:read\",\"personal_data:read\"", null);
        call(pii, "/api/public/v1/employees/" + w.e1().employmentId())
                .andExpect(jsonPath("$.birthDate").value("1990-05-17"));

        String le2Only = apiKey(w.admin(), "\"employees:read\"", "\"legalEntityIds\":[\"" + w.le2() + "\"]");
        call(le2Only, "/api/public/v1/employees").andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value(w.e3().employmentId().toString()));
        call(le2Only, "/api/public/v1/employees/" + w.e1().employmentId()).andExpect(status().isNotFound());
        call(le2Only, "/api/public/v1/employees?legalEntityId=" + w.le1()).andExpect(jsonPath("$.data.length()").value(0));

        // cursor pages: 2 + 1, in id order, no duplicates
        String first = call(pii, "/api/public/v1/employees?limit=2").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2)).andExpect(jsonPath("$.page.hasMore").value(true))
                .andReturn().getResponse().getContentAsString();
        String cursor = JsonPath.read(first, "$.page.nextCursor");
        List<String> firstIds = JsonPath.read(first, "$.data[*].id");
        String second = call(pii, "/api/public/v1/employees?limit=2&cursor=" + cursor)
                .andExpect(jsonPath("$.data.length()").value(1)).andExpect(jsonPath("$.page.hasMore").value(false))
                .andReturn().getResponse().getContentAsString();
        List<String> secondIds = JsonPath.read(second, "$.data[*].id");
        assertThat(firstIds).doesNotContainAnyElementsOf(secondIds);
        call(pii, "/api/public/v1/employees?cursor=garbage").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-cursor"));
        call(pii, "/api/public/v1/employees?limit=1000").andExpect(status().isUnprocessableContent());

        // assignments of one employment
        String asg = apiKey(w.admin(), "\"assignments:read\"", null);
        call(asg, "/api/public/v1/assignments?employmentId=" + w.e2().employmentId())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].assignmentType").value("PRIMARY"));
    }

    @Test
    void rotationRevocationExpiryAndUsage() throws Exception {
        World w = world("papi-rot");
        String body = create(w.admin(), "{\"name\":\"Payroll bridge\",\"scopes\":[\"employees:read\"]}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(body, "$.client.client.id");
        String key1 = JsonPath.read(body, "$.apiKey");
        call(key1, "/api/public/v1/employees").andExpect(status().isOk());

        // rotation with grace: both keys work
        String rotated = mvc.perform(post("/api/v1/saas/api-clients/" + id + "/rotate").with(as(w.admin()))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String key2 = JsonPath.read(rotated, "$.apiKey");
        assertThat(key2).isNotEqualTo(key1).startsWith(key1.substring(0, key1.indexOf('.')));
        call(key1, "/api/public/v1/employees").andExpect(status().isOk());
        call(key2, "/api/public/v1/employees").andExpect(status().isOk());
        // immediate rotation: the previous key stops at once
        String rotated2 = mvc.perform(post("/api/v1/saas/api-clients/" + id + "/rotate").with(as(w.admin()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"immediate\":true}")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String key3 = JsonPath.read(rotated2, "$.apiKey");
        call(key2, "/api/public/v1/employees").andExpect(status().isUnauthorized());
        call(key3, "/api/public/v1/employees").andExpect(status().isOk());

        // usage per client: the four authenticated calls (a refused credential is no client request)
        mvc.perform(get("/api/v1/saas/api-clients/" + id).with(as(w.admin())))
                .andExpect(jsonPath("$.requestsToday").value(4));
        // revoke needs a reason, then every key is refused; the row change is audited
        mvc.perform(post("/api/v1/saas/api-clients/" + id + "/revoke").with(as(w.admin()))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnprocessableContent());
        mvc.perform(post("/api/v1/saas/api-clients/" + id + "/revoke").with(as(w.admin()))
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"vendor contract ended\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.client.status").value("REVOKED"));
        call(key3, "/api/public/v1/employees").andExpect(status().isUnauthorized());
        Integer audited = ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and object_type = 'api_client'
                   and object_id = ?::uuid""", Integer.class, w.tenant(), id);
        assertThat(audited).isGreaterThanOrEqualTo(4);
        String change = ADMIN.queryForObject("""
                select change::text from audit.audit_event where tenant_id = ? and object_type = 'api_client'
                   and object_id = ?::uuid and action = 'UPDATE' order by occurred_at limit 1""", String.class,
                w.tenant(), id);
        assertThat(change).contains("<encrypted:changed>").doesNotContain(key1.substring(key1.indexOf('.') + 1));

        // only privileged users manage clients; unknown scopes are refused
        TestUser viewer = PPL.userWith(w.tenant(), "TENANT", List.of(), SaasPermissions.API_CLIENT_VIEW);
        create(viewer, "{\"name\":\"x\",\"scopes\":[\"employees:read\"]}").andExpect(status().isForbidden());
        create(w.admin(), "{\"name\":\"x\",\"scopes\":[\"everything\"]}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("unknown-scope"));
        // an expired client is refused
        String expiring = apiKey(w.admin(), "\"employees:read\"", "\"expiresAt\":\"2099-01-01T00:00:00Z\"");
        ADMIN.update("update saas.api_client set expires_at = now() - interval '1 minute' where tenant_id = ? "
                + "and client_id = ?", w.tenant(), expiring.substring(0, expiring.indexOf('.')));
        call(expiring, "/api/public/v1/employees").andExpect(status().isUnauthorized());
    }

    @Test
    void oauthClientCredentialsAndRateLimit() throws Exception {
        World w = world("papi-oauth");
        String body = create(w.admin(), "{\"name\":\"BI\",\"kind\":\"OAUTH_CLIENT\",\"scopes\":[\"employees:read\","
                + "\"org_units:read\"],\"rateLimitPerMinute\":3}").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String clientId = JsonPath.read(body, "$.clientId");
        String secret = JsonPath.read(body, "$.secret");
        assertThat((Object) JsonPath.read(body, "$.apiKey")).isNull();

        mvc.perform(post("/api/public/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .param("grant_type", "client_credentials").param("client_id", clientId)
                .param("client_secret", "wrong")).andExpect(status().isUnauthorized());
        String tokenBody = mvc.perform(post("/api/public/oauth/token").contentType(MediaType.APPLICATION_FORM_URLENCODED)
                        .param("grant_type", "client_credentials").param("client_id", clientId)
                        .param("client_secret", secret).param("scope", "employees:read"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.scope").value("employees:read"))
                .andReturn().getResponse().getContentAsString();
        String token = JsonPath.read(tokenBody, "$.accessToken");
        // an OAuth client's secret is not an API key
        call(clientId + "." + secret, "/api/public/v1/employees").andExpect(status().isUnauthorized());

        call(token, "/api/public/v1/employees").andExpect(status().isOk())
                .andExpect(header().string("X-RateLimit-Limit", "3"));
        call(token, "/api/public/v1/employees").andExpect(status().isOk());
        call(token, "/api/public/v1/employees").andExpect(status().isOk());
        call(token, "/api/public/v1/employees").andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After")).andExpect(jsonPath("$.code").value("rate-limited"));
        Long throttled = ADMIN.queryForObject("select sum(throttled) from saas.api_usage where tenant_id = ?",
                Long.class, w.tenant());
        assertThat(throttled).isEqualTo(1L);
    }

    @Test
    void openApiDocumentListsTheResources() throws Exception {
        mvc.perform(get("/api/public/v1/openapi.json")).andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi").value("3.0.3"))
                .andExpect(jsonPath("$.paths['/employees'].get.operationId").value("list_employees"))
                .andExpect(jsonPath("$.paths['/org-units']").exists())
                .andExpect(jsonPath("$.paths['/positions']").exists())
                .andExpect(jsonPath("$.paths['/assignments']").exists())
                .andExpect(jsonPath("$.paths['/contracts']").exists())
                .andExpect(jsonPath("$.paths['/daily-timesheets']").exists())
                .andExpect(jsonPath("$.paths['/leave-requests']").exists())
                .andExpect(jsonPath("$.paths['/leave-balances']").exists())
                .andExpect(jsonPath("$.paths['/payroll-results']").exists())
                .andExpect(jsonPath("$.components.securitySchemes.oauth2.flows.clientCredentials.tokenUrl")
                        .value("/api/public/oauth/token"));
    }

    @Test
    void everyModuleResourceAnswersForAFullScopeClient() throws Exception {
        World w = world("papi-all");
        String key = apiKey(w.admin(), "\"org_units:read\",\"positions:read\",\"employees:read\","
                + "\"assignments:read\",\"contracts:read\",\"attendance:read\",\"leave:read\",\"payroll:read\"",
                "\"rateLimitPerMinute\":100");
        for (String r : List.of("org-units", "positions", "employees", "assignments", "contracts", "daily-timesheets",
                "leave-requests", "leave-balances", "payroll-results")) {
            call(key, "/api/public/v1/" + r).andExpect(status().isOk()).andExpect(jsonPath("$.page.limit").value(50));
        }
    }
}
