package vn.yourhrm.saas.internal.infra.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * D-dev3-15 against a REAL Keycloak with the yhrm extensions: (1) the SSO-only guard refuses the password step of a
 * {@code yhrm_sso_only=true} user, (2) the token of an SSO sign-in carries {@code identity_provider}, (3) the
 * first-broker-login flow "yhrm sso link existing" links to the ONE user the backend names, never creates one, and
 * refuses when the backend says no or fails (fail-closed). The backend is a stub HTTP server in this JVM (port
 * {@code yhrm.keycloak.live.callback-port}, default 18099) that also checks the caller's token is the
 * {@code yhrm-keycloak-callback} client's and records the payload; the external IdP is a second realm of the same
 * Keycloak. Needs a Keycloak that can reach this host and was configured by {@code configure-sp8.mjs}:
 * <pre>
 * docker run -d --name yhrm-keycloak-dev3 -p 8181:8080 --add-host host.docker.internal:host-gateway \
 *   -e KC_BOOTSTRAP_ADMIN_USERNAME=admin -e KC_BOOTSTRAP_ADMIN_PASSWORD=admin_dev -e KC_HOSTNAME_STRICT=false \
 *   -e YHRM_KC_CALLBACK_URL=http://host.docker.internal:18099/internal/keycloak/sso-link \
 *   -e YHRM_KC_CALLBACK_TOKEN_URL=http://localhost:8080/realms/yourhrm/protocol/openid-connect/token \
 *   -e YHRM_KC_CALLBACK_SECRET=yhrm_kc_callback_dev -e YHRM_KC_CALLBACK_TIMEOUT_MS=2000 \
 *   -v $PWD/infra/keycloak-extensions/build/libs:/opt/keycloak/providers:ro \
 *   quay.io/keycloak/keycloak:26.3 start-dev --http-port=8080
 * (create realm yourhrm from realm-yourhrm.json, then) node infra/docker/keycloak/configure-sp8.mjs --url http://localhost:8181
 * ./gradlew :modules:saas-platform:test --tests '*KeycloakSsoFlowLiveTest' -Dyhrm.keycloak.live.sso=http://localhost:8181
 * </pre>
 */
@EnabledIfSystemProperty(named = "yhrm.keycloak.live.sso", matches = "https?://.+")
class KeycloakSsoFlowLiveTest {

    private static final String URL = System.getProperty("yhrm.keycloak.live.sso");
    private static final int PORT = Integer.getInteger("yhrm.keycloak.live.callback-port", 18099);
    /** How Keycloak reaches itself from inside its container (back-channel calls to the external realm). */
    private static final String INNER = System.getProperty("yhrm.keycloak.live.inner-url", "http://localhost:8080");
    private static final String REDIRECT = "http://localhost:5173/cb";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private static final String SFX = UUID.randomUUID().toString().substring(0, 8);
    private static final String EXT_REALM = "zt-ext-" + SFX;
    private static final String ALIAS = "zt-" + SFX;
    private static final String PASSWORD = "Zt-" + UUID.randomUUID();
    /** The Organization's e-mail domain and its broker (home-IdP discovery). */
    private static final String DOMAIN = "o" + SFX + ".test";
    private static final String ORG_ALIAS = "zo-" + SFX;
    private static String organization;

    private static HttpServer stub;
    private static final AtomicReference<String> answer = new AtomicReference<>();
    private static final AtomicReference<Integer> answerStatus = new AtomicReference<>(200);
    private static final List<JsonNode> calls = new ArrayList<>();
    private static final List<String> callers = new ArrayList<>();
    private static String linkedUser;

