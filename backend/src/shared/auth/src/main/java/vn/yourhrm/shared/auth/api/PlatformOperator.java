package vn.yourhrm.shared.auth.api;

import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;

/**
 * A platform operator signed in to the operator back-office (BR-SAAS-033, architecture-overview §security: operator
 * realm, no tenant claim). Bound for one request under {@code /api/v1/platform/**}; never together with a
 * {@code TenantContext}. Acting inside a tenant needs a support grant instead (BR-CORE-041), which is a different
 * token and a different path.
 *
 * @param operatorId the operator's identity ({@code sub} of the operator-realm token)
 * @param roles      platform roles of the operator realm ({@code realm_access.roles}), e.g. {@link #LEGAL_AUTHOR}
 */
public record PlatformOperator(UUID operatorId, Set<String> roles) {

    /** Drafts legal parameter packs and their values (P10 step 1). */
    public static final String LEGAL_AUTHOR = "LEGAL_AUTHOR";

    /**
     * Reserved operator id of tenant self-service writes (SaaS {@code SelfService.ACTOR}, D-dev1-11): no operator
     * account may carry it, so a token with this subject is refused.
     */
    public static final UUID SELF_SERVICE_ID = UUID.fromString("00000000-0000-7000-8000-000000005e1f");
    /** Signs a pack off after the golden test run (consultant sign-off, P10 step 3); never the pack's author. */
    public static final String LEGAL_APPROVER = "LEGAL_APPROVER";
    /** Publishes an approved pack (P10 step 4). */
    public static final String LEGAL_PUBLISHER = "LEGAL_PUBLISHER";
    /** Manages subscriptions and entitlements of tenants (BR-SAAS-008). */
    public static final String COMMERCIAL_ADMIN = "COMMERCIAL_ADMIN";
    /** Runs the platform: job queue health, replays or discards DEAD jobs, partition maintenance on demand. */
    public static final String PLATFORM_OPS = "PLATFORM_OPS";
    /** Asks tenants for support grants and works under them (BR-SAAS-033, US-SAAS-016). */
    public static final String SUPPORT_AGENT = "SUPPORT_AGENT";
    /** Drafts global master-data releases (BR-SAAS-032, US-SAAS-014). */
    public static final String MASTER_DATA_AUTHOR = "MASTER_DATA_AUTHOR";
    /** Reviews and publishes a master-data release drafted by someone else (four eyes, US-SAAS-015). */
    public static final String MASTER_DATA_APPROVER = "MASTER_DATA_APPROVER";
    /**
     * Vendor security officer: reads the platform audit chain and the operator access report (BR-SAAS-085,
     * US-SAAS-020) and keeps the breach-incident register and its notifications (BR-SAAS-084).
     */
    public static final String SECURITY_OFFICER = "SECURITY_OFFICER";

    private static final ScopedValue<PlatformOperator> CURRENT = ScopedValue.newInstance();

    public PlatformOperator {
        Objects.requireNonNull(operatorId, "operatorId");
        roles = Set.copyOf(roles);
    }

    public boolean hasAnyRole(String... wanted) {
        for (String r : wanted) {
            if (roles.contains(r)) {
                return true;
            }
        }
        return false;
    }

    public static Optional<PlatformOperator> optional() {
        return CURRENT.isBound() ? Optional.of(CURRENT.get()) : Optional.empty();
    }

    /** The bound operator; fails outside an operator request. */
    public static PlatformOperator current() {
        return optional().orElseThrow(() -> new IllegalStateException("No platform operator is signed in"));
    }

    public static <T> T callWith(PlatformOperator operator, Callable<T> op) throws Exception {
        return ScopedValue.where(CURRENT, operator).call(op::call);
    }
}
