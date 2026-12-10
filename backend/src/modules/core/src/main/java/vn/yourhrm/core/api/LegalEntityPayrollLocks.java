package vn.yourhrm.core.api;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * SPI (C-16, IF-PAY-P-20, BR-PAY-087): the lock status of a legal entity's payroll, implemented by Payroll over its
 * {@code LegalEntityPayLocks} (Core may not depend on Payroll). Core refuses an effective-dated change of the statutory
 * attributes of a legal entity or location that starts inside a locked payroll period (BRD C-16 "Cảnh báo/chặn thay
 * đổi hồi tố", BR-CORE-004/015): the period was approved with the old values. Evaluated in the current
 * {@code TenantContext} without a user permission check. Without an implementation nothing is locked.
 */
public interface LegalEntityPayrollLocks {

    /** The last day (inclusive) of the latest locked payroll period of the legal entity; empty when none. */
    Optional<LocalDate> lockedThrough(UUID legalEntityId, LocalDate asOf);

    LegalEntityPayrollLocks NONE = (legalEntityId, asOf) -> Optional.empty();
}
