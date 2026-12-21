package vn.yourhrm.saas.internal.web.integration;

import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import vn.yourhrm.saas.internal.application.integration.ApiClientService;
import vn.yourhrm.saas.internal.application.integration.ApiRateLimiter;

/**
 * The security chain of the public API {@code /api/public/**} (BR-SAAS-055/056), ordered before the operator and the
 * tenant chains: stateless, no CSRF (no cookies are accepted), no JWT. The API client's credential is an opaque
 * bearer token (API key or client-credentials access token) verified locally by {@link ApiCredentialIntrospector};
 * the {@link PublicApiFilter} then binds tenant, origin and client and applies the rate limits. The OpenAPI document
 * and the token endpoint are open. Every handler still declares {@code @PublicEndpoint}: the API client's scopes are
 * checked by the public API service, not by tenant permissions (an API client is no tenant user).
 */
@Configuration(proxyBeanMethods = false)
class PublicApiSecurityConfiguration {

    static final String PUBLIC_PATHS = "/api/public/**";

    @Bean
    @Order(0)
    SecurityFilterChain publicApiSecurityFilterChain(HttpSecurity http, ApiClientService clients,
            ApiRateLimiter limiter) throws Exception {
        AuthenticationEntryPoint entryPoint = (request, response, ex) -> {
            response.setHeader("WWW-Authenticate", "Bearer realm=\"yourhrm-public-api\"");
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            response.setContentType("application/problem+json");
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write("{\"type\":\"urn:yourhrm:problem:unauthenticated\",\"title\":\"Unauthorized\","
                    + "\"status\":401,\"detail\":\"A valid API key or access token is required\","
                    + "\"code\":\"unauthenticated\"}");
        };
        http.securityMatcher(PUBLIC_PATHS)
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(PublicApiFilter.OPEN_PATHS.toArray(String[]::new)).permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o
                        .opaqueToken(t -> t.introspector(new ApiCredentialIntrospector(clients)))
                        .authenticationEntryPoint(entryPoint))
                .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint))
                // not a bean: Boot would also register it as a servlet filter for every path
                .addFilterAfter(new PublicApiFilter(limiter), BearerTokenAuthenticationFilter.class);
        return http.build();
    }
}
