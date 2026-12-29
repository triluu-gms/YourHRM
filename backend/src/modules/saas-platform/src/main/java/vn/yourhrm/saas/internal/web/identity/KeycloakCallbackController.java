package vn.yourhrm.saas.internal.web.identity;

import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import vn.yourhrm.saas.internal.application.identity.SsoLinkCallbackService;
import vn.yourhrm.saas.internal.application.identity.SsoLinkCallbackService.Answer;
import vn.yourhrm.shared.auth.api.PublicEndpoint;

/**
 * Internal endpoint for Keycloak only (D-dev3-15): the first-broker-login step {@code yhrm-sso-jit-link} asks which
 * existing user a first SSO sign-in belongs to. Outside {@code /api}: served by its own security filter chain, which
 * accepts only service-account tokens of the client {@code yhrm-keycloak-callback} (never a user, never the backend's
 * admin client). Cluster-internal only (network policy: DevOps).
 */
@RestController
@RequestMapping("/internal/keycloak")
class KeycloakCallbackController {

    record SsoLinkRequest(String brokerAlias, String claimType, String claimValue, boolean emailVerified) {
    }

    private final SsoLinkCallbackService callback;

    KeycloakCallbackController(SsoLinkCallbackService callback) {
        this.callback = callback;
    }

    @PostMapping("/sso-link")
    @PublicEndpoint(reason = "Keycloak callback: no tenant user; the filter chain admits the yhrm-keycloak-callback "
            + "client only")
    Answer ssoLink(@RequestBody SsoLinkRequest req) {
        return callback.decide(req.brokerAlias(), req.claimType(), req.claimValue(), req.emailVerified(),
                UUID.randomUUID().toString());
    }
}
