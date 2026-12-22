package vn.yourhrm.core.internal.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.core.internal.application.WorkflowLinkService;
import vn.yourhrm.core.internal.application.WorkflowLinkService.LinkView;
import vn.yourhrm.shared.auth.api.Baseline;
import vn.yourhrm.shared.auth.api.PublicEndpoint;
import vn.yourhrm.shared.workflow.api.WorkflowAction;

/**
 * Approving from an e-mail / Zalo link (BR-CORE-059). No JWT: the signed one-time link travels in the BODY (the SPA
 * page reads it from the URL fragment, which browsers never send), and {@link WorkflowLinkService} authenticates it,
 * binds its tenant and acts as its recipient.
 */
@Baseline("approval link: no session; the signed one-time link binds the tenant and the recipient")
@RestController
@RequestMapping(WorkflowLinkController.BASE)
class WorkflowLinkController {

    static final String BASE = "/api/v1/core/workflow-links";

    private final WorkflowLinkService links;

    WorkflowLinkController(WorkflowLinkService links) {
        this.links = links;
    }

    record OpenRequest(@NotBlank @Size(max = 400) String token) {
    }

    record ActRequest(@NotBlank @Size(max = 400) String token, @NotNull WorkflowAction action,
            @Size(max = 4000) String comment) {
    }

    @PostMapping("/open")
    @PublicEndpoint(reason = "approval link: the signed one-time link in the body authenticates the call")
    public LinkView open(@Valid @RequestBody OpenRequest req) {
        return links.open(req.token());
    }

    @PostMapping("/act")
    @PublicEndpoint(reason = "approval link: the signed one-time link in the body authenticates the call")
    public LinkView act(@Valid @RequestBody ActRequest req, HttpServletRequest request) {
        return links.act(req.token(), req.action(), req.comment(), ClientInfoResolver.web(request));
    }

    /** The links' own security chain: no JWT, stateless, CSRF off (no cookies are used). */
    @Configuration(proxyBeanMethods = false)
    static class Security {

        @Bean
        @Order(1)
        SecurityFilterChain workflowLinkFilterChain(HttpSecurity http) throws Exception {
            http.securityMatcher(BASE + "/**")
                    .csrf(csrf -> csrf.disable())
                    .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                    .authorizeHttpRequests(a -> a.anyRequest().permitAll());
            return http.build();
        }
    }
}
