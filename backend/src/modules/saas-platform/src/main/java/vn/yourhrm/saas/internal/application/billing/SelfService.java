package vn.yourhrm.saas.internal.application.billing;

import java.util.UUID;
import java.util.concurrent.Callable;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * Self-service work of a Tenant Owner or of an anonymous visitor (plan change, promotion code, online payment, trial
 * sign-up, ownership transfer, BR-SAAS-004/010/011/016/020) changes platform rows (subscriptions, entitlements) on
 * the back-office pool. The row audit of those tables accepts only operator-attributed writes, so the work is bound
 * to the fixed self-service actor {@link #ACTOR}; the platform audit detail names the tenant user (D-dev1-11).
 * A bound tenant context would win over the platform context in the transaction manager, so the work runs on a fresh
 * virtual thread, outside the request's scoped values (the caller passes what it needs, e.g. the tenant id).
 */
public final class SelfService {

    /** The pseudo-operator of self-service (never an operator-realm account). */
    public static final UUID ACTOR = UUID.fromString("00000000-0000-7000-8000-000000005e1f");

    private SelfService() {
    }

    public static <T> T call(String purpose, Callable<T> op) {
        Object[] result = new Object[1];
        Throwable[] failure = new Throwable[1];
        Thread t = Thread.ofVirtual().name("self-service-" + purpose).start(() -> {
            try {
                result[0] = PlatformContext.callAsOperator("SELF_SERVICE:" + purpose, ACTOR, op);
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
