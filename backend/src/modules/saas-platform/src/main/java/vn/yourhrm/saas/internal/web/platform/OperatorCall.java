package vn.yourhrm.saas.internal.web.platform;

import java.util.concurrent.Callable;
import vn.yourhrm.shared.auth.api.PlatformOperator;
import vn.yourhrm.shared.common.tenancy.PlatformContext;

/**
 * Runs back-office work for the signed-in {@link PlatformOperator}: platform transactions then carry
 * {@code app.operator_id}, so the row audit names the operator.
 */
final class OperatorCall {

    static final String PURPOSE = "OPERATOR";

    private OperatorCall() {
    }

    static <T> T call(Callable<T> op) {
        try {
            return PlatformContext.callAsOperator(PURPOSE, PlatformOperator.current().operatorId(), op);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
