package vn.yourhrm.saas.internal.application.billing;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import vn.yourhrm.shared.auth.api.PlatformOperator;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Self-service work of a Tenant Owner or of an anonymous visitor (plan change, promotion code, online payment, trial
 * sign-up, ownership transfer, BR-SAAS-004/010/011/016/020) changes platform rows (subscriptions, entitlements) on
 * the back-office pool. The row audit of those tables accepts only operator-attributed writes, so the work is bound
 * to the fixed self-service actor {@link #ACTOR}; the platform audit detail names the tenant user (D-dev1-11).
 * A bound tenant context would win over the platform context in the transaction manager, so the work runs on a fresh
 * virtual thread, outside the request's scoped values (the caller passes what it needs, e.g. the tenant id).
 * <p>Conditions (PM, D-dev1-11): the actor id is reserved and cannot sign in ({@link PlatformOperator#SELF_SERVICE_ID},
 * refused by the operator filter); every platform audit event written under it carries the {@link Origin} (tenant,
 * tenant user, request id) in the same transaction ({@code PlatformAudit}); never used by background jobs, which run
 * without an operator.
 */
public final class SelfService {

    /** The pseudo-operator of self-service (never an operator-realm account). */
    public static final UUID ACTOR = PlatformOperator.SELF_SERVICE_ID;

    /** Who asked: the tenant and tenant user of the request (null for an anonymous visitor) and its request id. */
    public record Origin(String purpose, UUID tenantId, UUID tenantUserId, String requestId) {
    }

    private static final ScopedValue<Origin> ORIGIN = ScopedValue.newInstance();

    private SelfService() {
    }

    /** The origin of the self-service work running on this thread. */
    public static Optional<Origin> origin() {
        return ORIGIN.isBound() ? Optional.of(ORIGIN.get()) : Optional.empty();
    }

    public static <T> T call(String purpose, Callable<T> op) {
        Object[] result = new Object[1];
        Throwable[] failure = new Throwable[1];
        Origin origin = TenantContext.optional()
                .map(c -> new Origin(purpose, c.tenantId(), c.userAccountId(), c.requestId()))
                .orElseGet(() -> new Origin(purpose, null, null, UUID.randomUUID().toString()));
        Thread t = Thread.ofVirtual().name("self-service-" + purpose).start(() -> {
            try {
                result[0] = ScopedValue.where(ORIGIN, origin)
                        .call(() -> PlatformContext.callAsOperator("SELF_SERVICE:" + purpose, ACTOR, op));
            } catch (Throwable e) {
                failure[0] = e;
            }
        });
        try {
            t.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for " + purpose, e);
        }
        if (failure[0] instanceof RuntimeException re) {
            throw re;
        }
        if (failure[0] instanceof Error err) {
            throw err;
        }
        if (failure[0] != null) {
            throw new IllegalStateException(failure[0]);
        }
        @SuppressWarnings("unchecked")
        T out = (T) result[0];
        return out;
    }
}
