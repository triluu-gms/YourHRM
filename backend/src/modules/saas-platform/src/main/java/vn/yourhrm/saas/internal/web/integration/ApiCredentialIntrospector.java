package vn.yourhrm.saas.internal.web.integration;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.oauth2.server.resource.introspection.OAuth2IntrospectionAuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector;
import vn.yourhrm.saas.internal.application.integration.ApiCaller;
import vn.yourhrm.saas.internal.application.integration.ApiClientService;

/**
 * Local "introspection" of the public API's opaque bearer credentials (BR-SAAS-056): Spring Security's bearer token
 * filter extracts the credential from {@code Authorization: Bearer}, this verifies it (Keycloak JWT + client status,
 * API key, or a LOCAL opaque token of {@code saas.api_access_token}) and answers the client as principal ({@link #CALLER}) with its scopes as
 * {@code SCOPE_*} authorities. Unknown, wrong, expired or revoked = {@link BadOpaqueTokenException} (401).
 */
final class ApiCredentialIntrospector implements OpaqueTokenIntrospector {

    static final String CALLER = "yhrm_api_caller";

    private final ApiClientService clients;

    ApiCredentialIntrospector(ApiClientService clients) {
        this.clients = clients;
    }

    @Override
    public OAuth2AuthenticatedPrincipal introspect(String token) {
        Optional<ApiCaller> caller = token.startsWith("yhk_") ? clients.authenticateKey(token)
                : token.startsWith("yht_") ? clients.authenticateToken(token)
                : token.startsWith("eyJ") ? clients.authenticateJwt(token)   // Keycloak access token (D-dev4-01)
                : Optional.empty();
        ApiCaller c = caller.orElseThrow(() -> new BadOpaqueTokenException("Unknown, expired or revoked credential"));
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("sub", c.clientId());
        attributes.put("client_id", c.clientId());
        attributes.put(CALLER, c);
        List<GrantedAuthority> authorities = c.scopes().stream().sorted()
                .<GrantedAuthority>map(s -> new SimpleGrantedAuthority("SCOPE_" + s)).toList();
        return new OAuth2IntrospectionAuthenticatedPrincipal(c.clientId(), attributes, authorities);
    }
}
