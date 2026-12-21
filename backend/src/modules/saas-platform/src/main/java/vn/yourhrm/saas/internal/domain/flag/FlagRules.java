package vn.yourhrm.saas.internal.domain.flag;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * How a feature flag stands for one tenant and user (BR-SAAS-009). Pure: the service feeds it the flag, the tenant's
 * ring / plan / opt-in and the operator's tenant rule. Order (first match wins):
 * <ol>
 *   <li>kill-switch: OFF everywhere ({@code KILLED});</li>
 *   <li>operator's tenant rule: forced off ({@code TENANT_OFF}), on for the tenant ({@code TENANT}), or on for the
 *       users of the named groups ({@code USER_GROUP}; other users go on down the list);</li>
 *   <li>global ({@code GLOBAL}), release ring ({@code RING}), plan ({@code PLAN}), announced date ({@code DATE}),
 *       early opt-in ({@code OPT_IN}), percentage rollout ({@code PERCENT});</li>
 *   <li>otherwise {@code OFF}.</li>
 * </ol>
 * The configuration toggles of US-SAAS-072 are flags with only rings, a date and opt-in: they decide as before.
 */
public final class FlagRules {

    private FlagRules() {
    }

    /** A flag as evaluated (from the database row, or from configuration when there is no row). */
    public record Flag(String key, String module, String descriptionVi, String descriptionEn, boolean enabledGlobally,
            List<String> rings, List<String> plans, LocalDate effectiveFrom, boolean optIn, int rolloutPercent,
            boolean killed, String killReason, String source) {

        public Flag {
            rings = rings == null ? List.of() : List.copyOf(rings);
            plans = plans == null ? List.of() : List.copyOf(plans);
        }
    }

    /** An operator's rule for one tenant: {@code enabled} false = forced off; groups empty = the whole tenant. */
    public record Target(boolean enabled, Set<String> userGroups, String reason) {

        public Target {
            userGroups = userGroups == null ? Set.of() : Set.copyOf(userGroups);
        }
    }

    /** The tenant's side: ring, plan code (null without a subscription), opted in, operator rule (null = none). */
    public record TenantSide(UUID tenantId, String ring, String planCode, boolean optedIn, Target target) {
    }

    public record Decision(boolean on, String reason) {
    }

    /**
     * @param userGroups role codes of the current user, asked only when a group rule needs them (null supplier or
     *                   value = no user: the rule does not match)
     */
    public static Decision decide(Flag f, TenantSide t, LocalDate today, Supplier<Set<String>> userGroups) {
        if (f.killed()) {
            return new Decision(false, "KILLED");
        }
        Target target = t.target();
        if (target != null) {
            if (!target.enabled()) {
                return new Decision(false, "TENANT_OFF");
            }
            if (target.userGroups().isEmpty()) {
                return new Decision(true, "TENANT");
            }
            Set<String> mine = userGroups == null ? null : userGroups.get();
            if (mine != null && mine.stream().anyMatch(target.userGroups()::contains)) {
                return new Decision(true, "USER_GROUP");
            }
        }
        if (f.enabledGlobally()) {
            return new Decision(true, "GLOBAL");
        }
        if (t.ring() != null && f.rings().contains(t.ring())) {
            return new Decision(true, "RING");
        }
        if (t.planCode() != null && f.plans().contains(t.planCode())) {
            return new Decision(true, "PLAN");
        }
        if (f.effectiveFrom() != null && !today.isBefore(f.effectiveFrom())) {
            return new Decision(true, "DATE");
        }
        if (f.optIn() && t.optedIn()) {
            return new Decision(true, "OPT_IN");
        }
        if (f.rolloutPercent() > 0 && bucket(f.key(), t.tenantId()) < f.rolloutPercent()) {
            return new Decision(true, "PERCENT");
        }
        return new Decision(false, "OFF");
    }

    /**
     * Stable bucket 0..99 of a tenant for a flag: raising the percentage only adds tenants, and a tenant's bucket
     * differs between flags (so the same tenants are not always first).
     */
    public static int bucket(String key, UUID tenantId) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256")
                    .digest((key + ":" + tenantId).getBytes(StandardCharsets.UTF_8));
            int v = ((h[0] & 0xff) << 24) | ((h[1] & 0xff) << 16) | ((h[2] & 0xff) << 8) | (h[3] & 0xff);
            return Integer.remainderUnsigned(v, 100);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
