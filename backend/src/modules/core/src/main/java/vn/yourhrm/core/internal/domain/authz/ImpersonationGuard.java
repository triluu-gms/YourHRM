package vn.yourhrm.core.internal.domain.authz;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What an operator viewing as a tenant user may never do (BR-SAAS-035), whatever the grant mode: approve or reject
 * workflow tasks, change the user's password, MFA or sessions, release or pay payroll, sign documents. Read-only
 * impersonation (the default) also refuses every other write. Checked on the request (method + path) before anything
 * runs; the permission snapshot drops APPROVE permissions as well ({@link #permissionAllowed}).
 */
public final class ImpersonationGuard {

    private static final Set<String> SAFE_METHODS = Set.of("GET", "HEAD", "OPTIONS");
    /** Path prefixes refused for any write while impersonating. */
    private static final Set<String> BLOCKED_PREFIXES = Set.of(
            "/api/v1/core/workflow/tasks",      // approvals / rejections / delegation of the user's tasks
            "/api/v1/core/workflow/delegations",
            "/api/v1/saas/identity/me",         // password, MFA, sessions of the user
            "/api/v1/saas/identity/credentials");
    /** Any write whose path has one of these segments: approval, pay release / payment, bank files, signing, credentials. */
    private static final Pattern BLOCKED_SEGMENT = Pattern.compile(
            "/(approve|approval|approvals|reject|release|publish|pay|payment|payments|disburse|bank-files?|sign|"
                    + "signature|signatures|e-sign|password|mfa|otp|credentials)(/|$)");

    private ImpersonationGuard() {
    }

    /** Why the request is refused while impersonating, or null when it may run. */
    public static String refusal(String method, String path, boolean readWrite) {
        String m = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
        if (SAFE_METHODS.contains(m)) {
            return null;
        }
        String p = path == null ? "" : path.toLowerCase(Locale.ROOT);
        if (BLOCKED_PREFIXES.stream().anyMatch(p::startsWith) || BLOCKED_SEGMENT.matcher(p).find()) {
            return "IMPERSONATION_BLOCKED_ACTION";
        }
        return readWrite ? null : "IMPERSONATION_READ_ONLY";
    }

    /** Permissions kept in the impersonated snapshot: never an APPROVE (approval, pay release) or ADMIN action. */
    public static boolean permissionAllowed(String action) {
        return !"APPROVE".equals(action) && !"ADMIN".equals(action);
    }
}
