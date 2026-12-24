package vn.yourhrm.shared.auth.api;

import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import vn.yourhrm.shared.auth.api.spi.LegalEntityLookup;
import vn.yourhrm.shared.common.entitlement.Entitlements;
import vn.yourhrm.shared.common.entitlement.Entitlements.Access;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Entitlement check for a legal entity the request does not name as {@code legalEntityId} (BR-SAAS-008): one that sits
 * in the body or follows from a record (a pay group, a run, an attendance period). {@link Entitled} on the endpoint
 * still checks the tenant; a service calls this once it knows the legal entity. Without an {@code Entitlements}
 * implementation nothing is refused, as for {@link Entitled}.
 */
public final class EntitlementCheck {

    private final ObjectProvider<Entitlements> entitlements;
    private final ObjectProvider<LegalEntityLookup> lookups;

    public EntitlementCheck(ObjectProvider<Entitlements> entitlements, ObjectProvider<LegalEntityLookup> lookups) {
        this.entitlements = entitlements;
        this.lookups = lookups;
    }

    /** A change to record {@code id} of {@code kind} (e.g. {@code pay.pay-group}): checked for its legal entity. */
    public void requireChange(String featureKey, String kind, UUID id) {
        requireChange(featureKey, id == null ? null : legalEntityOf(kind, id).orElse(null));
    }

    /**
     * The legal entity of record {@code id} of {@code kind}, through the {@link LegalEntityLookup} that answers that
     * kind; fails (a programming error) when no module answers it.
     */
    public Optional<UUID> legalEntityOf(String kind, UUID id) {
        return lookups.orderedStream().filter(l -> l.kinds().contains(kind)).findFirst()
                .orElseThrow(() -> new IllegalStateException("No LegalEntityLookup answers record kind " + kind))
                .legalEntityOf(kind, id);
    }

    /**
     * For background work (jobs, bus consumers): true when {@code featureKey} is entitled today for
     * {@code legalEntityId} (null = tenant-wide or for at least one legal entity). An ended feature answers false: its
     * data stays as it is, no new work is created in it. Without an {@code Entitlements} implementation, true.
     */
    public boolean isEnabled(String featureKey, UUID legalEntityId) {
        return access(featureKey, legalEntityId) == Access.ENABLED;
    }

    /** A change for {@code legalEntityId}: {@code featureKey} must be entitled today. */
    public void requireChange(String featureKey, UUID legalEntityId) {
        refusal(access(featureKey, legalEntityId), false, featureKey, legalEntityId);
    }

    /** A read for {@code legalEntityId}: {@code featureKey} must be entitled today or have been (read-only). */
    public void requireRead(String featureKey, UUID legalEntityId) {
        refusal(access(featureKey, legalEntityId), true, featureKey, legalEntityId);
    }

    private Access access(String featureKey, UUID legalEntityId) {
        Entitlements e = entitlements.getIfAvailable();
        return e == null ? Access.ENABLED : e.access(featureKey, legalEntityId);
    }

    private static void refusal(Access access, boolean read, String featureKey, UUID legalEntityId) {
        String[] problem = problem(access, read, featureKey, legalEntityId);
        if (problem != null) {
            throw new ApiException(HttpStatus.FORBIDDEN, problem[0], problem[1]);
        }
    }

    /**
     * The problem code and message refusing {@code access} for a read ({@code read}) or a change, or null when it is
     * allowed: {@code feature-read-only} for a change to an ended feature, {@code feature-not-entitled} otherwise.
     */
    public static String[] problem(Access access, boolean read, String featureKey, UUID legalEntityId) {
        if (access == Access.ENABLED || (access == Access.READ_ONLY && read)) {
            return null;
        }
        String of = legalEntityId == null ? "this tenant" : "legal entity " + legalEntityId;
        return access == Access.READ_ONLY
                ? new String[] {"feature-read-only",
                        "The subscription of " + of + " to " + featureKey + " has ended: its data can be read, not changed"}
                : new String[] {"feature-not-entitled", "The subscription of " + of + " does not include " + featureKey};
    }
}
