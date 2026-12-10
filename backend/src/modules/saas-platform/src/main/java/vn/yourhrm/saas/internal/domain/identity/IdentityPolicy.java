package vn.yourhrm.saas.internal.domain.identity;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A tenant's identity policy ({@code saas.identity_policy}): password rules (BR-SAAS-038, US-SAAS-022), MFA by role
 * (BR-SAAS-039, US-SAAS-024), session limits (BR-SAAS-043, US-SAAS-025) and ESS activation (BR-SAAS-045,
 * US-SAAS-028). Product rules, not legal values. {@link #validate()} mirrors the table's CHECK constraints so a wrong
 * value is a 422 with every problem listed, not a constraint error.
 *
 * @param mfaExtraRoleCodes  roles that need MFA on top of the privileged roles Core reports
 * @param sessionMaxConcurrent null = no cap
 * @param passwordMaxAgeDays null = passwords never expire
 */
public record IdentityPolicy(
        int passwordMinLength, int passwordMinUpper, int passwordMinLower, int passwordMinDigits,
        int passwordMinSpecial, int passwordHistory, Integer passwordMaxAgeDays, boolean passwordBreachedCheck,
        int lockoutMaxFailures, int lockoutMinutes,
        Set<String> mfaExtraRoleCodes, boolean mfaEssRequired, boolean mfaEmailOtpAllowed,
        int sessionIdleMinutes, int sessionMaxHours, Integer sessionMaxConcurrent,
        int activationLinkHours, int activationMaxResends) {

    /** US-SAAS-022: the minimum length a tenant may set (default 10). */
    public static final int MIN_PASSWORD_LENGTH_FLOOR = 8;

    private static final Pattern ROLE_CODE = Pattern.compile("^[A-Z][A-Z0-9_]{0,63}$");

    public IdentityPolicy {
        mfaExtraRoleCodes = mfaExtraRoleCodes == null ? Set.of() : Set.copyOf(new LinkedHashSet<>(mfaExtraRoleCodes));
    }

    /** Product defaults (US-SAAS-022 / 025 / 028): length 10, history 5, lockout 5 / 15 min, idle 30 min. */
    public static IdentityPolicy defaults() {
        return new IdentityPolicy(10, 1, 1, 1, 0, 5, null, true, 5, 15, Set.of(), false, true, 30, 10, null, 72, 3);
    }

    /** Every rule the policy breaks, keyed by field; empty = valid. */
    public Map<String, String> violations() {
        Map<String, String> v = new LinkedHashMap<>();
        if (passwordMinLength < MIN_PASSWORD_LENGTH_FLOOR || passwordMinLength > 128) {
            v.put("passwordMinLength", "must be between " + MIN_PASSWORD_LENGTH_FLOOR + " and 128");
        }
        if (passwordMinUpper < 0 || passwordMinLower < 0 || passwordMinDigits < 0 || passwordMinSpecial < 0) {
            v.put("complexity", "character class minimums cannot be negative");
        } else if (passwordMinUpper + passwordMinLower + passwordMinDigits + passwordMinSpecial > passwordMinLength) {
            v.put("complexity", "the character class minimums add up to more than the minimum length");
        }
        if (passwordHistory < 0 || passwordHistory > 24) {
            v.put("passwordHistory", "must be between 0 and 24");
        }
        if (passwordMaxAgeDays != null && (passwordMaxAgeDays < 1 || passwordMaxAgeDays > 3650)) {
            v.put("passwordMaxAgeDays", "must be between 1 and 3650, or empty for no expiry");
        }
        if (lockoutMaxFailures < 3 || lockoutMaxFailures > 20) {
            v.put("lockoutMaxFailures", "must be between 3 and 20");
        }
        if (lockoutMinutes < 1 || lockoutMinutes > 1440) {
            v.put("lockoutMinutes", "must be between 1 and 1440");
        }
        List<String> badRoles = new ArrayList<>();
        for (String r : mfaExtraRoleCodes) {
            if (r == null || !ROLE_CODE.matcher(r).matches()) {
                badRoles.add(String.valueOf(r));
            }
        }
        if (!badRoles.isEmpty()) {
            v.put("mfaExtraRoleCodes", "not role codes: " + badRoles);
        }
        if (sessionIdleMinutes < 5 || sessionIdleMinutes > 720) {
            v.put("sessionIdleMinutes", "must be between 5 and 720");
        }
        if (sessionMaxHours < 1 || sessionMaxHours > 720) {
            v.put("sessionMaxHours", "must be between 1 and 720");
        } else if (sessionIdleMinutes > sessionMaxHours * 60) {
            v.put("sessionIdleMinutes", "cannot be longer than the absolute session lifetime");
        }
        if (sessionMaxConcurrent != null && (sessionMaxConcurrent < 1 || sessionMaxConcurrent > 50)) {
            v.put("sessionMaxConcurrent", "must be between 1 and 50, or empty for no cap");
        }
        if (activationLinkHours < 1 || activationLinkHours > 720) {
            v.put("activationLinkHours", "must be between 1 and 720");
        }
        if (activationMaxResends < 0 || activationMaxResends > 20) {
            v.put("activationMaxResends", "must be between 0 and 20");
        }
        return v;
    }

    /** MFA is required for a holder of {@code roles} (privileged = Core's list) or, if the tenant says so, any ESS user. */
    public boolean mfaRequired(Set<String> roles, Set<String> privileged, boolean essUser) {
        for (String r : roles) {
            if (privileged.contains(r) || mfaExtraRoleCodes.contains(r)) {
                return true;
            }
        }
        return mfaEssRequired && essUser;
    }
}
