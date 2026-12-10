package vn.yourhrm.payroll.internal.web;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.payroll.internal.application.payslip.PayslipSettings;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Step-up check of the sensitive Payroll ESS actions: payslip password set/reset (US-PAY-095, decision P15-03) and the
 * PIT finalisation authorisation (US-PAY-079). Neither the shared auth layer nor Core exposes the step-up level yet,
 * so, as People does for ESS bank changes, the validated JWT of the request is read: {@code acr} (or one of
 * {@code amr}) must be one of {@link PayslipSettings#STEP_UP_ACR} and {@code auth_time} at most
 * {@link PayslipSettings#STEP_UP_MAX_AGE} seconds old; otherwise 403 {@code step-up-required} (the ESS shell then
 * re-authenticates and retries). The evidence is built here from the token, {@code acr}, {@code auth_time} and the
 * token id, no PII: a value sent by the client is never trusted as evidence.
 */
@Component
public class EssStepUp {

    private final Settings settings;
    private final BusinessClock clock;

    EssStepUp(Settings settings, BusinessClock clock) {
        this.settings = settings;
        this.clock = clock;
    }

    /** The step-up evidence of the current request, or 403 {@code step-up-required}. */
    public String require() {
        Check c = check();
        if (c.evidence() == null) {
            throw stepUp(c.reason());
        }
        return c.evidence();
    }

    /** The step-up evidence of the current request, or {@code null} when the session is not step-up authenticated. */
    public String optional() {
        return check().evidence();
    }

    private record Check(String evidence, String reason) {
    }

    private Check check() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (!(auth instanceof JwtAuthenticationToken token)) {
            return new Check(null, "No bearer token");
        }
        Jwt jwt = token.getToken();
        Object configured = settings.value(PayslipSettings.STEP_UP_ACR, Settings.Scope.tenant(), clock.today());
        List<String> accepted = configured instanceof Collection<?> c ? c.stream().map(String::valueOf).toList()
                : List.of(String.valueOf(configured));
        long maxAge = settings.longValue(PayslipSettings.STEP_UP_MAX_AGE, Settings.Scope.tenant(), clock.today());
        String acr = jwt.getClaimAsString("acr");
        List<String> amr = jwt.hasClaim("amr") ? jwt.getClaimAsStringList("amr") : List.of();
        String level = acr != null && accepted.contains(acr) ? acr
                : amr.stream().filter(accepted::contains).findFirst().orElse(null);
        if (level == null) {
            return new Check(null, "The session is not step-up authenticated");
        }
        Instant authTime = instant(jwt.getClaims().get("auth_time"));
        if (authTime == null || authTime.isBefore(clock.now().minusSeconds(maxAge))) {
            return new Check(null, "The step-up authentication is older than " + maxAge + " seconds");
        }
        String session = jwt.getId() != null ? jwt.getId() : jwt.getClaimAsString("sid");
        return new Check("acr=" + level + ";auth_time=" + authTime.getEpochSecond()
                + (session == null ? "" : ";jti=" + session), null);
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
                why + "; re-authenticate with step-up, then retry", Map.of("reason", why));
    }
}
