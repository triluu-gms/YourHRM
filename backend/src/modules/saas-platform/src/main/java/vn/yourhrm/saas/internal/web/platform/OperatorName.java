package vn.yourhrm.saas.internal.web.platform;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** The signed-in operator's display name from the operator-realm token ({@code name}, else {@code preferred_username}). */
final class OperatorName {

    private OperatorName() {
    }

    static String current() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth instanceof JwtAuthenticationToken jwt) {
            String name = jwt.getToken().getClaimAsString("name");
            if (name == null || name.isBlank()) {
                name = jwt.getToken().getClaimAsString("preferred_username");
            }
            return name;
        }
        return null;
    }
}
