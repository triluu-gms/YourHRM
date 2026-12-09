package vn.yourhrm.saas.internal.web.reporting;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

/**
 * Step-up evidence of the current request (ADR-0005, US-SAAS-052 "step-up for bank files"), read from the validated
 * JWT as People's and Payroll's ESS checks do: {@code acr} (or an {@code amr} entry) must be one of
 * {@code yhrm.reporting.step-up.acr-values} (default {@code step-up,mfa}) and {@code auth_time} at most
 * {@code yhrm.reporting.step-up.max-age} old (default 5 minutes). The evidence names the level, the time and the token
 * id, never a personal value; a value sent by the client is never trusted.
 */
@Component
class StepUpEvidence {

    private final List<String> accepted;
    private final Duration maxAge;
    private final Clock clock;

    StepUpEvidence(@Value("${yhrm.reporting.step-up.acr-values:step-up,mfa}") String accepted,
            @Value("${yhrm.reporting.step-up.max-age:PT5M}") Duration maxAge) {
        this.accepted = Arrays.stream(accepted.split(",")).map(String::strip).filter(s -> !s.isEmpty()).toList();
        this.maxAge = maxAge;
        this.clock = Clock.systemUTC();
    }

    /** The evidence, or null when the session is not (recently) step-up authenticated. */
    String current() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof JwtAuthenticationToken token)) {
            return null;
        }
        Jwt jwt = token.getToken();
        String acr = jwt.getClaimAsString("acr");
        List<String> amr = jwt.hasClaim("amr") ? jwt.getClaimAsStringList("amr") : List.of();
        String level = acr != null && accepted.contains(acr) ? acr
                : amr.stream().filter(accepted::contains).findFirst().orElse(null);
        if (level == null) {
            return null;
        }
        Instant authTime = instant(jwt.getClaims().get("auth_time"));
        if (authTime == null || authTime.isBefore(clock.instant().minus(maxAge))) {
            return null;
        }
        String session = jwt.getId() != null ? jwt.getId() : jwt.getClaimAsString("sid");
        return "acr=" + level + ";auth_time=" + authTime.getEpochSecond() + (session == null ? "" : ";jti=" + session);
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
}
