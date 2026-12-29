package vn.yourhrm.saas.internal.infra.identity;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import vn.yourhrm.saas.internal.application.tenant.IdentityProvisioning;

/**
 * Keycloak admin REST adapter (ADR-0005, Keycloak 26 Organizations). The shared realm is managed by the service
 * account of {@code adminRealm} (client credentials); a DEDICATED tenant's realm (SP-8 decision c) is created, and
 * then administered, by the realm-administration client of {@code master} ({@link KeycloakAdmin}).
 *
 * <p>A dedicated realm is a copy of the shared realm (partial export: login flows, the e-mail OTP and MFA set-up of
 * SP-8, theme, locales, ACR map, user profile with unmanaged attributes, events, clients, roles, client scopes)
 * without its users, Organizations, identity providers, signing keys (new ones are generated) and service-account
 * clients (no credential is copied into the tenant realm), and with the token claim {@code tenant_id} fixed to the
 * tenant on every client: the realm has a single tenant.
 */
public class KeycloakIdentityProvisioning implements IdentityProvisioning {

    /** User attribute: the tenant whose TERMINATING state disabled the account (opened again only by it). */
    static final String CLOSED_BY_TENANT = "yhrm_closed_by_tenant";

    static final List<String> SETUP_ACTIONS = List.of("UPDATE_PASSWORD", "CONFIGURE_TOTP");
    static final String TENANT_CLAIM = "tenant_id";
    /** Keycloak's mask of a secret in an export. */
    static final String MASKED = "**********";
    static final String KEY_PROVIDER = "org.keycloak.keys.KeyProvider";

    private final RestClient http;
    private final JsonMapper json;
    private final KeycloakAdmin admin;
    private final String loginClientId;
    private final String orgDomainSuffix;
    private final String smtpPassword;
    private final KeycloakRealmTemplateSync templates;

    /** Synthetic Organization domains: {@code <tenant slug>.tenants.yourhrm.invalid} (RFC 2606, never resolves). */
    public static final String DEFAULT_ORG_DOMAIN_SUFFIX = "tenants.yourhrm.invalid";

    /** Shared realm only (no dedicated realms). */
    public KeycloakIdentityProvisioning(RestClient.Builder builder, String baseUrl, String realm, String adminRealm,
            String clientId, String clientSecret, String loginClientId) {
        this(builder, baseUrl, realm, adminRealm, clientId, clientSecret, loginClientId, DEFAULT_ORG_DOMAIN_SUFFIX,
                "master", "", "", "", JsonMapper.builder().build());
    }

    /**
     * @param orgDomainSuffix    the synthetic Organization domain is {@code <slug>.<suffix>}
     * @param realmAdminRealm    realm of the realm-administration client (normally {@code master})
     * @param realmAdminClientId blank = dedicated realms cannot be created
     * @param smtpPassword       SMTP password of the dedicated realms (an export masks the template's); blank = none
     */
    public KeycloakIdentityProvisioning(RestClient.Builder builder, String baseUrl, String realm, String adminRealm,
            String clientId, String clientSecret, String loginClientId, String orgDomainSuffix,
            String realmAdminRealm, String realmAdminClientId, String realmAdminSecret, String smtpPassword,
            JsonMapper json) {
        this.http = builder.build();
        this.json = json;
        this.admin = new KeycloakAdmin(http, json, baseUrl, realm, adminRealm, clientId, clientSecret,
                realmAdminRealm, realmAdminClientId, realmAdminSecret);
        this.loginClientId = loginClientId;
        this.orgDomainSuffix = orgDomainSuffix;
        this.smtpPassword = smtpPassword;
        this.templates = new KeycloakRealmTemplateSync(http, json, admin, loginClientId);
    }

    /** The realm-template sync over the same Keycloak and credentials. */
    KeycloakRealmTemplateSync templateSync() {
        return templates;
    }

    private static String idFromLocation(URI location) {
        String p = location.getPath();
        return p.substring(p.lastIndexOf('/') + 1);
    }

    // ------------------------------------------------------------------ dedicated realm

    @Override
    public String dedicatedRealmName(String slug) {
        return KeycloakAdmin.dedicatedRealmName(slug);
    }

