package vn.yourhrm.attendance.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Leave balances of an employment as T&amp;A keeps them (BR-ATT-058, 062): per balance-tracked leave type, the ledger
 * balance of the leave year containing the date, and what is still available once PENDING requests reserve their days.
 * The same figures the leave request preview and the balance pages use (FE-BUG-033: the payslip shows these, not a
 * termination-settlement projection). Evaluated in the current {@code TenantContext} without a permission check
 * (in-process module API).
 */
public interface LeaveBalances {

    /**
     * @param balance   sum of the ledger rows of the leave year (opening, accrued, carried, taken, adjusted, expired,
     *                  encashed)
     * @param pending   days reserved by PENDING requests in the leave year
     * @param available {@code balance − pending}: what a new request can still use
     */
    record Balance(UUID leaveTypeId, String leaveTypeCode, String nameVi, String nameEn, int leaveYear,
            BigDecimal balance, BigDecimal pending, BigDecimal available) {
    }

    /** Balances of the active balance-tracked types for the leave year containing {@code asOf} (null = today). */
    List<Balance> ledgerBalances(UUID employmentId, LocalDate asOf);
}
