package vn.yourhrm.saas.internal.infra.identity;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import vn.yourhrm.saas.internal.application.identity.RealmTemplateSync;

/**
 * Keycloak admin-REST adapter of {@link RealmTemplateSync}. Reads the shared realm with its service account and
 * writes a dedicated realm with the realm-administration client ({@link KeycloakAdmin}).
 *
 * <p>What is synced, and in this order, so that a failure leaves the realm working and the fingerprint unchanged
 * (the next run retries):
 * <ol>
 *   <li>the user profile (unmanaged-attribute policy of SP-8, attributes);</li>
 *   <li>required actions (registered when missing, then enabled / default / priority / config);</li>
 *   <li>every custom top-level login flow, rebuilt under {@code <alias> ~<flow hash>} (subflows and execution configs
 *       carry the same suffix: aliases are unique per realm). A flow of the same content that is already bound is
 *       reused; an unbound leftover of an interrupted run is deleted and rebuilt;</li>
 *   <li>the login client: URLs, flow switches, attributes and protocol mappers, keeping the realm's fixed
 *       {@code tenant_id} mapper;</li>
 *   <li>one realm update: {@link #REALM_FIELDS}, {@link #REALM_ATTRIBUTES}, SMTP (the realm keeps its own password),
 *       the flow bindings and the fingerprint attribute {@link #FINGERPRINT_ATTRIBUTE};</li>
 *   <li>the copies of the custom flows that are no longer bound are deleted.</li>
 * </ol>
 * Deliberately never synced: password policy, brute-force and SSO session settings (the tenant's policy), display
 * name, users, keys, Organizations, identity providers.
 */
public class KeycloakRealmTemplateSync implements RealmTemplateSync {

    /** Realm attribute holding the fingerprint a dedicated realm was brought to. */
    static final String FINGERPRINT_ATTRIBUTE = "yhrm_template_fingerprint";
    /** Bumped when what is synced changes, so every realm is synced once more. */
    static final String FORMAT = "realm-sync/1";
    /** Between a template alias and its content hash; Keycloak refuses '@', '#' and '(' in flow aliases. */
    static final String COPY_SEPARATOR = " ~";

    /** Realm settings copied from the template (the tenant policy fields are absent on purpose). */
    static final List<String> REALM_FIELDS = List.of("loginTheme", "accountTheme", "adminTheme", "emailTheme",
            "internationalizationEnabled", "supportedLocales", "defaultLocale", "organizationsEnabled",
            "eventsEnabled", "eventsExpiration", "enabledEventTypes", "eventsListeners", "adminEventsEnabled",
            "adminEventsDetailsEnabled", "sslRequired", "registrationAllowed", "registrationEmailAsUsername",
            "rememberMe", "verifyEmail", "loginWithEmailAllowed", "duplicateEmailsAllowed", "resetPasswordAllowed",
            "editUsernameAllowed", "accessTokenLifespan", "accessCodeLifespanLogin",
            "actionTokenGeneratedByAdminLifespan", "actionTokenGeneratedByUserLifespan", "otpPolicyType",
            "otpPolicyAlgorithm", "otpPolicyDigits", "otpPolicyPeriod", "otpPolicyLookAheadWindow",
            "otpPolicyCodeReusable", "defaultSignatureAlgorithm", "browserSecurityHeaders");
    static final List<String> REALM_ATTRIBUTES = List.of("acr.loa.map");
    static final List<String> FLOW_BINDINGS = List.of("browserFlow", "registrationFlow", "directGrantFlow",
            "resetCredentialsFlow", "clientAuthenticationFlow", "dockerAuthenticationFlow", "firstBrokerLoginFlow");
    static final List<String> CLIENT_FIELDS = List.of("rootUrl", "baseUrl", "adminUrl", "redirectUris", "webOrigins",
            "standardFlowEnabled", "implicitFlowEnabled", "directAccessGrantsEnabled", "publicClient",
            "frontchannelLogout", "fullScopeAllowed", "attributes");
    private static final String MASKED = KeycloakIdentityProvisioning.MASKED;

