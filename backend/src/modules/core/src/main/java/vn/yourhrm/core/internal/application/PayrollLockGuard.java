package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.LegalEntityPayrollLocks;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Refuses a retroactive statutory change inside a locked payroll period (BRD C-16, BR-CORE-004/015, BR-PAY-087):
 * attributes that Payroll used for an approved, paid or closed period (MST, BHXH unit code, address / region, tax
 * authority, PIT declaration frequency, BHTNLĐ-BNN rate; a location's address and dependent tax code) cannot change
 * from a date on or before the legal entity's {@code lockedThrough}. Payroll must unlock the period first. Changes that
 * do not touch those attributes (names, contacts, representative) are not refused.
 */
@Component
class PayrollLockGuard {

    private final ObjectProvider<LegalEntityPayrollLocks> locks;

    PayrollLockGuard(ObjectProvider<LegalEntityPayrollLocks> locks) {
        this.locks = locks;
    }

    /** @param changed the statutory attributes that differ from the version in effect on {@code effectiveFrom} */
    void requireUnlocked(UUID legalEntityId, LocalDate effectiveFrom, List<String> changed) {
        if (changed.isEmpty()) {
            return;
        }
        Optional<LocalDate> through = locks.getIfAvailable(() -> LegalEntityPayrollLocks.NONE)
                .lockedThrough(legalEntityId, effectiveFrom);
        if (through.isPresent() && !effectiveFrom.isAfter(through.get())) {
            throw new ApiException(HttpStatus.CONFLICT, "payroll-period-locked", "Payroll of this legal entity is locked through "
                    + through.get() + "; " + String.join(", ", changed) + " cannot change from " + effectiveFrom
                    + " (unlock the payroll period or choose a later date)",
                    Map.of("lockedThrough", through.get().toString(), "attributes", changed));
        }
    }
}
