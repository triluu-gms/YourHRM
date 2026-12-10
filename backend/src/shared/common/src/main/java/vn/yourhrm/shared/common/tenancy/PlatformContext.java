package vn.yourhrm.shared.common.tenancy;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;

/**
 * Explicit marker for platform work that is NOT tenant-scoped (e.g. registering the global permission
 * catalogue at start-up). Transactions started inside {@link #call} carry an EMPTY tenant context, so RLS
 * keeps every tenant table invisible (fail closed); only global tables (no RLS) are usable.
 */
public final class PlatformContext {

    private static final ScopedValue<String> PURPOSE = ScopedValue.newInstance();
    private static final ScopedValue<UUID> OPERATOR = ScopedValue.newInstance();

    private PlatformContext() {
    }

    public static <T> T call(String purpose, Callable<T> op) throws Exception {
        return ScopedValue.where(PURPOSE, purpose).call(op::call);
    }

    /**
     * Platform work of a signed-in platform operator (operator back-office, BR-SAAS-033/085): like {@link #call}, and
     * the transaction manager also writes {@code app.operator_id}, so the row audit attributes every change of a
     * tenant row (subscriptions, entitlements) to the operator.
     */
    public static <T> T callAsOperator(String purpose, UUID operatorId, Callable<T> op) throws Exception {
        Objects.requireNonNull(operatorId, "operatorId");
        return ScopedValue.where(PURPOSE, purpose).where(OPERATOR, operatorId).call(op::call);
    }

    /** The operator of {@link #callAsOperator}; null for unattended platform work. */
    public static UUID operatorId() {
        return OPERATOR.isBound() ? OPERATOR.get() : null;
    }

    public static boolean isBound() {
        return PURPOSE.isBound();
    }

    public static String purpose() {
        return PURPOSE.isBound() ? PURPOSE.get() : null;
    }
}
