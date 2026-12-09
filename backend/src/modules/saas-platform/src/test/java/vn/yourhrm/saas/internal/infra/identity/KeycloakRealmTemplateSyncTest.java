package vn.yourhrm.saas.internal.infra.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import vn.yourhrm.saas.internal.infra.identity.KeycloakRealmTemplateSync.Step;
import vn.yourhrm.saas.internal.infra.identity.KeycloakRealmTemplateSync.TemplateFlow;

/** What the template fingerprint covers (SP-8 decision c, realm sync): no Keycloak needed. */
class KeycloakRealmTemplateSyncTest {

    private final JsonMapper json = JsonMapper.builder().build();
    private final KeycloakRealmTemplateSync sync = new KeycloakRealmTemplateSync(RestClient.create(), json,
            new KeycloakAdmin(RestClient.create(), json, "http://kc.test", "yourhrm", "yourhrm", "c", "s", "master",
                    "", ""), "yourhrm-web");

    private ObjectNode realm() {
        return (ObjectNode) json.readTree("""
                {"loginTheme":"yourhrm","supportedLocales":["vi","en"],"browserFlow":"yhrm browser",
                 "passwordPolicy":"length(10)","failureFactor":5,"ssoSessionIdleTimeout":1800,
                 "attributes":{"acr.loa.map":"{\\"basic\\":1}","other":"x"},
                 "smtpServer":{"host":"mailpit","password":"**********"}}""");
    }

    private ObjectNode client() {
        return (ObjectNode) json.readTree("""
                {"clientId":"yourhrm-web","redirectUris":["http://localhost:5173/*"],"publicClient":true}""");
    }

    private List<TemplateFlow> flows(String requirement) {
        return List.of(new TemplateFlow("yhrm browser", "basic-flow", null,
                List.of(new Step(0, false, null, "auth-cookie", null, null, requirement, null, null)),
                requirement.substring(0, 3)));
    }

    private String fp(ObjectNode realm, List<TemplateFlow> flows, ObjectNode client) {
        return sync.fingerprint(realm, json.createObjectNode(), List.of(), flows, client, List.of());
    }

    @Test
    void theFingerprintIgnoresTheTenantPolicyTheSmtpPasswordAndForeignAttributes() {
        String base = fp(realm(), flows("ALTERNATIVE"), client());
        assertThat(fp(realm(), flows("ALTERNATIVE"), client())).as("deterministic").isEqualTo(base);

        ObjectNode r = realm();
        r.put("passwordPolicy", "length(14)");
        r.put("failureFactor", 3);
        r.put("ssoSessionIdleTimeout", 600);
        ((ObjectNode) r.get("smtpServer")).put("password", "other");
        ((ObjectNode) r.get("attributes")).put("other", "y");
        r.put("displayName", "ACME");
        assertThat(fp(r, flows("ALTERNATIVE"), client())).isEqualTo(base);

        ObjectNode reordered = (ObjectNode) json.readTree("""
                {"supportedLocales":["vi","en"],"loginTheme":"yourhrm","browserFlow":"yhrm browser",
                 "smtpServer":{"password":"**********","host":"mailpit"},
                 "attributes":{"acr.loa.map":"{\\"basic\\":1}"}}""");
        assertThat(fp(reordered, flows("ALTERNATIVE"), client())).as("key order does not matter").isEqualTo(base);
    }

    @Test
    void theFingerprintFollowsThemesFlowsAcrSmtpAndTheLoginClient() {
        String base = fp(realm(), flows("ALTERNATIVE"), client());
        ObjectNode theme = realm();
        theme.put("loginTheme", "keycloak");
        ObjectNode acr = realm();
        ((ObjectNode) acr.get("attributes")).put("acr.loa.map", "{}");
        ObjectNode smtp = realm();
        ((ObjectNode) smtp.get("smtpServer")).put("host", "relay");
        ObjectNode web = client();
        web.putArray("redirectUris").add("https://app.yourhrm.vn/*");

        assertThat(List.of(fp(theme, flows("ALTERNATIVE"), client()), fp(acr, flows("ALTERNATIVE"), client()),
                fp(smtp, flows("ALTERNATIVE"), client()), fp(realm(), flows("REQUIRED"), client()),
                fp(realm(), flows("ALTERNATIVE"), web))).doesNotContain(base).doesNotHaveDuplicates();
    }

    @Test
    void onlyDedicatedRealmsAreSynced() {
        assertThatThrownBy(() -> sync.apply("yourhrm")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> sync.state("master")).isInstanceOf(IllegalArgumentException.class);
    }
}