    private final RestClient http;
    private final JsonMapper json;
    private final KeycloakAdmin admin;
    private final String loginClientId;

    KeycloakRealmTemplateSync(RestClient http, JsonMapper json, KeycloakAdmin admin, String loginClientId) {
        this.http = http;
        this.json = json;
        this.admin = admin;
        this.loginClientId = loginClientId;
    }

    // ------------------------------------------------------------------ template

    /** What is copied from the shared realm, read once per run. */
    record Template(ObjectNode realm, ObjectNode userProfile, List<ObjectNode> requiredActions,
            List<TemplateFlow> flows, ObjectNode client, List<ObjectNode> mappers, String fingerprint) {

        TemplateFlow flow(String alias) {
            return flows.stream().filter(f -> f.alias().equals(alias)).findFirst().orElse(null);
        }
    }

    /** A custom top-level flow: its executions in order, each with its subflow type and config. */
    record TemplateFlow(String alias, String providerId, String description, List<Step> steps, String hash) {

        String copyAlias() {
            return alias + COPY_SEPARATOR + hash;
        }
    }

    /**
     * One execution of a flow ({@code level} 0 = directly in the top-level flow). A subflow has {@code subflow}
     * true, its alias in {@code name}, its type ({@code basic-flow} / {@code form-flow}) and form provider.
     */
    record Step(int level, boolean subflow, String name, String providerId, String flowType, String description,
            String requirement, String configAlias, ObjectNode config) {
    }

    Template readTemplate() {
        ObjectNode realm = (ObjectNode) get(null, uri(null));
        ObjectNode profile = (ObjectNode) get(null, uri(null, "users", "profile"));
        List<ObjectNode> actions = new ArrayList<>();
        get(null, uri(null, "authentication", "required-actions")).forEach(a -> actions.add((ObjectNode) a));
        List<TemplateFlow> flows = new ArrayList<>();
        for (JsonNode f : get(null, uri(null, "authentication", "flows"))) {
            if (f.path("topLevel").asBoolean(false) && !f.path("builtIn").asBoolean(true)) {
                flows.add(readFlow(f));
            }
        }
        flows.sort(java.util.Comparator.comparing(TemplateFlow::alias));
        ObjectNode client = loginClient(null);
        List<ObjectNode> mappers = new ArrayList<>();
        if (client != null) {
            client.path("protocolMappers").forEach(m -> {
                if (!isTenantMapper(m)) {
                    mappers.add((ObjectNode) m);
                }
            });
            mappers.sort(java.util.Comparator.comparing(m -> m.path("name").asString("")));
        }
        return new Template(realm, profile, actions, flows, client, mappers,
                fingerprint(realm, profile, actions, flows, client, mappers));
    }

    private TemplateFlow readFlow(JsonNode flow) {
        String alias = flow.path("alias").asString();
        List<Step> steps = new ArrayList<>();
        for (JsonNode e : get(null, uri(null, "authentication", "flows", alias, "executions"))) {
            boolean sub = e.path("authenticationFlow").asBoolean(false);
            String flowType = null;
            String description = e.path("description").asString(null);
            if (sub) {
                JsonNode subflow = get(null, uri(null, "authentication", "flows", e.path("flowId").asString()));
                flowType = subflow.path("providerId").asString("basic-flow");
                description = subflow.path("description").asString(null);
            }
            String configAlias = null;
            ObjectNode config = null;
            String configId = e.path("authenticationConfig").asString(null);
            if (configId != null && !configId.isBlank()) {
                JsonNode c = get(null, uri(null, "authentication", "config", configId));
                configAlias = c.path("alias").asString(null);
                config = c.get("config") instanceof ObjectNode o ? o : json.createObjectNode();
            }
            steps.add(new Step(e.path("level").asInt(), sub, sub ? e.path("displayName").asString() : null,
                    e.path("providerId").asString(null), flowType, description, e.path("requirement").asString(),
                    configAlias, config));
        }
        String providerId = flow.path("providerId").asString("basic-flow");
        String desc = flow.path("description").asString(null);
        return new TemplateFlow(alias, providerId, desc, steps, hash(flowTree(providerId, desc, steps)).substring(0, 8));
    }

