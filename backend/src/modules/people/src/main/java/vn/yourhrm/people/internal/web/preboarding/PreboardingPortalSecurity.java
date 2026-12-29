package vn.yourhrm.people.internal.web.preboarding;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Security chain of the pre-hire portal ({@code /api/v1/people/preboarding-portal/**}, BR-PPL-061): a new hire has no
 * account yet, so the chain admits the request without a JWT and {@code PreboardingPortalService} authenticates the
 * signed link / session itself and binds the link's tenant. Stateless, no cookies. Same model as Recruitment's
 * candidate portal.
 */
@Configuration(proxyBeanMethods = false)
class PreboardingPortalSecurity {

    static final String PATHS = "/api/v1/people/preboarding-portal/**";

    @Bean
    @Order(1)
    SecurityFilterChain preboardingPortalFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher(PATHS)
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.anyRequest().permitAll());
        return http.build();
    }
}
