package vn.yourhrm.saas.internal.web.billing;

import java.util.concurrent.Callable;
import vn.yourhrm.shared.auth.api.PlatformOperator;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/** Runs billing back-office work for the signed-in operator, so the row audit and platform audit name them. */
final class BillingOperatorCall {

    private BillingOperatorCall() {
    }

    static <T> T call(Callable<T> op) {
        try {
            return PlatformContext.callAsOperator("OPERATOR", PlatformOperator.current().operatorId(), op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
