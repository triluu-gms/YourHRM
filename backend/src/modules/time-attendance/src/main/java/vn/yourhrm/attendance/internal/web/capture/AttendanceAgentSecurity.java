package vn.yourhrm.attendance.internal.web.capture;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * P2C Dev3: security chain of the connector agent API ({@code /api/v1/attendance/agent/**}): the agent has no user
 * account, so the chain admits the request without a JWT and {@code AgentApiService} authenticates the device
 * credential and binds its tenant. Stateless, no cookies, like the People / Recruitment portals.
 */
@Configuration(proxyBeanMethods = false)
class AttendanceAgentSecurity {

    static final String PATHS = "/api/v1/attendance/agent/**";

    @Bean
    @Order(1)
    SecurityFilterChain attendanceAgentFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher(PATHS)
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.anyRequest().permitAll());
        return http.build();
    }
}
