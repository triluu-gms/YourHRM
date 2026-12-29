package vn.yourhrm.people.internal.application.documents;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

/**
 * Paid income of an employment for income confirmation letters (BR-PPL-132, IN-20): Payroll owns the computed and
 * paid amounts. PPL-INTEGRATE: Payroll (IN-20 has no API in {@code vn.yourhrm.payroll.api} yet) — an adapter over the
 * closed payroll runs. Without a bean, income confirmations are refused with {@code income-source-unavailable}.
 */
public interface IncomeConfirmationSource {

    record MonthIncome(YearMonth month, BigDecimal gross, BigDecimal net, String currency) {
    }

    /** Months of closed payroll runs between {@code from} and {@code to} (inclusive), oldest first. */
    List<MonthIncome> income(UUID employmentId, YearMonth from, YearMonth to);
}
