package vn.yourhrm.saas.internal.infra.identity;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import vn.yourhrm.saas.internal.domain.identity.IdentityPolicy;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.tenancy.TenantRealms;

/**
 * Keycloak admin-REST adapter of {@link IdentityProvider} (ADR-0005: Keycloak 26, one Keycloak Organization per
 * tenant, found by its attribute {@code yhrm_tenant_id}). A SHARED tenant lives in the shared realm (default
 * {@code yourhrm}); a DEDICATED tenant in its own realm {@code yhrm-t-<slug>} (SP-8 decision c,
 * {@code saas.tenant.identity_realm}, resolved through {@link TenantRealms}). Calls that name only an identity act
 * in the realm of the bound tenant ({@link TenantContext}); without one, in the shared realm.
 *
 * <p>Per-identity state SaaS controls lives in user attributes read by the login flows: {@code yhrm_login_mode}
 * (PASSWORD | EMAIL_OTP, OD-8) and {@code yhrm_mfa_required} (conditional OTP, BR-SAAS-039). The tenant policy goes,
 * for a tenant of the shared realm, into Organization attributes ({@code yhrm_password_policy} in Keycloak policy
 * syntax, lockout and session limits) that Keycloak does not enforce: the shared realm's own settings are the
 * platform floor (SP-8 option a). For a DEDICATED tenant it goes straight into its realm's password policy,
 * brute-force and SSO session settings, which Keycloak enforces.
 *
 * <p>Never logs an e-mail address, a token or a response body.
 */
public class KeycloakIdentityProvider implements IdentityProvider {

    static final String ATTR_TENANT = "yhrm_tenant_id";
    static final String ATTR_LOGIN_MODE = "yhrm_login_mode";
    static final String ATTR_MFA_REQUIRED = "yhrm_mfa_required";
    static final String CONFIGURE_TOTP = "CONFIGURE_TOTP";
    static final String UPDATE_PASSWORD = "UPDATE_PASSWORD";
    static final String VERIFY_EMAIL = "VERIFY_EMAIL";
    private static final int PAGE = 100;

    private final RestClient http;
    private final JsonMapper json;
    private final KeycloakAdmin admin;
    private final TenantRealms realms;
    private final String webClientId;
    private final String breachedListFile;
    /** tenant → Organization id (in the tenant's realm; neither ever changes). */
    private final Map<UUID, String> organizations = new ConcurrentHashMap<>();

    public KeycloakIdentityProvider(String baseUrl, String realm, String clientId, String clientSecret,
            String realmAdminRealm, String realmAdminClientId, String realmAdminSecret, String webClientId,
            String breachedListFile, TenantRealms realms, Duration timeout, JsonMapper json) {
        this(RestClient.builder().requestFactory(requestFactory(timeout)), baseUrl, realm, clientId, clientSecret,
                realmAdminRealm, realmAdminClientId, realmAdminSecret, webClientId, breachedListFile, realms, json);
    }

    /** For tests: a builder bound to a mock server. */
    KeycloakIdentityProvider(RestClient.Builder builder, String baseUrl, String realm, String clientId,
            String clientSecret, String realmAdminRealm, String realmAdminClientId, String realmAdminSecret,
            String webClientId, String breachedListFile, TenantRealms realms, JsonMapper json) {
        this.http = builder.build();
        this.json = json;
        this.admin = new KeycloakAdmin(http, json, baseUrl, realm, realm, clientId, clientSecret, realmAdminRealm,
                realmAdminClientId, realmAdminSecret);
        this.realms = realms;
        this.webClientId = webClientId;
        this.breachedListFile = breachedListFile;
    }