    private ObjectNode flowTree(String providerId, String description, List<Step> steps) {
        ObjectNode n = json.createObjectNode();
        n.put("providerId", providerId);
        n.put("description", description);
        ArrayNode a = n.putArray("steps");
        for (Step s : steps) {
            ObjectNode e = a.addObject();
            e.put("level", s.level());
            e.put("subflow", s.subflow());
            e.put("name", s.name());
            e.put("providerId", s.providerId());
            e.put("flowType", s.flowType());
            e.put("description", s.description());
            e.put("requirement", s.requirement());
            e.put("configAlias", s.configAlias());
            e.set("config", s.config());
        }
        return n;
    }

    String fingerprint(ObjectNode realm, ObjectNode profile, List<ObjectNode> actions, List<TemplateFlow> flows,
            ObjectNode client, List<ObjectNode> mappers) {
        ObjectNode f = json.createObjectNode();
        f.put("format", FORMAT);
        ObjectNode r = f.putObject("realm");
        for (String field : REALM_FIELDS) {
            if (realm.has(field)) {
                r.set(field, realm.get(field));
            }
        }
        ObjectNode attrs = f.putObject("attributes");
        for (String a : REALM_ATTRIBUTES) {
            if (realm.path("attributes").has(a)) {
                attrs.set(a, realm.path("attributes").get(a));
            }
        }
        if (realm.get("smtpServer") instanceof ObjectNode smtp) {
            ObjectNode s = smtp.deepCopy();
            s.remove("password");
            f.set("smtp", s);
        }
        ObjectNode bindings = f.putObject("bindings");
        for (String b : FLOW_BINDINGS) {
            bindings.put(b, realm.path(b).asString(null));
        }
        f.set("userProfile", profile);
        ArrayNode ra = f.putArray("requiredActions");
        actions.stream().map(a -> {
            ObjectNode c = a.deepCopy();
            c.remove("name");
            return c;
        }).sorted(java.util.Comparator.comparing(a -> a.path("alias").asString(""))).forEach(ra::add);
        ObjectNode fl = f.putObject("flows");
        flows.forEach(t -> fl.put(t.alias(), t.hash()));
        if (client != null) {
            ObjectNode c = f.putObject("client");
            for (String field : CLIENT_FIELDS) {
                if (client.has(field)) {
                    c.set(field, client.get(field));
                }
            }
            ArrayNode m = c.putArray("mappers");
            mappers.forEach(x -> m.add(mapperContent(x)));
        }
        return hash(f);
    }

    // ------------------------------------------------------------------ RealmTemplateSync

    @Override
    public String templateFingerprint() {
        return readTemplate().fingerprint();
    }

    @Override
    public RealmState state(String realm) {
        requireDedicated(realm);
        try {
            JsonNode rep = get(realm, uri(realm));
            JsonNode applied = rep.path("attributes").path(FINGERPRINT_ATTRIBUTE);
            return new RealmState(true, applied.isString() ? applied.asString() : null);
        } catch (KeycloakIdentityProvider.IdentityProviderException e) {
            if (e.status() == HttpStatus.NOT_FOUND.value()) {
                return new RealmState(false, null);
            }
            throw e;
        }
    }