    @Override
    public void createRealm(UUID tenantId, String realm, String displayName) {
        if (!KeycloakAdmin.isDedicated(realm)) {
            throw new IllegalArgumentException("Not a dedicated tenant realm: " + realm);
        }
        String token = admin.realmAdminToken();             // fail before reading the template when not configured
        // read before the export: should the template change in between, the realm looks older and is synced again
        String fingerprint = templates.templateFingerprint();
        JsonNode export = http.post().uri(admin.url(null, "/partial-export?exportClients=true"
                        + "&exportGroupsAndRoles=true"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(null)).retrieve().body(JsonNode.class);
        if (!(export instanceof ObjectNode template)) {
            throw new IllegalStateException("The partial export of realm " + admin.sharedRealm() + " is empty");
        }
        ObjectNode rep = dedicatedRealm(template, realm, displayName, tenantId, loginClientId, smtpPassword);
        ObjectNode attrs = rep.get("attributes") instanceof ObjectNode a ? a : rep.putObject("attributes");
        attrs.put(KeycloakRealmTemplateSync.FINGERPRINT_ATTRIBUTE, fingerprint);
        http.post().uri(admin.baseUrl() + "/admin/realms").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).body(json.writeValueAsString(rep))
                .retrieve().toBodilessEntity();
        admin.refreshRealmAdminToken();         // the next token carries the new realm's management roles
    }

