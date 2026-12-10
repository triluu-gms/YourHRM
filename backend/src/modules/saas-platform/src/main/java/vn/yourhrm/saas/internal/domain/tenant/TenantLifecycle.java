package vn.yourhrm.saas.internal.domain.tenant;

import java.util.Map;
import java.util.Set;
import vn.yourhrm.shared.common.tenancy.TenantStates.Access;

/**
 * The tenant state machine (BR-SAAS-001, US-SAAS-001). The DDL keeps one SUSPENDED state with a suspension mode;
 * the BR names map as Pending Provisioning = PROVISIONING, Suspended-ReadOnly = SUSPENDED + READ_ONLY,
 * Suspended-Locked = SUSPENDED + LOCKED, Terminated-Retention = TERMINATING, Deleted = PURGED (Expired has no DDL
 * state). P1 sets every state by hand; trial expiry, dunning and purge automation are P2.
 */
public final class TenantLifecycle {

    public static final String PROVISIONING = "PROVISIONING";
    public static final String TRIAL = "TRIAL";
    public static final String ACTIVE = "ACTIVE";
    public static final String SUSPENDED = "SUSPENDED";
    public static final String TERMINATING = "TERMINATING";
    public static final String TERMINATED = "TERMINATED";
    public static final String PURGED = "PURGED";
    public static final String READ_ONLY = "READ_ONLY";
    public static final String LOCKED = "LOCKED";

    /** A state plus the suspension mode (null unless SUSPENDED). */
    public record Status(String state, String mode) {

        public Status {
            if (SUSPENDED.equals(state) != (mode != null)) {
                throw new IllegalArgumentException("A suspension mode goes with SUSPENDED only");
            }
            if (mode != null && !READ_ONLY.equals(mode) && !LOCKED.equals(mode)) {
                throw new IllegalArgumentException("Unknown suspension mode " + mode);
            }
        }

        /** API form: ACTIVE, SUSPENDED_READ_ONLY, SUSPENDED_LOCKED, … */
        public static Status parse(String target) {
            if (target == null) {
                throw new IllegalArgumentException("A target state is required");
            }
            return switch (target) {
                case "SUSPENDED_READ_ONLY" -> new Status(SUSPENDED, READ_ONLY);
                case "SUSPENDED_LOCKED" -> new Status(SUSPENDED, LOCKED);
                case PROVISIONING, TRIAL, ACTIVE, TERMINATING, TERMINATED, PURGED -> new Status(target, null);
                default -> throw new IllegalArgumentException("Unknown tenant state " + target);
            };
        }

        public String label() {
            return mode == null ? state : state + "_" + mode;
        }
    }

    private static final Map<String, Set<String>> NEXT = Map.of(
            PROVISIONING, Set.of(TRIAL, ACTIVE, TERMINATED),
            TRIAL, Set.of(ACTIVE, SUSPENDED, TERMINATING),
            ACTIVE, Set.of(SUSPENDED, TERMINATING),
            SUSPENDED, Set.of(ACTIVE, SUSPENDED, TERMINATING),
            TERMINATING, Set.of(ACTIVE, TERMINATED),
            TERMINATED, Set.of(PURGED),
            PURGED, Set.of());

    private TenantLifecycle() {
    }

    /** Whether {@code from → to} is a valid transition (a mode change within SUSPENDED included). */
    public static boolean allowed(Status from, Status to) {
        if (from.equals(to)) {
            return false;
        }
        return NEXT.getOrDefault(from.state(), Set.of()).contains(to.state());
    }

    /** What the state means for access (US-SAAS-002). */
    public static Access access(Status s) {
        return switch (s.state()) {
            case TRIAL, ACTIVE -> Access.FULL;
            case SUSPENDED -> READ_ONLY.equals(s.mode()) ? Access.READ_ONLY : Access.LOCKED;
            case TERMINATING -> Access.LOCKED;
            default -> Access.UNAVAILABLE;
        };
    }
}
