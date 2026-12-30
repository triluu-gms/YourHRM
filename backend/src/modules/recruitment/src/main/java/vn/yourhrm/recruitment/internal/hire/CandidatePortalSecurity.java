package vn.yourhrm.recruitment.internal.hire;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Security chain of the candidate portal ({@code /api/v1/recruitment/portal/**}, C25 stand-in, NFR-REC-011): a
 * candidate has no Keycloak account, so the chain admits the request without a JWT and the portal service
 * authenticates the signed magic link / session itself ({@link PortalTokens}) and binds the link's tenant. Stateless,
 * no cookies. Every other path stays on the tenant API chain (JWT).
 */
@Configuration(proxyBeanMethods = false)
class CandidatePortalSecurity {

    static final String PATHS = "/api/v1/recruitment/portal/**";

    @Bean
    @Order(0)
    SecurityFilterChain candidatePortalFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher(PATHS)
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.anyRequest().permitAll());
        return http.build();
    }
}