    @Override
    public String apply(String realm) {
        requireDedicated(realm);
        Template t = readTemplate();

        send(realm, HttpMethod.PUT, uri(realm, "users", "profile"), t.userProfile());
        syncRequiredActions(realm, t);

        ObjectNode target = (ObjectNode) get(realm, uri(realm));
        Map<String, String> bound = new HashMap<>();
        for (String b : FLOW_BINDINGS) {
            bound.put(b, target.path(b).asString(null));
        }
        Set<String> existing = new HashSet<>();
        get(realm, uri(realm, "authentication", "flows")).forEach(f -> existing.add(f.path("alias").asString()));
        for (TemplateFlow f : t.flows()) {
            String copy = f.copyAlias();
            if (existing.contains(copy) && bound.containsValue(copy)) {
                continue;                                    // same content, in use: nothing to build
            }
            if (existing.contains(copy)) {
                deleteFlow(realm, copy);                     // an unbound leftover of an interrupted run
            }
            buildFlow(realm, f);
        }

        syncClient(realm, t);

        target = (ObjectNode) get(realm, uri(realm));
        for (String field : REALM_FIELDS) {
            if (t.realm().has(field)) {
                target.set(field, t.realm().get(field));
            }
        }
        ObjectNode attrs = target.get("attributes") instanceof ObjectNode a ? a : target.putObject("attributes");
        for (String a : REALM_ATTRIBUTES) {
            if (t.realm().path("attributes").has(a)) {
                attrs.set(a, t.realm().path("attributes").get(a));
            }
        }
        attrs.put(FINGERPRINT_ATTRIBUTE, t.fingerprint());
        if (t.realm().get("smtpServer") instanceof ObjectNode smtp) {
            ObjectNode s = smtp.deepCopy();
            boolean hasPassword = target.path("smtpServer").path("password").asString("").length() > 0;
            if (hasPassword) {
                s.put("password", MASKED);                   // Keycloak keeps the realm's own password
            } else {
                s.remove("password");
            }
            target.set("smtpServer", s);
        }
        for (String b : FLOW_BINDINGS) {
            String alias = t.realm().path(b).asString(null);
            if (alias != null) {
                TemplateFlow custom = t.flow(alias);
                target.put(b, custom == null ? alias : custom.copyAlias());
            }
        }
        send(realm, HttpMethod.PUT, uri(realm), target);

        Set<String> nowBound = new HashSet<>();
        for (String b : FLOW_BINDINGS) {
            nowBound.add(target.path(b).asString(null));
        }
        Set<String> keep = new HashSet<>();
        t.flows().forEach(f -> keep.add(f.copyAlias()));
        for (JsonNode f : get(realm, uri(realm, "authentication", "flows"))) {
            String alias = f.path("alias").asString();
            if (f.path("builtIn").asBoolean(true) || keep.contains(alias) || nowBound.contains(alias)) {
                continue;
            }
            for (TemplateFlow tf : t.flows()) {
                if (alias.equals(tf.alias()) || alias.startsWith(tf.alias() + COPY_SEPARATOR)) {
                    deleteFlow(realm, alias);                // an older copy of a template flow
                    break;
                }
            }
        }
        return t.fingerprint();
    }

    // ------------------------------------------------------------------ parts

    private void syncRequiredActions(String realm, Template t) {
        Set<String> registered = new HashSet<>();
        get(realm, uri(realm, "authentication", "required-actions"))
                .forEach(a -> registered.add(a.path("alias").asString()));
        for (ObjectNode a : t.requiredActions()) {
            String alias = a.path("alias").asString();
            if (!registered.contains(alias)) {
                ObjectNode reg = json.createObjectNode();
                reg.put("providerId", a.path("providerId").asString(alias));
                reg.put("name", a.path("name").asString(alias));
                send(realm, HttpMethod.POST, uri(realm, "authentication", "register-required-action"), reg);
            }
            send(realm, HttpMethod.PUT, uri(realm, "authentication", "required-actions", alias), a);
        }
    }

