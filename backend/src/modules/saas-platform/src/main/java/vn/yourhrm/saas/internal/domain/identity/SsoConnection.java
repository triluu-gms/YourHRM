package vn.yourhrm.saas.internal.domain.identity;

import java.net.URI;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * One tenant SSO connection (BR-SAAS-040/041) as the tenant admin configures it, and its translation into a Keycloak
 * identity-provider broker ({@link BrokerDefinition}). Presets: {@code GOOGLE} (Google Workspace, OIDC),
 * {@code ENTRA} (Microsoft Entra ID / M365, OIDC v2 of one directory), {@code OIDC} (any OpenID Connect IdP) and
 * {@code SAML} (any SAML 2.0 IdP). The user is matched by e-mail, UPN or employee code ({@link MatchClaim}); with
 * {@code jitLink} the first SSO sign-in links to the EXISTING tenant user with that value (never creates a user).
 * The client secret is never part of this record: it goes straight to Keycloak.
 */
public record SsoConnection(String alias, Preset preset, String displayName, String issuer, String clientId,
        String entraTenant, String authorizationUrl, String tokenUrl, String jwksUrl, String samlEntityId,
        String samlSsoUrl, String samlSigningCert, MatchClaim matchClaim, String claimName, List<String> emailDomains,
        boolean jitLink, boolean enabled) {

    public enum Preset {
        GOOGLE, ENTRA, OIDC, SAML;

        public boolean saml() {
            return this == SAML;
        }
    }

    /** How a federated user is matched to the tenant user. */
    public enum MatchClaim {
        EMAIL, UPN, EMPLOYEE_CODE
    }

    /** Keycloak user attributes the mappers fill (SP-8 user profile: unmanaged attributes, admin edit). */
    public static final String ATTR_UPN = "yhrm_upn";
    public static final String ATTR_EMPLOYEE_CODE = "yhrm_employee_code";
    /** Set on users that must sign in through SSO only (BR-SAAS-041); the Keycloak browser flow refuses passwords. */
    public static final String ATTR_SSO_ONLY = "yhrm_sso_only";

    private static final Pattern ALIAS = Pattern.compile("^[a-z0-9][a-z0-9-]{1,38}[a-z0-9]$");
    private static final Pattern DOMAIN = Pattern.compile("^(?=.{3,253}$)([a-z0-9-]{1,63}\\.)+[a-z]{2,63}$");
    private static final Pattern GUID = Pattern.compile("^[0-9a-fA-F-]{36}$|^[a-z0-9.-]+\\.onmicrosoft\\.com$");

    public SsoConnection {
        emailDomains = emailDomains == null ? List.of()
                : emailDomains.stream().map(d -> d == null ? "" : d.strip().toLowerCase(Locale.ROOT)).toList();
        matchClaim = matchClaim == null ? MatchClaim.EMAIL : matchClaim;
    }

    /** Field → problem; empty when valid. */
    public Map<String, String> violations() {
        Map<String, String> v = new LinkedHashMap<>();
        if (alias == null || !ALIAS.matcher(alias).matches()) {
            v.put("alias", "3-40 lower-case letters, digits or hyphens");
        }
        if (preset == null) {
            v.put("preset", "GOOGLE, ENTRA, OIDC or SAML");
            return v;
        }
        if (displayName == null || displayName.isBlank()) {
            v.put("displayName", "required");
        }
        for (String d : emailDomains) {
            if (!DOMAIN.matcher(d).matches()) {
                v.put("emailDomains", "not a domain: " + d);
            }
        }
        switch (preset) {
            case GOOGLE -> requireText(v, "clientId", clientId);
            case ENTRA -> {
                requireText(v, "clientId", clientId);
                if (entraTenant == null || !GUID.matcher(entraTenant.strip()).matches()) {
                    v.put("entraTenant", "the directory (tenant) id or <name>.onmicrosoft.com");
                }
            }
            case OIDC -> {
                requireText(v, "clientId", clientId);
                requireHttps(v, "issuer", issuer);
                requireHttps(v, "authorizationUrl", authorizationUrl);
                requireHttps(v, "tokenUrl", tokenUrl);
                requireHttps(v, "jwksUrl", jwksUrl);
            }
            case SAML -> {
                requireText(v, "samlEntityId", samlEntityId);
                requireHttps(v, "samlSsoUrl", samlSsoUrl);
                if (!validCertificate(samlSigningCert)) {
                    v.put("samlSigningCert", "the IdP signing certificate (PEM or base64 DER)");
                }
            }
        }
        if (matchClaim != MatchClaim.EMAIL && (claimName == null || claimName.isBlank())) {
            v.put("claimName", "the claim / attribute that carries the " + matchClaim);
        }
        return v;
    }

    /** The Keycloak broker: provider, config, claim mappers, organization domains. */
    public BrokerDefinition toBroker(String brokerAlias, String firstLoginFlow) {
        Map<String, String> c = new LinkedHashMap<>();
        String providerId;
        switch (preset) {
            case GOOGLE -> {
                providerId = "google";
                c.put("clientId", clientId.strip());
                if (emailDomains.size() == 1) {
                    c.put("hostedDomain", emailDomains.get(0)); // Google Workspace domain restriction
                }
                c.put("syncMode", "IMPORT");
            }
            case ENTRA -> {
                providerId = "oidc";
                String base = "https://login.microsoftonline.com/" + entraTenant.strip();
                c.put("clientId", clientId.strip());
                c.put("issuer", base + "/v2.0");
                c.put("authorizationUrl", base + "/oauth2/v2.0/authorize");
                c.put("tokenUrl", base + "/oauth2/v2.0/token");
                c.put("jwksUrl", base + "/discovery/v2.0/keys");
                c.put("useJwksUrl", "true");
                c.put("validateSignature", "true");
                c.put("defaultScope", "openid profile email");
                c.put("clientAuthMethod", "client_secret_post");
                c.put("syncMode", "IMPORT");
            }
            case OIDC -> {
                providerId = "oidc";
                c.put("clientId", clientId.strip());
                c.put("issuer", issuer.strip());
                c.put("authorizationUrl", authorizationUrl.strip());
                c.put("tokenUrl", tokenUrl.strip());
                c.put("jwksUrl", jwksUrl.strip());
                c.put("useJwksUrl", "true");
                c.put("validateSignature", "true");
                c.put("defaultScope", "openid profile email");
                c.put("clientAuthMethod", "client_secret_post");
                c.put("syncMode", "IMPORT");
            }
            default -> {
                providerId = "saml";
                c.put("entityId", samlEntityId.strip());
                c.put("singleSignOnServiceUrl", samlSsoUrl.strip());
                c.put("signingCertificate", pemBody(samlSigningCert));
                c.put("validateSignature", "true");
                c.put("wantAssertionsSigned", "true");
                c.put("postBindingResponse", "true");
                c.put("postBindingAuthnRequest", "true");
                c.put("nameIDPolicyFormat", matchClaim == MatchClaim.EMAIL
                        ? "urn:oasis:names:tc:SAML:1.1:nameid-format:emailAddress"
                        : "urn:oasis:names:tc:SAML:1.1:nameid-format:unspecified");
                if (matchClaim != MatchClaim.EMAIL) {
                    c.put("principalType", "ATTRIBUTE");
                    c.put("principalAttribute", claimName.strip());
                }
                c.put("syncMode", "IMPORT");
            }
        }
        if (!emailDomains.isEmpty()) {
            // Keycloak Organizations: home-IdP discovery by e-mail domain (the login form redirects these users)
            c.put("kc.org.domain", emailDomains.get(0));
            c.put("kc.org.broker.redirect.mode.email-matches", "true");
        }
        // D-dev3-15: every broker uses the yhrm link flow, which never creates a user (JIT off = the backend refuses);
        // Keycloak's default first-broker-login flow would create one
        return new BrokerDefinition(brokerAlias, providerId, displayName.strip(), enabled, firstLoginFlow,
                c, mappers(), emailDomains);
    }

    private List<BrokerMapper> mappers() {
        List<BrokerMapper> out = new ArrayList<>();
        String type = preset.saml() ? "saml-user-attribute-idp-mapper" : "oidc-user-attribute-idp-mapper";
        String source = preset.saml() ? "attribute.name" : "claim";
        // e-mail always (the match key when EMAIL, otherwise kept in step)
        out.add(new BrokerMapper("yhrm-email", type, Map.of("syncMode", "INHERIT", source,
                preset.saml() ? "email" : "email", "user.attribute", "email")));
        switch (matchClaim) {
            case UPN -> out.add(new BrokerMapper("yhrm-upn", type, Map.of("syncMode", "INHERIT", source,
                    claimName.strip(), "user.attribute", ATTR_UPN)));
            case EMPLOYEE_CODE -> out.add(new BrokerMapper("yhrm-employee-code", type, Map.of("syncMode", "INHERIT",
                    source, claimName.strip(), "user.attribute", ATTR_EMPLOYEE_CODE)));
            default -> {
            }
        }
        return out;
    }

    private static void requireText(Map<String, String> v, String field, String value) {
        if (value == null || value.isBlank()) {
            v.put(field, "required");
        }
    }

    private static void requireHttps(Map<String, String> v, String field, String value) {
        try {
            URI u = value == null ? null : URI.create(value.strip());
            if (u == null || !"https".equals(u.getScheme()) || u.getHost() == null) {
                v.put(field, "an https URL");
            }
        } catch (IllegalArgumentException e) {
            v.put(field, "an https URL");
        }
    }

    /** The base64 body of a PEM certificate (comparisons). */
    public static String pemBodyOf(String pem) {
        return pemBody(pem);
    }

    static String pemBody(String pem) {
        return pem == null ? "" : pem.replaceAll("-----(BEGIN|END) CERTIFICATE-----", "").replaceAll("\\s", "");
    }

    static boolean validCertificate(String pem) {
        String body = pemBody(pem);
        if (body.isEmpty()) {
            return false;
        }
        try {
            CertificateFactory.getInstance("X.509")
                    .generateCertificate(new ByteArrayInputStream(Base64.getDecoder().decode(body)));
            return true;
        } catch (IllegalArgumentException | CertificateException e) {
            return false;
        }
    }

    /** A Keycloak identity-provider instance (admin REST {@code /identity-provider/instances}). */
    public record BrokerDefinition(String alias, String providerId, String displayName, boolean enabled,
            String firstBrokerLoginFlowAlias, Map<String, String> config, List<BrokerMapper> mappers,
            List<String> domains) {

        public BrokerDefinition {
            config = Map.copyOf(config);
            mappers = List.copyOf(mappers);
            domains = List.copyOf(domains);
        }
    }

    /** One identity-provider mapper. */
    public record BrokerMapper(String name, String type, Map<String, String> config) {
    }

    /** Presets whose protocol is OIDC. */
    public static final Set<Preset> OIDC_PRESETS = Set.of(Preset.GOOGLE, Preset.ENTRA, Preset.OIDC);
}
