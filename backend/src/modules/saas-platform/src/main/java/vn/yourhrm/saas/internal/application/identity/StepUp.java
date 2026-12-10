package vn.yourhrm.saas.internal.application.identity;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Step-up check of SaaS's sensitive identity actions (ADR-0005 §4, US-SAAS-023 "reset MFA with step-up"), the same
 * way People's bank-account {@code StepUpVerifier} does it: the access token must carry {@code acr} 2 or 3 (or an
 * {@code amr} of {@code otp} / {@code mfa}) and an {@code auth_time} no older than
 * {@code yhrm.saas.identity.step-up-max-age}. Otherwise 403 {@code step-up-required}; the shell re-authenticates
 * with {@code acr_values} and retries.
 */
@Component
public class StepUp {

    private static final Set<String> ACR = Set.of("2", "3", "step-up");
    private static final Set<String> AMR = Set.of("otp", "mfa");

    private final BusinessClock clock;
    private final Duration maxAge;

    StepUp(BusinessClock clock, @Value("${yhrm.saas.identity.step-up-max-age:5m}") Duration maxAge) {
        this.clock = clock;
        this.maxAge = maxAge;
    }

    /** The step-up evidence ({@code acr}, {@code auth_time}) of the current request, or 403. */
    public String require() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof JwtAuthenticationToken token)) {
            throw stepUp("No bearer token");
        }
        Jwt jwt = token.getToken();
        String acr = jwt.getClaimAsString("acr");
        List<String> amr = jwt.hasClaim("amr") ? jwt.getClaimAsStringList("amr") : List.of();
        String level = acr != null && ACR.contains(acr) ? "acr=" + acr
                : amr.stream().filter(AMR::contains).findFirst().map(a -> "amr=" + a).orElse(null);
        if (level == null) {
            throw stepUp("The session is not MFA authenticated");
        }
        Instant authTime = instant(jwt.getClaims().get("auth_time"));
        if (authTime == null || authTime.isBefore(clock.now().minus(maxAge))) {
            throw stepUp("The MFA authentication is older than " + maxAge.toSeconds() + " seconds");
        }
        return level + ";auth_time=" + authTime.getEpochSecond();
    }

    private static Instant instant(Object claim) {
        if (claim instanceof Instant i) {
            return i;
        }
        if (claim instanceof Number n) {
            return Instant.ofEpochSecond(n.longValue());
        }
        if (claim instanceof String s && s.matches("\\d+")) {
            return Instant.ofEpochSecond(Long.parseLong(s));
        }
        return null;
    }

    private static ApiException stepUp(String why) {
        return new ApiException(HttpStatus.FORBIDDEN, "step-up-required",
                why + "; re-authenticate with MFA and retry", Map.of("reason", why));
    }
}
