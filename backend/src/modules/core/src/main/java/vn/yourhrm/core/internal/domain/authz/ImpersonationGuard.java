package vn.yourhrm.core.internal.domain.authz;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * What an operator viewing as a tenant user may never do (BR-SAAS-035), whatever the grant mode: approve or reject
 * workflow tasks, change the user's password, MFA or sessions, release or pay payroll, sign documents; and, by
 * D-dev3-07/08, export or download data, create / rotate / revoke API keys, secrets or webhooks, and the owner-only
 * actions (offboarding, ownership transfer, plan / payment changes). Read-only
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

    /**
     * Any request, reads included (D-dev3-07): data leaving the product while viewing as a user (list / report exports,
     * output file downloads, tenant export, DSR export, bank files).
     */
    private static final Pattern EXPORT = Pattern.compile(
            "(/(export|exports|download|downloads|bank-files?)(/|$|\\.))|\\.(csv|xlsx|xls|zip)$");
    /** Writes that create or change an outbound credential or channel (D-dev3-07): API keys / clients, secrets, webhooks. */
    private static final Pattern CREDENTIAL = Pattern.compile(
            "/(api-clients?|api-keys?|oauth-clients?|client-secrets?|secrets?|rotate|webhooks?|webhook-subscriptions?)(/|$)");
    /**
     * Writes only the tenant owner may do (D-dev3-08): offboarding, ownership transfer, plan / subscription / payment
     * changes. Refused for every impersonation (a non-owner cannot do them anyway), so the guard needs no role lookup.
     * Approving a support grant is a workflow task or an {@code approve} segment, refused above.
     */
    private static final Pattern OWNER_ONLY = Pattern.compile(
            "/(offboarding|termination|terminate|ownership|ownership-transfers?|transfer-ownership|subscription|"
                    + "subscriptions|plan|plans|plan-change|billing|payment-methods?|checkout|invoices?)(/|$)");

    /** Refusal codes that answer 403 {@code blocked-during-impersonation} (the others: the grant problem). */
    public static final Set<String> BLOCKED = Set.of("IMPERSONATION_BLOCKED_ACTION", "IMPERSONATION_BLOCKED_EXPORT",
            "IMPERSONATION_BLOCKED_CREDENTIAL", "IMPERSONATION_BLOCKED_OWNER_ACTION");

    private ImpersonationGuard() {
    }

    /** Why the request is refused while impersonating, or null when it may run. */
    public static String refusal(String method, String path, boolean readWrite) {
        String m = method == null ? "GET" : method.toUpperCase(Locale.ROOT);
        String p = path == null ? "" : path.toLowerCase(Locale.ROOT);
        boolean safe = SAFE_METHODS.contains(m);
        if (!safe && (BLOCKED_PREFIXES.stream().anyMatch(p::startsWith) || BLOCKED_SEGMENT.matcher(p).find())) {
            return "IMPERSONATION_BLOCKED_ACTION";
        }
        if (EXPORT.matcher(p).find()) {
            return "IMPERSONATION_BLOCKED_EXPORT";
        }
        if (safe) {
            return null;
        }
        if (CREDENTIAL.matcher(p).find()) {
            return "IMPERSONATION_BLOCKED_CREDENTIAL";
        }
        if (OWNER_ONLY.matcher(p).find()) {
            return "IMPERSONATION_BLOCKED_OWNER_ACTION";
        }
        return readWrite ? null : "IMPERSONATION_READ_ONLY";
    }

    /** Permissions kept in the impersonated snapshot: never an APPROVE (approval, pay release) or ADMIN action. */
    public static boolean permissionAllowed(String action) {
        return !"APPROVE".equals(action) && !"ADMIN".equals(action);
    }
}
