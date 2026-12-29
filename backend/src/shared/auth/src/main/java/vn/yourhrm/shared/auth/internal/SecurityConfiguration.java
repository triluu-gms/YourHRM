package vn.yourhrm.shared.auth.internal;

import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.springframework.aop.Pointcut;
import org.springframework.aop.support.Pointcuts;
import org.springframework.aop.support.annotation.AnnotationMatchingPointcut;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Role;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.annotation.Order;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.authorization.method.AuthorizationInterceptorsOrder;
import org.springframework.security.authorization.method.AuthorizationManagerBeforeMethodInterceptor;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtIssuerAuthenticationManagerResolver;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import vn.yourhrm.shared.auth.api.EntitlementCheck;
import vn.yourhrm.shared.auth.api.spi.LegalEntityLookup;
import vn.yourhrm.shared.auth.api.spi.SupportGrants;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.RequiresPermission;
import vn.yourhrm.shared.auth.api.spi.UserAccountResolver;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.tenancy.TenantRealms;
import vn.yourhrm.shared.common.tenancy.TenantStates;

/**
 * Resource server (ADR-0005): stateless, JWT validated locally against the issuer's cached JWKS
 * ({@code spring.security.oauth2.resourceserver.jwt.*}); no roles are read from the token. Every
 * {@code /api/**} request must be authenticated; permissions are enforced by method security on
 * {@link RequiresPermission} (ADR-0006) plus a fail-closed guard for handlers without a declaration.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@EnableMethodSecurity(prePostEnabled = false)
public class SecurityConfiguration implements WebMvcConfigurer {

    private final ObjectProvider<Entitlements> entitlements;
    private final ObjectProvider<TenantStates> tenantStates;
    private final ObjectProvider<TenantRealms> tenantRealms;
    private final ObjectProvider<EntitlementCheck> entitlementCheck;

    private final ObjectProvider<SupportGrants> supportGrants;

    public SecurityConfiguration(ObjectProvider<Entitlements> entitlements,
            ObjectProvider<TenantStates> tenantStates, ObjectProvider<TenantRealms> tenantRealms,
            ObjectProvider<EntitlementCheck> entitlementCheck, ObjectProvider<SupportGrants> supportGrants) {
        this.supportGrants = supportGrants;
        this.entitlementCheck = entitlementCheck;
        this.entitlements = entitlements;
        this.tenantStates = tenantStates;
        this.tenantRealms = tenantRealms;
    }

    /** Path of the operator back-office API; served by {@link #platformSecurityFilterChain} only. */
    public static final String PLATFORM_PATHS = "/api/v1/platform/**";

    /** Anonymous endpoints (no token): {@code /api/v1/public/**}, served by the tenant chain without a tenant. */
    public static final String PUBLIC_PATHS = "/api/v1/public/**";

    /**
     * Operator back-office ({@code /api/v1/platform/**}, BR-SAAS-033): tokens of the operator realm only
     * ({@code yhrm.platform.jwt.issuer-uri}, JWKS at {@code yhrm.platform.jwt.jwk-set-uri}, default the Keycloak
     * certs endpoint of that realm), never a tenant token. Unset issuer = the back-office is closed (every token is
     * refused). Ordered before the tenant chain, which serves everything else.
     */
    @Bean
    @Order(1)
    SecurityFilterChain platformSecurityFilterChain(HttpSecurity http,
            @Value("${yhrm.platform.jwt.issuer-uri:}") String issuer,
            @Value("${yhrm.platform.jwt.jwk-set-uri:}") String jwkSetUri) throws Exception {
        ProblemAuthenticationEntryPoint entryPoint = new ProblemAuthenticationEntryPoint();
        http.securityMatcher(PLATFORM_PATHS)
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.anyRequest().authenticated())
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(platformDecoder(issuer, jwkSetUri)))
                        .authenticationEntryPoint(entryPoint))
                .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint))
                .addFilterAfter(new PlatformOperatorFilter(issuer), BearerTokenAuthenticationFilter.class);
        return http.build();
    }

    /** Path of Keycloak's internal callbacks (D-dev3-15); served by {@link #keycloakCallbackFilterChain} only. */
    public static final String KEYCLOAK_CALLBACK_PATHS = "/internal/keycloak/**";

    /**
     * Keycloak's internal callbacks ({@code /internal/keycloak/**}, D-dev3-15): only a service-account token of the
     * client {@code yhrm.auth.keycloak-callback.client-id} (default {@code yhrm-keycloak-callback}) issued by the shared
     * realm; not a user token, not the backend's admin client. Blank client id = closed. No tenant is bound here: the
     * endpoint binds it from the request. Cluster-internal only (network policy, DevOps).
     */
    @Bean
    @Order(0)
    SecurityFilterChain keycloakCallbackFilterChain(HttpSecurity http,
            @Value("${yhrm.auth.keycloak-callback.client-id:yhrm-keycloak-callback}") String clientId)
            throws Exception {
        ProblemAuthenticationEntryPoint entryPoint = new ProblemAuthenticationEntryPoint();
        http.securityMatcher(KEYCLOAK_CALLBACK_PATHS)
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.anyRequest().access(callbackClient(clientId)))
                .oauth2ResourceServer(o -> o.jwt(Customizer.withDefaults()).authenticationEntryPoint(entryPoint))
                .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint));
        return http.build();
    }

    /** Granted to a client-credentials token of {@code clientId} only (azp and client_id, no user session). */
    static AuthorizationManager<RequestAuthorizationContext> callbackClient(String clientId) {
        return (auth, ctx) -> new AuthorizationDecision(isCallbackClient(auth.get(), clientId));
    }

    static boolean isCallbackClient(Authentication auth, String clientId) {
        if (clientId == null || clientId.isBlank() || !(auth instanceof JwtAuthenticationToken jwt)) {
            return false;
        }
        String azp = jwt.getToken().getClaimAsString("azp");
        String client = jwt.getToken().getClaimAsString("client_id");
        return clientId.equals(azp) && clientId.equals(client) && !jwt.getToken().hasClaim("tenant_id")
                && !jwt.getToken().hasClaim("organization");
    }

    static JwtDecoder platformDecoder(String issuer, String jwkSetUri) {
        if (issuer == null || issuer.isBlank()) {
            return token -> {
                throw new BadJwtException("The operator back-office is not enabled");
            };
        }
        String jwks = jwkSetUri == null || jwkSetUri.isBlank()
                ? issuer.strip() + "/protocol/openid-connect/certs" : jwkSetUri.strip();
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(jwks).build();   // JWKS fetched lazily
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer.strip()));
        return decoder;
    }

    /**
     * Tenant API. Tokens of the shared realm ({@code spring.security.oauth2.resourceserver.jwt.issuer-uri}) and, when
     * {@code yhrm.auth.jwt.dedicated-issuer-prefix} is set (e.g. {@code https://id.yourhrm.vn/realms/yhrm-t-}), of
     * every dedicated tenant realm under it (SP-8 decision c): each issuer is discovered and its JWKS cached on first
     * use. Which realm may act for which tenant is checked by the {@link TenantContextFilter}.
     */
    @Bean
    @Order(2)
    SecurityFilterChain apiSecurityFilterChain(HttpSecurity http, UserAccountResolver userAccountResolver,
            @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri:}") String sharedIssuer,
            @Value("${yhrm.auth.jwt.dedicated-issuer-prefix:}") String dedicatedIssuerPrefix) throws Exception {
        ProblemAuthenticationEntryPoint entryPoint = new ProblemAuthenticationEntryPoint();
        http.csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        // anonymous self-service of the SaaS billing: trial sign-up, signed gateway callbacks
                        // (BR-SAAS-004/016); every handler there is a @PublicEndpoint that checks its own proof
                        .requestMatchers(PUBLIC_PATHS).permitAll()
                        .anyRequest().authenticated())
                .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint))
                // The TenantContextFilter must not be a bean: Boot would also register it as a servlet filter.
                .addFilterAfter(new TenantContextFilter(userAccountResolver, tenantRealms::getIfAvailable),
                        BearerTokenAuthenticationFilter.class);
        if (dedicatedIssuerPrefix == null || dedicatedIssuerPrefix.isBlank()) {
            http.oauth2ResourceServer(o -> o.jwt(Customizer.withDefaults()).authenticationEntryPoint(entryPoint));
        } else {
            http.oauth2ResourceServer(o -> o.authenticationManagerResolver(JwtIssuerAuthenticationManagerResolver
                            .fromTrustedIssuers(trustedTenantIssuers(sharedIssuer, dedicatedIssuerPrefix)))
                    .authenticationEntryPoint(entryPoint));
        }
        return http.build();
    }

    /** The shared realm's issuer, or {@code <prefix><name>} with a dedicated realm name (SP-8 decision c). */
    static Predicate<String> trustedTenantIssuers(String sharedIssuer, String dedicatedIssuerPrefix) {
        String shared = sharedIssuer == null ? "" : sharedIssuer.strip();
        String prefix = dedicatedIssuerPrefix.strip();
        Pattern dedicated = Pattern.compile(Pattern.quote(prefix) + "[a-z0-9-]{1,50}");
        if (!prefix.endsWith("/realms/" + TenantContextFilter.DEDICATED_REALM_PREFIX)) {
            throw new IllegalStateException("yhrm.auth.jwt.dedicated-issuer-prefix must end with /realms/"
                    + TenantContextFilter.DEDICATED_REALM_PREFIX);
        }
        return iss -> iss != null && ((!shared.isEmpty() && shared.equals(iss)) || dedicated.matcher(iss).matches());
    }

    /** Entitlement check for a legal entity found in a body or a record (BR-SAAS-008). */
    @Bean
    EntitlementCheck entitlementCheck(ObjectProvider<LegalEntityLookup> lookups) {
        return new EntitlementCheck(entitlements, lookups);
    }

    /** {@code @RequiresPermission} on any Spring bean method (controllers, application services). */
    @Bean
    @Role(BeanDefinition.ROLE_INFRASTRUCTURE)
    static AuthorizationManagerBeforeMethodInterceptor requiresPermissionInterceptor(
            ObjectProvider<AuthorizationService> authorizationService) {
        Pointcut pointcut = Pointcuts.union(
                new AnnotationMatchingPointcut(null, RequiresPermission.class, true),
                new AnnotationMatchingPointcut(RequiresPermission.class, true));
        var interceptor = new AuthorizationManagerBeforeMethodInterceptor(
                pointcut, new RequiresPermissionAuthorizationManager(authorizationService));
        interceptor.setOrder(AuthorizationInterceptorsOrder.PRE_AUTHORIZE.getOrder());
        return interceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new EndpointDeclarationGuard()).addPathPatterns("/api/**")
                .excludePathPatterns(PLATFORM_PATHS);
        registry.addInterceptor(new PlatformRoleGuard()).addPathPatterns(PLATFORM_PATHS);
        registry.addInterceptor(new EntitlementGuard(entitlements, entitlementCheck))
                .addPathPatterns("/api/**")
                .excludePathPatterns(PLATFORM_PATHS);
        // BR-SAAS-035 / D-dev3-13: @BlockedDuringImpersonation
        registry.addInterceptor(new ImpersonationBlockGuard(supportGrants)).addPathPatterns("/api/**")
                .excludePathPatterns(PLATFORM_PATHS);
        // US-SAAS-002: suspended / locked / unavailable tenants (BR-SAAS-001)
        registry.addInterceptor(new TenantStateGuard(tenantStates)).addPathPatterns("/api/**")
                .excludePathPatterns(PLATFORM_PATHS);
    }
}