    private static JdkClientHttpRequestFactory requestFactory(Duration timeout) {
        JdkClientHttpRequestFactory f = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(timeout).build());
        f.setReadTimeout(timeout);
        return f;
    }

    // ------------------------------------------------------------------ users

    @Override
    public UUID ensureIdentity(UUID tenantId, NewIdentity identity) {
        String realm = realmOf(tenantId);
        String org = organization(tenantId);
        UUID id = findByUsername(realm, identity.username()).orElseGet(() -> create(realm, identity));
        try {
            send(realm, http.post().uri(admin.url(realm, "/organizations/" + org + "/members"))
                    .contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(id.toString())));
        } catch (IdentityProviderException e) {
            if (e.status() != HttpStatus.CONFLICT.value()) {         // 409 = already a member
                throw e;
            }
        }
        return id;
    }

    private Optional<UUID> findByUsername(String realm, String username) {
        JsonNode found = getJson(realm, UriComponentsBuilder.fromUriString(admin.url(realm, "/users"))
                .queryParam("username", username).queryParam("exact", true).encode().build().toUri());
        for (JsonNode u : found) {
            if (username.equalsIgnoreCase(u.path("username").asString())) {
                return Optional.of(UUID.fromString(u.path("id").asString()));
            }
        }
        return Optional.empty();
    }

    private UUID create(String realm, NewIdentity identity) {
        ObjectNode rep = json.createObjectNode();
        rep.put("username", identity.username());
        rep.put("email", identity.email());
        rep.put("enabled", true);
        rep.put("emailVerified", false);
        if (identity.displayName() != null) {
            rep.put("firstName", identity.displayName());
        }
        ObjectNode attrs = rep.putObject("attributes");
        attrs.putArray(ATTR_LOGIN_MODE).add(LoginMode.PASSWORD.name());
        if (identity.locale() != null) {
            attrs.putArray("locale").add(identity.locale().substring(0, 2));
        }
        try {
            URI location = http.post().uri(admin.url(realm, "/users"))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm))
                    .contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(rep)).retrieve().toBodilessEntity().getHeaders().getLocation();
            if (location == null) {
                throw new IdentityProviderException(0, "Keycloak created the user without a Location header");
            }
            String path = location.getPath();
            return UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
        } catch (RestClientResponseException e) {
            throw IdentityProviderException.of("create user", e);
        }
    }

    @Override
    public Optional<IdentityState> state(UUID identityId) {
        String realm = currentRealm();
        JsonNode user;
        try {
            user = getJson(realm, URI.create(admin.url(realm, "/users/" + identityId)));
        } catch (IdentityProviderException e) {
            if (e.status() == HttpStatus.NOT_FOUND.value()) {
                return Optional.empty();
            }
            throw e;
        }
        Set<String> types = credentialTypes(realm, identityId);
        int sessions = getJson(realm, URI.create(admin.url(realm, "/users/" + identityId + "/sessions"))).size();
        return Optional.of(new IdentityState(identityId, user.path("enabled").asBoolean(false),
                user.path("emailVerified").asBoolean(false), types.contains("password"), types.contains("otp"),
                "true".equals(attribute(user, ATTR_MFA_REQUIRED)),
                "EMAIL_OTP".equals(attribute(user, ATTR_LOGIN_MODE)) ? LoginMode.EMAIL_OTP : LoginMode.PASSWORD,
                sessions));
    }

    @Override
    public void setEnabled(UUID identityId, boolean enabled) {
        updateUser(currentRealm(), identityId, u -> u.put("enabled", enabled));
        if (!enabled) {
            logout(identityId);
        }
    }

    @Override
    public void switchToEmailOtp(UUID identityId, String personalEmail) {
        String realm = currentRealm();
        updateUser(realm, identityId, u -> {
            u.put("email", personalEmail);
            u.put("emailVerified", true);
            u.put("enabled", true);
            setAttribute(u, ATTR_LOGIN_MODE, LoginMode.EMAIL_OTP.name());
            setAttribute(u, ATTR_MFA_REQUIRED, "false");
            removeRequiredAction(u, CONFIGURE_TOTP);
            removeRequiredAction(u, UPDATE_PASSWORD);
        });
        deleteCredentials(realm, identityId, "password");
        logout(identityId);
    }

    @Override
    public void restorePasswordLogin(UUID identityId, String workEmail) {
        String realm = currentRealm();
        boolean hasPassword = credentialTypes(realm, identityId).contains("password");
        updateUser(realm, identityId, u -> {
            if (workEmail != null) {
                u.put("email", workEmail);
            }
            u.put("enabled", true);
            setAttribute(u, ATTR_LOGIN_MODE, LoginMode.PASSWORD.name());
            if (!hasPassword) {
                addRequiredAction(u, UPDATE_PASSWORD);
            }
        });
    }

    @Override
    public void sendActivation(UUID identityId, Duration lifespan, String locale) {
        String realm = currentRealm();
        URI uri = UriComponentsBuilder.fromUriString(admin.url(realm, "/users/" + identityId + "/execute-actions-email"))
                .queryParam("lifespan", lifespan.toSeconds()).queryParam("client_id", webClientId)
                .encode().build().toUri();
        send(realm, http.put().uri(uri).contentType(MediaType.APPLICATION_JSON)
                .body(json.writeValueAsString(List.of(VERIFY_EMAIL, UPDATE_PASSWORD))));
    }

    @Override
    public void setMfaRequired(UUID identityId, boolean required) {
        String realm = currentRealm();
        boolean enrolled = credentialTypes(realm, identityId).contains("otp");
        updateUser(realm, identityId, u -> {
            setAttribute(u, ATTR_MFA_REQUIRED, String.valueOf(required));
            if (required && !enrolled) {
                addRequiredAction(u, CONFIGURE_TOTP);
            } else if (!required) {
                removeRequiredAction(u, CONFIGURE_TOTP);
            }
        });
    }

    @Override
    public void resetMfa(UUID identityId) {
        String realm = currentRealm();
        deleteCredentials(realm, identityId, "otp");
        updateUser(realm, identityId, u -> {
            if ("true".equals(attribute(u, ATTR_MFA_REQUIRED))) {
                addRequiredAction(u, CONFIGURE_TOTP);
            }
        });
    }

    // ------------------------------------------------------------------ sessions

    @Override
    public int logout(UUID identityId) {
        String realm = currentRealm();
        int sessions = getJson(realm, URI.create(admin.url(realm, "/users/" + identityId + "/sessions"))).size();
        send(realm, http.post().uri(admin.url(realm, "/users/" + identityId + "/logout")));
        return sessions;
    }

    @Override
    public List<UserSession> sessions(UUID identityId) {
        String realm = currentRealm();
        List<UserSession> out = new ArrayList<>();
        for (JsonNode n : getJson(realm, URI.create(admin.url(realm, "/users/" + identityId + "/sessions")))) {
            List<String> clients = new ArrayList<>();
            n.path("clients").properties().forEach(e -> clients.add(e.getValue().asString()));
            out.add(new UserSession(n.path("id").asString(), n.path("ipAddress").asString(null),
                    epochMillis(n.path("start")), epochMillis(n.path("lastAccess")), List.copyOf(clients)));
        }
        out.sort(java.util.Comparator.comparing(UserSession::started,
                java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder())));
        return out;
    }

    @Override
    public boolean endSession(UUID identityId, String sessionId) {
        boolean mine = sessions(identityId).stream().anyMatch(x -> x.id().equals(sessionId));
        if (mine) {
            String realm = currentRealm();
            send(realm, http.delete().uri(admin.url(realm, "/sessions/" + sessionId)));
        }
        return mine;
    }

    private static Instant epochMillis(JsonNode n) {
        return n.isNumber() ? Instant.ofEpochMilli(n.asLong()) : null;
    }

    @Override
    public int logoutTenant(UUID tenantId) {
        String realm = realmOf(tenantId);
        List<UUID> members = members(realm, organization(tenantId));
        for (UUID m : members) {
            send(realm, http.post().uri(admin.url(realm, "/users/" + m + "/logout")));
        }
        return members.size();
    }

    // ------------------------------------------------------------------ policy

    @Override
    public void applyPolicy(UUID tenantId, IdentityPolicy policy) {
        String realm = realmOf(tenantId);
        if (KeycloakAdmin.isDedicated(realm)) {         // the tenant's own realm: Keycloak enforces it
            send(realm, http.put().uri(URI.create(admin.url(realm, ""))).contentType(MediaType.APPLICATION_JSON)
                    .body(json.writeValueAsString(realmPolicy(json.createObjectNode(), policy, breachedListFile))));
            return;
        }
        String org = organization(tenantId);
        ObjectNode rep = (ObjectNode) getJson(realm, URI.create(admin.url(realm, "/organizations/" + org)));
        for (Map.Entry<String, String> a : organizationAttributes(policy, breachedListFile).entrySet()) {
            setAttribute(rep, a.getKey(), a.getValue());
        }
        send(realm, http.put().uri(admin.url(realm, "/organizations/" + org)).contentType(MediaType.APPLICATION_JSON)
                .body(json.writeValueAsString(rep)));
    }

    /** The tenant policy as the realm settings of a dedicated realm (US-SAAS-022, SP-8 decision c). */
    static ObjectNode realmPolicy(ObjectNode rep, IdentityPolicy policy, String breachedListFile) {
        rep.put("passwordPolicy", passwordPolicy(policy, breachedListFile));
        rep.put("bruteForceProtected", true);
        rep.put("permanentLockout", false);
        rep.put("failureFactor", policy.lockoutMaxFailures());
        rep.put("waitIncrementSeconds", policy.lockoutMinutes() * 60);
        rep.put("maxFailureWaitSeconds", policy.lockoutMinutes() * 60);
        rep.put("ssoSessionIdleTimeout", policy.sessionIdleMinutes() * 60);
        rep.put("ssoSessionMaxLifespan", policy.sessionMaxHours() * 3600);
        return rep;
    }

    /** The tenant policy in Keycloak password-policy syntax (US-SAAS-022). */
    static String passwordPolicy(IdentityPolicy p, String breachedListFile) {
        List<String> parts = new ArrayList<>();
        parts.add("length(" + p.passwordMinLength() + ")");
        if (p.passwordMinUpper() > 0) {
            parts.add("upperCase(" + p.passwordMinUpper() + ")");
        }
        if (p.passwordMinLower() > 0) {
            parts.add("lowerCase(" + p.passwordMinLower() + ")");
        }
        if (p.passwordMinDigits() > 0) {
            parts.add("digits(" + p.passwordMinDigits() + ")");
        }
        if (p.passwordMinSpecial() > 0) {
            parts.add("specialChars(" + p.passwordMinSpecial() + ")");
        }
        if (p.passwordHistory() > 0) {
            parts.add("passwordHistory(" + p.passwordHistory() + ")");
        }
        parts.add("notUsername");
        parts.add("notEmail");
        if (p.passwordMaxAgeDays() != null) {
            parts.add("forceExpiredPasswordChange(" + p.passwordMaxAgeDays() + ")");
        }
        if (p.passwordBreachedCheck() && breachedListFile != null && !breachedListFile.isBlank()) {
            parts.add("passwordBlacklist(" + breachedListFile + ")");
        }
        return String.join(" and ", parts);
    }

    /** Organization attributes the realm's flows read in the shared realm (SP-8). */
    static Map<String, String> organizationAttributes(IdentityPolicy p, String breachedListFile) {
        Map<String, String> a = new java.util.LinkedHashMap<>();
        a.put("yhrm_password_policy", passwordPolicy(p, breachedListFile));
        a.put("yhrm_lockout_max_failures", String.valueOf(p.lockoutMaxFailures()));
        a.put("yhrm_lockout_seconds", String.valueOf(p.lockoutMinutes() * 60));
        a.put("yhrm_session_idle_seconds", String.valueOf(p.sessionIdleMinutes() * 60));
        a.put("yhrm_session_max_seconds", String.valueOf(p.sessionMaxHours() * 3600));
        a.put("yhrm_session_max_concurrent",
                p.sessionMaxConcurrent() == null ? "0" : String.valueOf(p.sessionMaxConcurrent()));
        a.put("yhrm_mfa_email_otp_allowed", String.valueOf(p.mfaEmailOtpAllowed()));
        return a;
    }

    // ------------------------------------------------------------------ events

    @Override
    public List<SecurityEvent> securityEvents(UUID tenantId, Instant from, Instant to, int max) {
        String realm = realmOf(tenantId);
        Set<UUID> members = new HashSet<>(members(realm, organization(tenantId)));
        List<SecurityEvent> out = new ArrayList<>();
        int first = 0;
        int scanned = 0;
        while (out.size() < max && scanned < 20_000) {
            JsonNode page = getJson(realm, UriComponentsBuilder.fromUriString(admin.url(realm, "/events"))
                    .queryParam("dateFrom", LocalDate.ofInstant(from, ZoneOffset.UTC))
                    .queryParam("dateTo", LocalDate.ofInstant(to, ZoneOffset.UTC))
                    .queryParam("first", first).queryParam("max", PAGE).encode().build().toUri());
            if (page.isEmpty()) {
                break;
            }
            for (JsonNode e : page) {
                Instant at = Instant.ofEpochMilli(e.path("time").asLong());
                String user = e.path("userId").asString(null);
                if (user == null || at.isBefore(from) || !at.isBefore(to)) {
                    continue;
                }
                UUID id = UUID.fromString(user);
                if (members.contains(id) && out.size() < max) {
                    out.add(new SecurityEvent(at, normalise(e), id, e.path("error").asString(null),
                            e.path("ipAddress").asString(null)));
                }
            }
            scanned += page.size();
            first += PAGE;
        }
        return out;
    }

    static String normalise(JsonNode e) {
        String type = e.path("type").asString("");
        String error = e.path("error").asString("");
        String credential = e.path("details").path("credential_type").asString("");
        return switch (type) {
            case "LOGIN" -> "LOGIN";
            case "LOGIN_ERROR" -> "user_temporarily_disabled".equals(error) || "user_disabled".equals(error)
                    ? "LOCKOUT" : "LOGIN_ERROR";
            case "LOGOUT" -> "LOGOUT";
            case "UPDATE_PASSWORD", "RESET_PASSWORD" -> "PASSWORD_CHANGED";
            case "UPDATE_TOTP" -> "MFA_ENROLLED";
            case "REMOVE_TOTP" -> "MFA_REMOVED";
            case "UPDATE_CREDENTIAL" -> "otp".equals(credential) ? "MFA_ENROLLED" : "PASSWORD_CHANGED";
            case "REMOVE_CREDENTIAL" -> "otp".equals(credential) ? "MFA_REMOVED" : "OTHER";
            case "USER_SESSION_DELETED", "LOGOUT_ERROR" -> "SESSION_REVOKED";
            default -> "OTHER";
        };
    }

    // ------------------------------------------------------------------ SSO brokering (BR-SAAS-040/041)

    @Override
    public void upsertBroker(UUID tenantId, SsoConnection.BrokerDefinition b, String clientSecret) {
        String realm = realmOf(tenantId);
        ObjectNode rep = brokerRepresentation(json.createObjectNode(), b, clientSecret);
        String path = "/identity-provider/instances/" + b.alias();
        boolean exists = exists(realm, URI.create(admin.url(realm, path)));
        if (exists) {
            if (clientSecret == null || clientSecret.isBlank()) {
                // keep the stored secret: Keycloak masks it on GET, so send no clientSecret at all
                ((ObjectNode) rep.get("config")).remove("clientSecret");
            }
            send(realm, http.put().uri(admin.url(realm, path)).contentType(MediaType.APPLICATION_JSON)
                    .body(json.writeValueAsString(rep)));
        } else {
            send(realm, http.post().uri(admin.url(realm, "/identity-provider/instances"))
                    .contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(rep)));
        }
        // mappers: ours (yhrm-*) are replaced, others left alone
        for (JsonNode m : getJson(realm, URI.create(admin.url(realm, path + "/mappers")))) {
            if (m.path("name").asString("").startsWith("yhrm-")) {
                send(realm, http.delete().uri(admin.url(realm, path + "/mappers/" + m.path("id").asString())));
            }
        }
        for (SsoConnection.BrokerMapper m : b.mappers()) {
            ObjectNode mr = json.createObjectNode();
            mr.put("name", m.name());
            mr.put("identityProviderAlias", b.alias());
            mr.put("identityProviderMapper", m.type());
            ObjectNode cfg = mr.putObject("config");
            m.config().forEach(cfg::put);
            send(realm, http.post().uri(admin.url(realm, path + "/mappers")).contentType(MediaType.APPLICATION_JSON)
                    .body(json.writeValueAsString(mr)));
        }
        if (!KeycloakAdmin.isDedicated(realm)) {
            // shared realm: the broker belongs to the tenant's Organization (home-IdP discovery by domain)
            String org = organization(tenantId);
            try {
                send(realm, http.post().uri(admin.url(realm, "/organizations/" + org + "/identity-providers"))
                        .contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(b.alias())));
            } catch (IdentityProviderException e) {
                if (e.status() != HttpStatus.CONFLICT.value()) {
                    throw e;
                }
            }
        }
    }

    /** The Keycloak identity-provider representation of a broker. */
    static ObjectNode brokerRepresentation(ObjectNode rep, SsoConnection.BrokerDefinition b, String clientSecret) {
        rep.put("alias", b.alias());
        rep.put("providerId", b.providerId());
        rep.put("displayName", b.displayName());
        rep.put("enabled", b.enabled());
        rep.put("trustEmail", false);
        rep.put("storeToken", false);
        rep.put("linkOnly", false);
        rep.put("hideOnLogin", !b.domains().isEmpty());
        if (b.firstBrokerLoginFlowAlias() != null) {
            rep.put("firstBrokerLoginFlowAlias", b.firstBrokerLoginFlowAlias());
        }
        ObjectNode cfg = rep.putObject("config");
        b.config().forEach(cfg::put);
        if (clientSecret != null && !clientSecret.isBlank()) {
            cfg.put("clientSecret", clientSecret);
        }
        return rep;
    }

    @Override
    public void removeBroker(UUID tenantId, String alias) {
        String realm = realmOf(tenantId);
        try {
            send(realm, http.delete().uri(admin.url(realm, "/identity-provider/instances/" + alias)));
        } catch (IdentityProviderException e) {
            if (e.status() != HttpStatus.NOT_FOUND.value()) {
                throw e;
            }
        }
    }

    @Override
    public void setSsoOnly(UUID identityId, boolean ssoOnly) {
        updateUser(currentRealm(), identityId, u -> setAttribute(u, SsoConnection.ATTR_SSO_ONLY, String.valueOf(ssoOnly)));
    }

    @Override
    public void addMember(UUID tenantId, UUID identityId) {
        String realm = realmOf(tenantId);
        try {
            send(realm, http.post().uri(admin.url(realm, "/organizations/" + organization(tenantId) + "/members"))
                    .contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(identityId.toString())));
        } catch (IdentityProviderException e) {
            if (e.status() != HttpStatus.CONFLICT.value()) {         // 409 = already a member
                throw e;
            }
        }
    }

    @Override
    public void removeMember(UUID tenantId, UUID identityId) {
        String realm = realmOf(tenantId);
        try {
            send(realm, http.delete().uri(admin.url(realm, "/organizations/" + organization(tenantId) + "/members/"
                    + identityId)));
        } catch (IdentityProviderException e) {
            if (e.status() != HttpStatus.NOT_FOUND.value()) {
                throw e;
            }
        }
    }

    @Override
    public void removeBrokerLink(UUID tenantId, UUID identityId, String brokerAlias) {
        String realm = realmOf(tenantId);
        try {
            send(realm, http.delete().uri(admin.url(realm, "/users/" + identityId + "/federated-identity/"
                    + brokerAlias)));
        } catch (IdentityProviderException e) {
            if (e.status() != HttpStatus.NOT_FOUND.value()) {
                throw e;
            }
        }
    }

    private boolean exists(String realm, URI uri) {
        try {
            getJson(realm, uri);
            return true;
        } catch (IdentityProviderException e) {
            if (e.status() == HttpStatus.NOT_FOUND.value()) {
                return false;
            }
            throw e;
        }
    }

    // ------------------------------------------------------------------ plumbing

    /** The realm of {@code tenantId}: its own (DEDICATED) or the shared realm. */
    private String realmOf(UUID tenantId) {
        return admin.realm(realms == null ? null : realms.dedicatedRealm(tenantId).orElse(null));
    }

    /** The realm of the bound tenant; the shared realm when no tenant is bound. */
    private String currentRealm() {
        return TenantContext.optional().map(c -> realmOf(c.tenantId())).orElse(admin.sharedRealm());
    }

    private String organization(UUID tenantId) {
        return organizations.computeIfAbsent(tenantId, t -> {
            String realm = realmOf(t);
            JsonNode found = getJson(realm, UriComponentsBuilder.fromUriString(admin.url(realm, "/organizations"))
                    .queryParam("q", ATTR_TENANT + ":" + t).queryParam("exact", true)
                    .queryParam("briefRepresentation", false).encode().build().toUri());
            if (found.isEmpty()) {
                throw new IdentityProviderException(404, "No Keycloak organization for tenant " + t
                        + " in realm " + realm + " (attribute " + ATTR_TENANT + ")");
            }
            return found.get(0).path("id").asString();
        });
    }

    private List<UUID> members(String realm, String org) {
        List<UUID> out = new ArrayList<>();
        for (int first = 0; ; first += PAGE) {
            JsonNode page = getJson(realm, UriComponentsBuilder.fromUriString(
                            admin.url(realm, "/organizations/" + org + "/members"))
                    .queryParam("first", first).queryParam("max", PAGE).encode().build().toUri());
            page.forEach(m -> out.add(UUID.fromString(m.path("id").asString())));
            if (page.size() < PAGE) {
                return out;
            }
        }
    }

    private Set<String> credentialTypes(String realm, UUID identityId) {
        Set<String> types = new HashSet<>();
        getJson(realm, URI.create(admin.url(realm, "/users/" + identityId + "/credentials")))
                .forEach(c -> types.add(c.path("type").asString()));
        return types;
    }

    private void deleteCredentials(String realm, UUID identityId, String type) {
        for (JsonNode c : getJson(realm, URI.create(admin.url(realm, "/users/" + identityId + "/credentials")))) {
            if (type.equals(c.path("type").asString())) {
                send(realm, http.delete().uri(admin.url(realm, "/users/" + identityId + "/credentials/"
                        + c.path("id").asString())));
            }
        }
    }

    private void updateUser(String realm, UUID identityId, Consumer<ObjectNode> change) {
        ObjectNode user = (ObjectNode) getJson(realm, URI.create(admin.url(realm, "/users/" + identityId)));
        change.accept(user);
        send(realm, http.put().uri(admin.url(realm, "/users/" + identityId)).contentType(MediaType.APPLICATION_JSON)
                .body(json.writeValueAsString(user)));
    }

    private static String attribute(JsonNode rep, String name) {
        JsonNode v = rep.path("attributes").path(name);
        return v.isArray() && !v.isEmpty() ? v.get(0).asString() : null;
    }

    static void setAttribute(ObjectNode rep, String name, String value) {
        JsonNode attrs = rep.get("attributes");
        ObjectNode a = attrs instanceof ObjectNode o ? o : rep.putObject("attributes");
        a.putArray(name).add(value);
    }

    private static void addRequiredAction(ObjectNode rep, String action) {
        ArrayNode actions = rep.get("requiredActions") instanceof ArrayNode a ? a : rep.putArray("requiredActions");
        for (JsonNode n : actions) {
            if (action.equals(n.asString())) {
                return;
            }
        }
        actions.add(action);
    }

    private static void removeRequiredAction(ObjectNode rep, String action) {
        if (rep.get("requiredActions") instanceof ArrayNode actions) {
            for (int i = actions.size() - 1; i >= 0; i--) {
                if (action.equals(actions.get(i).asString())) {
                    actions.remove(i);
                }
            }
        }
    }

    private JsonNode getJson(String realm, URI uri) {
        return withFreshRealmAdminToken(realm, () -> {
            try {
                String body = http.get().uri(uri).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm))
                        .accept(MediaType.APPLICATION_JSON).retrieve().body(String.class);
                return body == null || body.isBlank() ? json.createArrayNode() : json.readTree(body);
            } catch (RestClientResponseException e) {
                throw IdentityProviderException.of("GET " + uri.getPath(), e);
            }
        });
    }

    private void send(String realm, RestClient.RequestHeadersSpec<?> request) {
        withFreshRealmAdminToken(realm, () -> {
            try {
                request.header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm)).retrieve()
                        .toBodilessEntity();
                return null;
            } catch (RestClientResponseException e) {
                throw IdentityProviderException.of("admin call", e);
            }
        });
    }

    /**
     * A 403 in a dedicated realm is retried once with a new realm-administration token: the cached one may predate
     * the realm (made by the provisioning adapter since), and Keycloak reads admin rights from the token's roles.
     */
    private <T> T withFreshRealmAdminToken(String realm, java.util.function.Supplier<T> call) {
        try {
            return call.get();
        } catch (IdentityProviderException e) {
            if (e.status() != HttpStatus.FORBIDDEN.value() || !KeycloakAdmin.isDedicated(realm)) {
                throw e;
            }
            admin.refreshRealmAdminToken();
            return call.get();
        }
    }

    /** A failed admin call; carries the HTTP status, never the response body. */
    public static final class IdentityProviderException extends RuntimeException {

        private final int status;

        IdentityProviderException(int status, String message) {
            super(message);
            this.status = status;
        }

        static IdentityProviderException of(String what, RestClientResponseException e) {
            return new IdentityProviderException(e.getStatusCode().value(),
                    "Keycloak " + what + " failed: HTTP " + e.getStatusCode().value());
        }

        public int status() {
            return status;
        }
    }
}
