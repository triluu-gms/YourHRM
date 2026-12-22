package vn.yourhrm.core.internal.application;

import java.util.function.Supplier;

/**
 * Marks a dry run of a reorg package (BR-CORE-013 impact analysis): the package's changes are applied in a
 * transaction that is rolled back, and the org / position services publish no domain events meanwhile (in-process
 * listeners of other modules write in their own transactions and would keep the effects of a change that never
 * happened).
 */
final class ReorgSimulation {

    private static final ScopedValue<Boolean> ACTIVE = ScopedValue.newInstance();

    private ReorgSimulation() {
    }

    static boolean active() {
        return ACTIVE.isBound() && ACTIVE.get();
    }

    static <T> T run(Supplier<T> work) {
        return ScopedValue.where(ACTIVE, Boolean.TRUE).call(work::get);
    }
}