    private void buildFlow(String realm, TemplateFlow f) {
        String suffix = COPY_SEPARATOR + f.hash();
        String top = f.copyAlias();
        ObjectNode flow = json.createObjectNode();
        flow.put("alias", top);
        flow.put("providerId", f.providerId());
        flow.put("topLevel", true);
        flow.put("builtIn", false);
        flow.put("description", f.description());
        send(realm, HttpMethod.POST, uri(realm, "authentication", "flows"), flow);

        Map<Integer, String> parentAt = new HashMap<>();
        parentAt.put(0, top);
        for (Step s : f.steps()) {
            String parent = parentAt.get(s.level());
            if (s.subflow()) {
                String sub = s.name() + suffix;
                ObjectNode add = json.createObjectNode();
                add.put("alias", sub);
                add.put("type", s.flowType() == null ? "basic-flow" : s.flowType());
                add.put("provider", s.providerId() == null ? "registration-page-form" : s.providerId());
                add.put("description", s.description() == null ? "" : s.description());
                send(realm, HttpMethod.POST, uri(realm, "authentication", "flows", parent, "executions", "flow"), add);
                parentAt.put(s.level() + 1, sub);
            } else {
                ObjectNode add = json.createObjectNode();
                add.put("provider", s.providerId());
                send(realm, HttpMethod.POST, uri(realm, "authentication", "flows", parent, "executions", "execution"),
                        add);
            }
            ObjectNode added = lastChild(realm, parent);
            added.put("requirement", s.requirement());
            send(realm, HttpMethod.PUT, uri(realm, "authentication", "flows", parent, "executions"), added);
            if (s.config() != null) {
                ObjectNode cfg = json.createObjectNode();
                cfg.put("alias", (s.configAlias() == null ? "config" : s.configAlias()) + suffix);
                cfg.set("config", s.config());
                send(realm, HttpMethod.POST, uri(realm, "authentication", "executions",
                        added.path("id").asString(), "config"), cfg);
            }
        }
    }

    /** The execution just appended to {@code parent}: its last direct child. */
    private ObjectNode lastChild(String realm, String parent) {
        ObjectNode last = null;
        for (JsonNode e : get(realm, uri(realm, "authentication", "flows", parent, "executions"))) {
            if (e.path("level").asInt() == 0) {
                last = (ObjectNode) e;
            }
        }
        if (last == null) {
            throw new IllegalStateException("Flow " + parent + " of realm " + realm + " has no execution");
        }
        return last;
    }

    private void deleteFlow(String realm, String alias) {
        for (JsonNode f : get(realm, uri(realm, "authentication", "flows"))) {
            if (alias.equals(f.path("alias").asString())) {
                send(realm, HttpMethod.DELETE, uri(realm, "authentication", "flows", f.path("id").asString()), null);
            }
        }
    }

    private void syncClient(String realm, Template t) {
        if (t.client() == null) {
            return;
        }
        ObjectNode target = loginClient(realm);
        if (target == null) {
            throw new IllegalStateException("Realm " + realm + " has no client " + loginClientId);
        }
        String id = target.path("id").asString();
        JsonNode mapped = target.remove("protocolMappers");
        for (String field : CLIENT_FIELDS) {
            if (t.client().has(field)) {
                target.set(field, t.client().get(field));
            }
        }
        send(realm, HttpMethod.PUT, uri(realm, "clients", id), target);

        Map<String, JsonNode> current = new TreeMap<>();
        if (mapped != null) {
            mapped.forEach(m -> {
                if (!isTenantMapper(m)) {
                    current.put(m.path("name").asString(), m);
                }
            });
        }
        Set<String> wanted = new HashSet<>();
        for (ObjectNode m : t.mappers()) {
            String name = m.path("name").asString();
            wanted.add(name);
            ObjectNode body = mapperContent(m);
            JsonNode have = current.get(name);
            if (have == null) {
                send(realm, HttpMethod.POST, uri(realm, "clients", id, "protocol-mappers", "models"), body);
            } else if (!canonical(mapperContent(have)).equals(canonical(body))) {
                body.put("id", have.path("id").asString());
                send(realm, HttpMethod.PUT, uri(realm, "clients", id, "protocol-mappers", "models",
                        have.path("id").asString()), body);
            }
        }
        for (Map.Entry<String, JsonNode> e : current.entrySet()) {
            if (!wanted.contains(e.getKey())) {
                send(realm, HttpMethod.DELETE, uri(realm, "clients", id, "protocol-mappers", "models",
                        e.getValue().path("id").asString()), null);
            }
        }
    }