    @Override
    public void deleteRealm(String realm) {
        if (!KeycloakAdmin.isDedicated(realm)) {
            throw new IllegalArgumentException("Only a dedicated tenant realm may be deleted: " + realm);
        }
        try {
            http.delete().uri(admin.url(realm, "")).header(HttpHeaders.AUTHORIZATION, "Bearer "
                    + admin.realmAdminToken()).retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() != HttpStatus.NOT_FOUND.value()) {
                throw e;
            }
        }
    }

    @Override
    public Optional<Boolean> realmEnabled(String realm) {
        requireDedicated(realm);
        try {
            JsonNode rep = http.get().uri(admin.url(realm, "")).header(HttpHeaders.AUTHORIZATION, "Bearer "
                    + admin.realmAdminToken()).retrieve().body(JsonNode.class);
            return Optional.of(rep != null && rep.path("enabled").asBoolean(true));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                return Optional.empty();
            }
            throw e;
        }
    }

    @Override
    public boolean setRealmEnabled(String realm, boolean enabled) {
        requireDedicated(realm);
        String bearer = "Bearer " + admin.realmAdminToken();
        try {
            if (!enabled) {
                // end every session first: a refresh token must not outlive the closing (logout-all also moves the
                // realm's not-before, so tokens issued until now are refused by Keycloak)
                http.post().uri(admin.url(realm, "/logout-all")).header(HttpHeaders.AUTHORIZATION, bearer)
                        .retrieve().toBodilessEntity();
            }
            // a partial representation: Keycloak updates only the fields it carries
            http.put().uri(admin.url(realm, "")).header(HttpHeaders.AUTHORIZATION, bearer)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(json.writeValueAsString(Map.of("enabled", enabled))).retrieve().toBodilessEntity();
            return true;
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                return false;
            }
            throw e;
        }
    }

    private static void requireDedicated(String realm) {
        if (!KeycloakAdmin.isDedicated(realm)) {
            throw new IllegalArgumentException("Not a dedicated tenant realm: " + realm);
        }
    }

    /**
     * The representation of a dedicated realm from the shared realm's partial export (see the class comment).
     * Mutates and returns {@code template}.
     */
    static ObjectNode dedicatedRealm(ObjectNode template, String realm, String displayName, UUID tenantId,
            String loginClientId, String smtpPassword) {
        String oldRealm = template.path("realm").asString("");
        for (String drop : List.of("users", "federatedUsers", "organizations", "identityProviders",
                "identityProviderMappers")) {
            template.remove(drop);
        }
        stripIds(template);
        template.put("realm", realm);
        template.put("displayName", displayName);
        template.put("enabled", true);
        template.put("organizationsEnabled", true);

        if (template.get("components") instanceof ObjectNode components) {
            components.remove(KEY_PROVIDER);                   // fresh signing keys, never the template's
        }
        if (template.get("smtpServer") instanceof ObjectNode smtp && MASKED.equals(smtp.path("password").asString(""))) {
            if (smtpPassword == null || smtpPassword.isBlank()) {
                smtp.remove("password");
            } else {
                smtp.put("password", smtpPassword);
            }
        }

        Set<String> dropped = new HashSet<>();
        if (template.get("clients") instanceof ArrayNode clients) {
            for (int ci = clients.size() - 1; ci >= 0; ci--) {
                ObjectNode c = (ObjectNode) clients.get(ci);
                if (c.path("serviceAccountsEnabled").asBoolean(false)) {
                    dropped.add(c.path("clientId").asString());     // no admin credential inside a tenant realm
                    clients.remove(ci);
                    continue;
                }
                if (MASKED.equals(c.path("secret").asString(""))) {
                    c.remove("secret");                              // Keycloak generates a new one
                }
                ArrayNode mappers = c.get("protocolMappers") instanceof ArrayNode m ? m : c.putArray("protocolMappers");
                for (int i = mappers.size() - 1; i >= 0; i--) {
                    String claim = mappers.get(i).path("config").path("claim.name").asString("");
                    if (TENANT_CLAIM.equals(claim) || "tid".equals(claim)) {
                        mappers.remove(i);
                    }
                }
                if (c.path("publicClient").asBoolean(false) || loginClientId.equals(c.path("clientId").asString())) {
                    mappers.add(tenantClaimMapper(mappers, tenantId));
                }
            }
        }
        if (template.get("roles") instanceof ObjectNode roles && roles.get("client") instanceof ObjectNode byClient) {
            dropped.forEach(byClient::remove);
        }
        if (template.get("clientScopeMappings") instanceof ObjectNode csm) {
            dropped.forEach(csm::remove);
        }
        if (template.get("scopeMappings") instanceof ArrayNode sm) {
            for (int i = sm.size() - 1; i >= 0; i--) {
                if (dropped.contains(sm.get(i).path("client").asString(""))) {
                    sm.remove(i);
                }
            }
        }
        renameDefaultRole(template, oldRealm, realm);
        return template;
    }

    private static ObjectNode tenantClaimMapper(ArrayNode mappers, UUID tenantId) {
        ObjectNode m = mappers.objectNode();
        m.put("name", "tenant_id (dedicated realm)");
        m.put("protocol", "openid-connect");
        m.put("protocolMapper", "oidc-hardcoded-claim-mapper");
        m.put("consentRequired", false);
        ObjectNode cfg = m.putObject("config");
        cfg.put("claim.name", TENANT_CLAIM);
        cfg.put("claim.value", tenantId.toString());
        cfg.put("jsonType.label", "String");
        cfg.put("id.token.claim", "true");
        cfg.put("access.token.claim", "true");
        cfg.put("userinfo.token.claim", "true");
        cfg.put("access.tokenResponse.claim", "false");
        return m;
    }

    /** {@code default-roles-<template>} becomes {@code default-roles-<realm>}, as Keycloak names it for a new realm. */
    private static void renameDefaultRole(ObjectNode rep, String oldRealm, String realm) {
        String oldName = "default-roles-" + oldRealm;
        String newName = "default-roles-" + realm;
        if (rep.get("defaultRole") instanceof ObjectNode dr && oldName.equals(dr.path("name").asString(""))) {
            dr.put("name", newName);
        }
        if (rep.path("roles").get("realm") instanceof ArrayNode realmRoles) {
            for (JsonNode r : realmRoles) {
                if (oldName.equals(r.path("name").asString("")) && r instanceof ObjectNode o) {
                    o.put("name", newName);
                }
            }
        }
    }

    /**
     * Removes every {@code id}, {@code containerId} and {@code parentId}: the export's ids belong to the template
     * realm, and the import references flows, scopes, roles and clients by name. Free-form maps
     * ({@code attributes}, {@code config}) are left alone.
     */
    static void stripIds(JsonNode node) {
        if (node instanceof ObjectNode o) {
            o.remove(List.of("id", "containerId", "parentId"));
            List<Map.Entry<String, JsonNode>> children = new ArrayList<>(o.properties());
            for (Map.Entry<String, JsonNode> e : children) {
                if (!"attributes".equals(e.getKey()) && !"config".equals(e.getKey())) {
                    stripIds(e.getValue());
                }
            }
        } else if (node instanceof ArrayNode a) {
            a.forEach(KeycloakIdentityProvisioning::stripIds);
        }
    }

    // ------------------------------------------------------------------ organization and owner

    @Override
    public String createOrganization(String realm, UUID tenantId, String slug, String name) {
        URI location = http.post().uri(admin.url(realm, "/organizations"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm))
                .contentType(MediaType.APPLICATION_JSON)
                .body(json.writeValueAsString(Map.of("name", name, "alias", slug, "enabled", true,
                        // Keycloak 26 requires one domain per Organization; a tenant has no verified e-mail domain
                        // in P1, so a synthetic, unverified one is used (SP-8; it never routes login).
                        "domains", List.of(Map.of("name", slug + "." + orgDomainSuffix, "verified", false)),
                        // the same attribute the identity adapter looks the Organization up by
                        "attributes", Map.of(KeycloakIdentityProvider.ATTR_TENANT, List.of(tenantId.toString())))))
                .retrieve().toBodilessEntity().getHeaders().getLocation();
        return idFromLocation(location);
    }

    @Override
    public void deleteOrganization(String realm, String organizationId) {
        http.delete().uri(admin.url(realm, "/organizations/" + organizationId))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm)).retrieve().toBodilessEntity();
    }

    @Override
    public Optional<OrganizationPurge> purgeOrganization(String realm, UUID tenantId) {
        String bearer = "Bearer " + admin.token(realm);
        String org = findOrganization(realm, tenantId, bearer);
        if (org == null) {
            return Optional.empty();
        }
        int deleted = 0;
        int kept = 0;
        for (String member : organizationMembers(realm, org, bearer)) {
            if (memberElsewhere(realm, org, member, bearer)) {
                kept++;
                continue;
            }
            try {
                http.delete().uri(admin.url(realm, "/users/" + member)).header(HttpHeaders.AUTHORIZATION, bearer)
                        .retrieve().toBodilessEntity();
            } catch (RestClientResponseException e) {
                if (e.getStatusCode().value() != HttpStatus.NOT_FOUND.value()) {
                    throw e;
                }
            }
            deleted++;
        }
        try {
            http.delete().uri(admin.url(realm, "/organizations/" + org)).header(HttpHeaders.AUTHORIZATION, bearer)
                    .retrieve().toBodilessEntity();
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() != HttpStatus.NOT_FOUND.value()) {
                throw e;
            }
        }
        return Optional.of(new OrganizationPurge(org, deleted, kept));
    }

    @Override
    public Optional<OrganizationAccess> setOrganizationSignIn(String realm, UUID tenantId, boolean open) {
        String bearer = "Bearer " + admin.token(realm);
        String org = findOrganization(realm, tenantId, bearer);
        if (org == null) {
            return Optional.empty();
        }
        int changed = 0;
        int skipped = 0;
        for (String member : organizationMembers(realm, org, bearer)) {
            String userUrl = admin.url(realm, "/users/" + member);
            JsonNode user;
            try {
                user = http.get().uri(userUrl).header(HttpHeaders.AUTHORIZATION, bearer).retrieve()
                        .body(JsonNode.class);
            } catch (RestClientResponseException e) {
                if (e.getStatusCode().value() == HttpStatus.NOT_FOUND.value()) {
                    continue;
                }
                throw e;
            }
            if (!(user instanceof ObjectNode rep)) {
                continue;
            }
            JsonNode mark = rep.path("attributes").path(CLOSED_BY_TENANT);
            boolean markedByThis = mark.isArray() && mark.size() > 0 && tenantId.toString().equals(
                    mark.get(0).asString());
            if (open) {
                if (!markedByThis) {
                    continue;
                }
                ((ObjectNode) rep.get("attributes")).remove(CLOSED_BY_TENANT);
                rep.put("enabled", true);
            } else {
                if (memberElsewhere(realm, org, member, bearer)) {
                    skipped++;                   // the account still signs in to another tenant
                    continue;
                }
                if (rep.path("enabled").asBoolean(true)) {
                    ObjectNode attrs = rep.get("attributes") instanceof ObjectNode a ? a : rep.putObject("attributes");
                    attrs.putArray(CLOSED_BY_TENANT).add(tenantId.toString());
                    rep.put("enabled", false);
                } else if (!markedByThis) {
                    // disabled for another reason (a leaver): stays as it is, and is not opened with the tenant
                    endSessions(userUrl, bearer);
                    continue;
                } else {
                    endSessions(userUrl, bearer);  // closed by an earlier, interrupted run
                    continue;
                }
            }
            // the full representation goes back: Keycloak replaces the attributes with the ones sent
            http.put().uri(userUrl).header(HttpHeaders.AUTHORIZATION, bearer).contentType(MediaType.APPLICATION_JSON)
                    .body(json.writeValueAsString(rep)).retrieve().toBodilessEntity();
            if (!open) {
                endSessions(userUrl, bearer);
            }
            changed++;
        }
        return Optional.of(new OrganizationAccess(org, changed, skipped));
    }

    private void endSessions(String userUrl, String bearer) {
        http.post().uri(userUrl + "/logout").header(HttpHeaders.AUTHORIZATION, bearer).retrieve().toBodilessEntity();
    }

    /** The Organization of {@code tenantId} (attribute {@code yhrm_tenant_id}, checked exactly), or null. */
    private String findOrganization(String realm, UUID tenantId, String bearer) {
        JsonNode found = http.get().uri(UriComponentsBuilder.fromUriString(admin.url(realm, "/organizations"))
                        .queryParam("q", KeycloakIdentityProvider.ATTR_TENANT + ":" + tenantId)
                        .queryParam("exact", true).queryParam("briefRepresentation", false).encode().build().toUri())
                .header(HttpHeaders.AUTHORIZATION, bearer).retrieve().body(JsonNode.class);
        if (found != null) {
            for (JsonNode o : found) {       // q matches the attribute; check it, never act on another tenant's
                for (JsonNode id : o.path("attributes").path(KeycloakIdentityProvider.ATTR_TENANT)) {
                    if (tenantId.toString().equals(id.asString())) {
                        return o.path("id").asString();
                    }
                }
            }
        }
        return null;
    }

    /** True when {@code member} also belongs to an Organization other than {@code org}. */
    private boolean memberElsewhere(String realm, String org, String member, String bearer) {
        JsonNode orgs = http.get().uri(admin.url(realm, "/organizations/members/" + member + "/organizations"))
                .header(HttpHeaders.AUTHORIZATION, bearer).retrieve().body(JsonNode.class);
        if (orgs != null) {
            for (JsonNode o : orgs) {
                if (!org.equals(o.path("id").asString())) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Every member of {@code org}, read in full before anything is deleted (deleting would shift the pages). */
    private List<String> organizationMembers(String realm, String org, String bearer) {
        List<String> out = new ArrayList<>();
        int page = 100;
        for (int first = 0; ; first += page) {
            JsonNode members = http.get().uri(UriComponentsBuilder.fromUriString(
                                    admin.url(realm, "/organizations/" + org + "/members"))
                            .queryParam("first", first).queryParam("max", page).encode().build().toUri())
                    .header(HttpHeaders.AUTHORIZATION, bearer).retrieve().body(JsonNode.class);
            if (members == null) {
                return out;
            }
            members.forEach(m -> out.add(m.path("id").asString()));
            if (members.size() < page) {
                return out;
            }
        }
    }

    @Override
    public UUID inviteOwner(String realm, String organizationId, String email, String fullName, String locale) {
        URI location = http.post().uri(admin.url(realm, "/users"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm))
                .contentType(MediaType.APPLICATION_JSON)
                .body(json.writeValueAsString(Map.of("username", email, "email", email, "firstName", fullName,
                        "enabled", true, "requiredActions", SETUP_ACTIONS,
                        "attributes", Map.of("locale", List.of(locale)))))
                .retrieve().toBodilessEntity().getHeaders().getLocation();
        UUID userId = UUID.fromString(idFromLocation(location));
        http.post().uri(admin.url(realm, "/organizations/" + organizationId + "/members"))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm))
                .contentType(MediaType.APPLICATION_JSON).body("\"" + userId + "\"").retrieve().toBodilessEntity();
        return userId;
    }

    @Override
    public void addOrganizationMember(String realm, String organizationId, UUID identityId) {
        try {
            http.post().uri(admin.url(realm, "/organizations/" + organizationId + "/members"))
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm))
                    .contentType(MediaType.APPLICATION_JSON).body("\"" + identityId + "\"").retrieve()
                    .toBodilessEntity();
        } catch (org.springframework.web.client.HttpClientErrorException.Conflict e) {
            // already a member
        }
    }

    @Override
    public void removeUser(String realm, UUID identityId) {
        http.delete().uri(admin.url(realm, "/users/" + identityId))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm)).retrieve().toBodilessEntity();
    }

    @Override
    public void sendActivation(String realm, UUID identityId, Duration lifespan, URI redirectUri) {
        http.put().uri(admin.url(realm, "/users/" + identityId + "/execute-actions-email")
                        + "?lifespan={l}&client_id={c}&redirect_uri={r}", lifespan.toSeconds(), loginClientId,
                        redirectUri.toString())
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm))
                .contentType(MediaType.APPLICATION_JSON)
                .body(json.writeValueAsString(SETUP_ACTIONS)).retrieve().toBodilessEntity();
    }

    @Override
    public boolean setupComplete(String realm, UUID identityId) {
        JsonNode user = http.get().uri(admin.url(realm, "/users/" + identityId))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin.token(realm)).retrieve().body(JsonNode.class);
        return user != null && user.path("requiredActions").isEmpty();
    }
}