    @BeforeAll
    static void setUp() throws Exception {
        stub = HttpServer.create(new InetSocketAddress("0.0.0.0", PORT), 0);
        stub.createContext("/internal/keycloak/sso-link", ex -> {
            String auth = ex.getRequestHeaders().getFirst("Authorization");
            synchronized (calls) {
                calls.add(JSON.readTree(ex.getRequestBody().readAllBytes()));
                callers.add(auth == null ? "-" : claims(auth.substring("Bearer ".length())).path("azp").asString());
            }
            byte[] body = answer.get().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(answerStatus.get(), body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        stub.start();

        // the external IdP: a realm of the same Keycloak with one client and two people
        admin("POST", "/admin/realms", Map.of("realm", EXT_REALM, "enabled", true));
        admin("POST", "/admin/realms/" + EXT_REALM + "/clients", Map.of("clientId", "yhrm-sp", "enabled", true,
                "publicClient", false, "secret", "broker-secret", "standardFlowEnabled", true,
                "redirectUris", List.of(URL + "/realms/yourhrm/broker/*")));
        for (String who : List.of("lan", "nobody", "down")) {
            admin("POST", "/admin/realms/" + EXT_REALM + "/users", person(who, who + "." + SFX + "@ext.test"));
        }
        // the brokers as SsoService creates them: e-mail mapper, the yhrm link flow; the second one belongs to an
        // Organization and is chosen by the e-mail domain
        broker(ALIAS, Map.of());
        broker(ORG_ALIAS, Map.of("kc.org.domain", DOMAIN, "kc.org.broker.redirect.mode.email-matches", "true"));
        admin("POST", "/admin/realms/yourhrm/organizations", Map.of("name", "Zt org " + SFX, "alias", "zt-org-" + SFX,
                "enabled", true, "domains", List.of(Map.of("name", DOMAIN, "verified", true))));
        for (JsonNode o : admin("GET", "/admin/realms/yourhrm/organizations?search=" + enc("Zt org " + SFX), null)) {
            if (o.path("alias").asString().equals("zt-org-" + SFX)) {
                organization = o.path("id").asString();
            }
        }
        assertThat(organization).isNotNull();
        adminRaw("POST", "/admin/realms/yourhrm/organizations/" + organization + "/identity-providers",
                "\"" + ORG_ALIAS + "\"");
        admin("POST", "/admin/realms/" + EXT_REALM + "/users", person("orgmember", "member@" + DOMAIN));
        // the tenant's existing users
        admin("POST", "/admin/realms/yourhrm/users", person("lan", "lan." + SFX + "@ext.test"));
        linkedUser = userId("lan." + SFX + "@ext.test");
        Map<String, Object> ssoOnly = person("ssoonly", "ssoonly." + SFX + "@demo.local");
        ssoOnly.put("attributes", Map.of("yhrm_sso_only", List.of("true")));
        admin("POST", "/admin/realms/yourhrm/users", ssoOnly);
        admin("POST", "/admin/realms/yourhrm/users", person("plain", "plain." + SFX + "@demo.local"));
        admin("POST", "/admin/realms/yourhrm/users", person("orgmember", "member@" + DOMAIN));
        // a tenant user is a member of the tenant's Organization (IdentityProvider.ensureIdentity)
        adminRaw("POST", "/admin/realms/yourhrm/organizations/" + organization + "/members",
                "\"" + userId("member@" + DOMAIN) + "\"");
    }

    private static void broker(String alias, Map<String, String> extra) throws Exception {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("clientId", "yhrm-sp");
        config.put("clientSecret", "broker-secret");
        config.put("authorizationUrl", URL + "/realms/" + EXT_REALM + "/protocol/openid-connect/auth");
        config.put("tokenUrl", INNER + "/realms/" + EXT_REALM + "/protocol/openid-connect/token");
        config.put("jwksUrl", INNER + "/realms/" + EXT_REALM + "/protocol/openid-connect/certs");
        config.put("useJwksUrl", "true");
        config.put("validateSignature", "true");
        config.put("clientAuthMethod", "client_secret_post");
        config.put("defaultScope", "openid profile email");
        config.put("syncMode", "IMPORT");
        config.putAll(extra);
        admin("POST", "/admin/realms/yourhrm/identity-provider/instances", Map.of("alias", alias,
                "providerId", "oidc", "enabled", true, "trustEmail", false, "hideOnLogin", !extra.isEmpty(),
                "firstBrokerLoginFlowAlias", "yhrm sso link existing", "config", config));
        admin("POST", "/admin/realms/yourhrm/identity-provider/instances/" + alias + "/mappers", Map.of(
                "name", "yhrm-email", "identityProviderAlias", alias,
                "identityProviderMapper", "oidc-user-attribute-idp-mapper",
                "config", Map.of("syncMode", "INHERIT", "claim", "email", "user.attribute", "email")));
    }

    @AfterAll
    static void tearDown() throws Exception {
        if (stub != null) {
            stub.stop(0);
        }
        for (String email : List.of("lan", "ssoonly", "plain", "nobody", "down")) {
            String id = userIdOrNullQuietly(email + "." + SFX + (email.equals("ssoonly") || email.equals("plain")
                    ? "@demo.local" : "@ext.test"));
            if (id != null) {
                quietly("/admin/realms/yourhrm/users/" + id);
            }
        }
        String member = userIdOrNullQuietly("member@" + DOMAIN);
        if (member != null) {
            quietly("/admin/realms/yourhrm/users/" + member);
        }
        if (organization != null) {
            quietly("/admin/realms/yourhrm/organizations/" + organization);
        }
        quietly("/admin/realms/yourhrm/identity-provider/instances/" + ALIAS);
        quietly("/admin/realms/yourhrm/identity-provider/instances/" + ORG_ALIAS);
        quietly("/admin/realms/" + EXT_REALM);
    }

    @Test
    void theFirstSsoSignInLinksTheUserTheBackendNamesAndTheTokenNamesTheBroker() throws Exception {
        answerStatus.set(200);
        answer.set("{\"linked\":true,\"identityId\":\"" + linkedUser + "\"}");
        Browser b = new Browser();
        String code = b.ssoSignIn("lan." + SFX + "@ext.test").code();
        assertThat(code).as("signed in through the broker").isNotNull();

        JsonNode token = claims(b.exchange(code));
        // the session is the linked user's (sub needs the "basic" scope, which a realm made by REST may lack)
        JsonNode sessions = admin("GET", "/admin/realms/yourhrm/users/" + linkedUser + "/sessions", null);
        assertThat(sessions.findValuesAsString("id")).contains(token.path("sid").asString());
        assertThat(token.path("identity_provider").asString()).isEqualTo(ALIAS);        // (2)
        JsonNode links = admin("GET", "/admin/realms/yourhrm/users/" + linkedUser + "/federated-identity", null);
        assertThat(links.findValuesAsString("identityProvider")).containsExactly(ALIAS);

        JsonNode call = lastCall();
        assertThat(call.propertyNames()).containsExactlyInAnyOrder("brokerAlias", "claimType", "claimValue",
                "emailVerified");
        assertThat(call.path("brokerAlias").asString()).isEqualTo(ALIAS);
        assertThat(call.path("claimType").asString()).isEqualTo("EMAIL");
        assertThat(call.path("claimValue").asString()).isEqualTo("lan." + SFX + "@ext.test");
        assertThat(call.path("emailVerified").asBoolean()).isTrue();
        assertThat(lastCaller()).isEqualTo("yhrm-keycloak-callback");
    }

    /** BR-SAAS-040: the e-mail domain of an Organization sends the person to the Organization's IdP (no hint). */
    @Test
    void theOrganizationsDomainSendsThePersonToItsIdentityProvider() throws Exception {
        String member = userId("member@" + DOMAIN);
        answerStatus.set(200);
        answer.set("{\"linked\":true,\"identityId\":\"" + member + "\"}");
        Browser b = new Browser();
        Page first = b.follow(b.get(b.authUrl("")));
        Page idp = b.follow(b.post(formAction(first.body()), Map.of("username", "member@" + DOMAIN)));
        assertThat(idp.url()).as("redirected to the Organization IdP; first page: " + first.body().replaceAll("(?s)<script.*?</script>", "").replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ") + " then: " + idp.body().replaceAll("(?s)<script.*?</script>", "").replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ")).contains("/realms/" + EXT_REALM + "/");
        Page done = b.follow(b.post(formAction(idp.body()), Map.of("username", "member@" + DOMAIN,
                "password", PASSWORD)));
        assertThat(done.code()).isNotNull();
        assertThat(claims(b.exchange(done.code())).path("identity_provider").asString()).isEqualTo(ORG_ALIAS);
        assertThat(lastCall().path("brokerAlias").asString()).isEqualTo(ORG_ALIAS);
    }

    @Test
    void aRefusalOrAnUnreachableBackendNeverCreatesAUser() throws Exception {
        answerStatus.set(200);
        answer.set("{\"linked\":false,\"reason\":\"NO_MATCH\"}");
        Page refused = new Browser().ssoSignIn("nobody." + SFX + "@ext.test");
        assertThat(refused.code()).isNull();
        assertThat(refused.status()).isEqualTo(403);
        assertThat(refused.body()).containsAnyOf("chưa gắn với người dùng YourHRM", "not linked to a YourHRM user");
        assertThat(userIdOrNull("nobody." + SFX + "@ext.test")).as("no user created").isNull();

        answerStatus.set(500);                                                           // fail-closed
        answer.set("{}");
        Page down = new Browser().ssoSignIn("down." + SFX + "@ext.test");
        assertThat(down.code()).isNull();
        assertThat(down.body()).containsAnyOf("chưa hoàn tất được đăng nhập một lần",
                "cannot be completed right now");
        assertThat(userIdOrNull("down." + SFX + "@ext.test")).isNull();
    }

    @Test
    void anSsoOnlyUserIsRefusedThePasswordStep() throws Exception {
        Page plain = new Browser().usernameStep("plain." + SFX + "@demo.local");
        assertThat(plain.body()).contains("name=\"password\"");

        Page ssoOnly = new Browser().usernameStep("ssoonly." + SFX + "@demo.local");
        assertThat(ssoOnly.body()).doesNotContain("name=\"password\"");
        assertThat(ssoOnly.body()).containsAnyOf("yêu cầu đăng nhập bằng đăng nhập một lần",
                "signs you in through its single sign-on");
    }

    // ------------------------------------------------------------------ helpers

    record Page(int status, String url, String body, String code) {
    }

    /**
     * A browser: redirects followed by hand until the client's redirect URI; cookies kept by path (Keycloak sets them
     * Secure, which a browser sends to http://localhost but java.net.CookieManager does not).
     */
    static final class Browser {

        private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
        private final Map<String, String> cookies = new LinkedHashMap<>();      // "path|name" -> value
        private final String verifier = UUID.randomUUID() + "-" + UUID.randomUUID();

        Page ssoSignIn(String email) throws Exception {
            Page login = follow(get(authUrl("&kc_idp_hint=" + ALIAS)));
            assertThat(login.url()).contains("/realms/" + EXT_REALM + "/");
            return follow(post(formAction(login.body()), Map.of("username", email, "password", PASSWORD)));
        }

        Page usernameStep(String username) throws Exception {
            Page login = follow(get(authUrl("")));
            return follow(post(formAction(login.body()), Map.of("username", username)));
        }

        String exchange(String code) throws Exception {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(URL
                            + "/realms/yourhrm/protocol/openid-connect/token"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form(Map.of("grant_type", "authorization_code",
                            "client_id", "yourhrm-web", "code", code, "redirect_uri", REDIRECT,
                            "code_verifier", verifier)))).build(), HttpResponse.BodyHandlers.ofString());
            assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
            return JSON.readTree(r.body()).path("access_token").asString();
        }

        private String authUrl(String extra) throws Exception {
            String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
            return URL + "/realms/yourhrm/protocol/openid-connect/auth?client_id=yourhrm-web&response_type=code"
                    + "&scope=openid&redirect_uri=" + enc(REDIRECT) + "&code_challenge=" + challenge
                    + "&code_challenge_method=S256&state=s" + extra;
        }

        private HttpResponse<String> get(String url) throws Exception {
            return send(HttpRequest.newBuilder(URI.create(url)).GET());
        }

        private HttpResponse<String> post(String url, Map<String, String> fields) throws Exception {
            return send(HttpRequest.newBuilder(URI.create(url))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form(fields))));
        }

        private HttpResponse<String> send(HttpRequest.Builder rb) throws Exception {
            HttpRequest probe = rb.copy().build();
            String path = probe.uri().getPath();
            StringBuilder header = new StringBuilder();
            cookies.forEach((k, v) -> {
                String cookiePath = k.substring(0, k.indexOf('|'));
                if (path.startsWith(cookiePath)) {
                    header.append(header.isEmpty() ? "" : "; ").append(k.substring(k.indexOf('|') + 1)).append('=')
                            .append(v);
                }
            });
            if (!header.isEmpty()) {
                rb.header("Cookie", header.toString());
            }
            HttpResponse<String> r = http.send(rb.build(), HttpResponse.BodyHandlers.ofString());
            for (String c : r.headers().allValues("Set-Cookie")) {
                String[] parts = c.split(";");
                String nv = parts[0].strip();
                String cookiePath = "/";
                boolean expired = false;
                for (String a : parts) {
                    String t = a.strip();
                    if (t.regionMatches(true, 0, "Path=", 0, 5)) {
                        cookiePath = t.substring(5);
                    }
                    if (t.regionMatches(true, 0, "Max-Age=0", 0, 9) && t.length() == 9) {
                        expired = true;
                    }
                }
                String key = cookiePath + "|" + nv.substring(0, nv.indexOf('='));
                if (expired) {
                    cookies.remove(key);
                } else {
                    cookies.put(key, nv.substring(nv.indexOf('=') + 1));
                }
            }
            return r;
        }

        private Page follow(HttpResponse<String> r) throws Exception {
            for (int hops = 0; hops < 20; hops++) {
                if (r.statusCode() / 100 != 3) {
                    return new Page(r.statusCode(), r.uri().toString(), r.body(), null);
                }
                String location = r.headers().firstValue("Location").orElseThrow();
                URI next = r.uri().resolve(location);
                if (next.toString().startsWith(REDIRECT)) {
                    Matcher m = Pattern.compile("[?&]code=([^&]+)").matcher(next.getRawQuery());
                    return new Page(r.statusCode(), next.toString(), "", m.find() ? m.group(1) : null);
                }
                r = get(next.toString());
            }
            throw new IllegalStateException("too many redirects");
        }
    }

    private static String formAction(String html) {
        Matcher m = Pattern.compile("<form[^>]*action=\"([^\"]+)\"").matcher(html);
        assertThat(m.find()).as("a form on the page").isTrue();
        return m.group(1).replace("&amp;", "&");
    }

    private static Map<String, Object> person(String name, String email) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("username", email);
        p.put("email", email);
        p.put("emailVerified", true);
        p.put("firstName", name);
        p.put("lastName", "Live");
        p.put("enabled", true);
        p.put("credentials", List.of(Map.of("type", "password", "value", PASSWORD, "temporary", false)));
        return p;
    }

    private static String userId(String email) throws Exception {
        String id = userIdOrNull(email);
        assertThat(id).isNotNull();
        return id;
    }

    private static String userIdOrNull(String email) throws Exception {
        JsonNode found = admin("GET", "/admin/realms/yourhrm/users?exact=true&email=" + enc(email), null);
        return found.isArray() && !found.isEmpty() ? found.get(0).path("id").asString() : null;
    }

    private static String userIdOrNullQuietly(String email) {
        try {
            return userIdOrNull(email);
        } catch (Exception | AssertionError e) {
            return null;
        }
    }

    private static JsonNode lastCall() {
        synchronized (calls) {
            return calls.getLast();
        }
    }

    private static String lastCaller() {
        synchronized (calls) {
            return callers.getLast();
        }
    }

    private static void adminRaw(String method, String path, String json) throws Exception {
        HttpResponse<String> r = HTTP.send(HttpRequest.newBuilder(URI.create(URL + path))
                .header("Authorization", "Bearer " + adminToken()).header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(method + " " + path + ": " + r.body()).isLessThan(300);
    }

    private static String adminToken() throws Exception {
        HttpResponse<String> t = HTTP.send(HttpRequest.newBuilder(URI.create(URL
                        + "/realms/master/protocol/openid-connect/token"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(Map.of("grant_type", "password", "client_id",
                        "admin-cli", "username", System.getProperty("yhrm.keycloak.admin", "admin"), "password",
                        System.getProperty("yhrm.keycloak.admin-password", "admin_dev"))))).build(),
                HttpResponse.BodyHandlers.ofString());
        return JSON.readTree(t.body()).path("access_token").asString();
    }

    private static JsonNode admin(String method, String path, Object body) throws Exception {
        String token = adminToken();
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(URL + path)).header("Authorization",
                "Bearer " + token);
        if (body != null) {
            rb.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        } else {
            rb.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<String> r = HTTP.send(rb.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(method + " " + path + ": " + r.body()).isLessThan(300);
        return r.body().isBlank() ? JSON.createObjectNode() : JSON.readTree(r.body());
    }

    private static void quietly(String path) {
        try {
            admin("DELETE", path, null);
        } catch (Exception | AssertionError e) {
            // clean-up only
        }
    }

    private static JsonNode claims(String jwt) {
        return JSON.readTree(new String(Base64.getUrlDecoder().decode(jwt.split("\\.")[1]), StandardCharsets.UTF_8));
    }

    private static String form(Map<String, String> fields) {
        StringBuilder sb = new StringBuilder();
        fields.forEach((k, v) -> sb.append(sb.isEmpty() ? "" : "&").append(enc(k)).append('=').append(enc(v)));
        return sb.toString();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