    private ObjectNode loginClient(String realm) {
        JsonNode found = get(realm, UriComponentsBuilder.fromUri(uri(realm, "clients"))
                .queryParam("clientId", loginClientId).build().toUri());
        return found.isArray() && !found.isEmpty() ? (ObjectNode) found.get(0) : null;
    }

    private ObjectNode mapperContent(JsonNode m) {
        ObjectNode c = json.createObjectNode();
        for (String f : List.of("name", "protocol", "protocolMapper", "consentRequired", "config")) {
            if (m.has(f)) {
                c.set(f, m.get(f));
            }
        }
        return c;
    }

    private static boolean isTenantMapper(JsonNode m) {
        String claim = m.path("config").path("claim.name").asString("");
        return KeycloakIdentityProvisioning.TENANT_CLAIM.equals(claim) || "tid".equals(claim);
    }

    private static void requireDedicated(String realm) {
        if (!KeycloakAdmin.isDedicated(realm)) {
            throw new IllegalArgumentException("Only a dedicated tenant realm is synced: " + realm);
        }
    }

    // ------------------------------------------------------------------ hashing

    /** Deterministic JSON: object keys sorted at every level. */
    String canonical(JsonNode node) {
        return json.writeValueAsString(sorted(node));
    }

    private Object sorted(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isObject()) {
            Map<String, Object> m = new TreeMap<>();
            node.properties().forEach(e -> m.put(e.getKey(), sorted(e.getValue())));
            return m;
        }
        if (node.isArray()) {
            List<Object> l = new ArrayList<>();
            node.forEach(x -> l.add(sorted(x)));
            return l;
        }
        return node;
    }

    String hash(JsonNode node) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(canonical(node).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ plumbing

    private URI uri(String realm, String... segments) {
        return UriComponentsBuilder.fromUriString(admin.url(realm, "")).pathSegment(segments).encode().build()
                .toUri();
    }

    private JsonNode get(String realm, URI uri) {
        return call(realm, () -> {
            try {
                String body = http.get().uri(uri).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm))
                        .accept(MediaType.APPLICATION_JSON).retrieve().body(String.class);
                return body == null || body.isBlank() ? json.createObjectNode() : json.readTree(body);
            } catch (RestClientResponseException e) {
                throw KeycloakIdentityProvider.IdentityProviderException.of("GET " + uri.getPath(), e);
            }
        });
    }

    private void send(String realm, HttpMethod method, URI uri, JsonNode body) {
        call(realm, () -> {
            try {
                RestClient.RequestBodySpec spec = http.method(method).uri(uri)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm));
                if (body != null) {
                    spec.contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(body));
                }
                spec.retrieve().toBodilessEntity();
                return null;
            } catch (RestClientResponseException e) {
                throw KeycloakIdentityProvider.IdentityProviderException.of(method + " " + uri.getPath(), e);
            }
        });
    }

    /** A 403 in a dedicated realm is retried once with a new token (it may predate the realm, see KeycloakAdmin). */
    private <T> T call(String realm, Supplier<T> op) {
        try {
            return op.get();
        } catch (KeycloakIdentityProvider.IdentityProviderException e) {
            if (e.status() != HttpStatus.FORBIDDEN.value() || !KeycloakAdmin.isDedicated(realm)) {
                throw e;
            }
            admin.refreshRealmAdminToken();
            return op.get();
        }
    }
}
