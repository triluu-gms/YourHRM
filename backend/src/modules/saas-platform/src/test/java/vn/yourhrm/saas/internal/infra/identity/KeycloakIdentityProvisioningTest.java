package vn.yourhrm.saas.internal.infra.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The dedicated tenant realm made from the shared realm's partial export (SP-8 decision c). */
class KeycloakIdentityProvisioningTest {

    private static final UUID TENANT = UUID.fromString("01900000-0000-7000-8000-000000000002");
    private final JsonMapper json = JsonMapper.builder().build();

    private ObjectNode export() {
        return (ObjectNode) json.readTree("""
                {"id":"r-1","realm":"yourhrm","displayName":"YourHRM","enabled":true,"browserFlow":"yhrm browser",
                 "attributes":{"acr.loa.map":"{\\"basic\\":1,\\"step-up\\":2}","id":"kept"},
                 "smtpServer":{"host":"smtp","password":"**********"},
                 "organizations":[{"id":"o"}],"identityProviders":[{"alias":"x"}],
                 "defaultRole":{"id":"dr","name":"default-roles-yourhrm","containerId":"r-1"},
                 "roles":{"realm":[{"id":"r1","name":"default-roles-yourhrm","containerId":"r-1"}],
                          "client":{"yhrm-backend-admin":[{"id":"x","name":"y"}],"yourhrm-web":[]}},
                 "clientScopeMappings":{"yhrm-backend-admin":[{"clientScope":"s"}]},
                 "scopeMappings":[{"client":"yhrm-backend-admin","roles":["a"]},{"clientScope":"email","roles":["b"]}],
                 "components":{"org.keycloak.keys.KeyProvider":[{"id":"k","name":"rsa"}],
                               "org.keycloak.userprofile.UserProfileProvider":[{"id":"u","parentId":"r-1",
                                  "config":{"kc.user.profile.config":["{}"]}}]},
                 "authenticationFlows":[{"id":"f1","alias":"yhrm browser","authenticationExecutions":[
                     {"authenticator":"auth-cookie","flowAlias":null}]}],
                 "clients":[
                   {"id":"c1","clientId":"yourhrm-web","publicClient":true,"protocolMappers":[
                      {"id":"m1","name":"tenant_id (dev tenant)","protocolMapper":"oidc-hardcoded-claim-mapper",
                       "config":{"claim.name":"tenant_id","claim.value":"01900000-0000-7000-8000-000000000001"}},
                      {"id":"m2","name":"aud","protocolMapper":"oidc-audience-mapper","config":{"claim.name":""}}]},
                   {"id":"c2","clientId":"yhrm-backend-admin","publicClient":false,"serviceAccountsEnabled":true,
                    "secret":"**********"},
                   {"id":"c3","clientId":"admin-cli","publicClient":true},
                   {"id":"c4","clientId":"broker","publicClient":false,"secret":"**********"}]}
                """);
    }

    @Test
    void theDedicatedRealmIsTheTemplateWithoutUsersKeysAndAdminClientsAndWithTheTenantClaim() {
        ObjectNode r = KeycloakIdentityProvisioning.dedicatedRealm(export(), "yhrm-t-acme", "ACME", TENANT,
                "yourhrm-web", "");

        assertThat(r.path("realm").asString()).isEqualTo("yhrm-t-acme");
        assertThat(r.path("displayName").asString()).isEqualTo("ACME");
        assertThat(r.path("organizationsEnabled").asBoolean()).isTrue();
        assertThat(r.path("browserFlow").asString()).isEqualTo("yhrm browser");
        assertThat(r.path("attributes").path("acr.loa.map").asString()).contains("step-up");
        assertThat(r.has("organizations")).isFalse();
        assertThat(r.has("identityProviders")).isFalse();
        assertThat(ids(r)).as("no id of the template realm survives").isEmpty();
        assertThat(r.path("attributes").path("id").asString()).as("free-form maps are kept").isEqualTo("kept");
        assertThat(r.path("components").has(KeycloakIdentityProvisioning.KEY_PROVIDER)).isFalse();
        assertThat(r.path("components").has("org.keycloak.userprofile.UserProfileProvider")).isTrue();
        assertThat(r.path("smtpServer").has("password")).isFalse();
        assertThat(r.path("defaultRole").path("name").asString()).isEqualTo("default-roles-yhrm-t-acme");
        assertThat(r.path("roles").path("realm").get(0).path("name").asString())
                .isEqualTo("default-roles-yhrm-t-acme");

        List<String> clients = new ArrayList<>();
        r.path("clients").forEach(c -> clients.add(c.path("clientId").asString()));
        assertThat(clients).containsExactly("yourhrm-web", "admin-cli", "broker");
        assertThat(r.path("roles").path("client").has("yhrm-backend-admin")).isFalse();
        assertThat(r.path("clientScopeMappings").has("yhrm-backend-admin")).isFalse();
        assertThat(r.path("scopeMappings")).hasSize(1);
        assertThat(r.path("clients").get(2).has("secret")).as("masked secrets are regenerated").isFalse();

        JsonNode web = r.path("clients").get(0);
        List<String> tenantClaims = new ArrayList<>();
        web.path("protocolMappers").forEach(m -> {
            if ("tenant_id".equals(m.path("config").path("claim.name").asString())) {
                tenantClaims.add(m.path("config").path("claim.value").asString());
            }
        });
        assertThat(tenantClaims).as("one tenant_id claim, fixed to the dedicated tenant")
                .containsExactly(TENANT.toString());
        assertThat(web.path("protocolMappers")).hasSize(2);
    }

    @Test
    void theSmtpPasswordIsSetWhenConfigured() {
        ObjectNode r = KeycloakIdentityProvisioning.dedicatedRealm(export(), "yhrm-t-acme", "ACME", TENANT,
                "yourhrm-web", "s3cret");
        assertThat(r.path("smtpServer").path("password").asString()).isEqualTo("s3cret");
    }

    @Test
    void realmNamesAreDerivedFromTheSlugAndOnlyDedicatedRealmsMayBeDeleted() {
        KeycloakIdentityProvisioning p = new KeycloakIdentityProvisioning(RestClient.builder(), "http://kc.test",
                "yourhrm", "yourhrm", "yhrm-backend-admin", "s", "yourhrm-web");
        assertThat(p.dedicatedRealmName("acme-hn")).isEqualTo("yhrm-t-acme-hn");
        assertThatThrownBy(() -> p.deleteRealm("yourhrm")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> p.createRealm(TENANT, "yhrm-t-acme", "ACME"))
                .as("no realm-administration client configured").isInstanceOf(IllegalStateException.class);
    }

    private static List<String> ids(JsonNode node) {
        List<String> out = new ArrayList<>();
        collect(node, out);
        return out;
    }

    private static void collect(JsonNode node, List<String> out) {
        if (node instanceof ObjectNode o) {
            for (var e : o.properties()) {
                if (List.of("id", "containerId", "parentId").contains(e.getKey())) {
                    out.add(e.getKey() + "=" + e.getValue());
                } else if (!"attributes".equals(e.getKey()) && !"config".equals(e.getKey())) {
                    collect(e.getValue(), out);
                }
            }
        } else if (node != null && node.isArray()) {
            node.forEach(n -> collect(n, out));
        }
    }
}
