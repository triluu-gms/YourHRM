package vn.yourhrm.people.api;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

/**
 * Consumer-declared SPI for the paid income of an employment, used by income confirmation letters (BR-PPL-132,
 * IN-20). Payroll owns the computed and paid amounts and implements it (PAY-P2C-06, decision-log §21), like
 * {@link CompensationCatalogue}. Evaluated in the current {@code TenantContext}; People checks the permission and data
 * scope before calling. Without a bean, income confirmations are refused with {@code income-source-unavailable}.
 *
 * <p>Rules decided in PAY-P2C-06: only the payroll runs of this employment that are PAID or CLOSED (a reversed run and
 * its reversal both count, so they cancel out), every run type; grouped by the month of the payment date; {@code gross}
 * = earnings before SI and PIT, {@code net} = take-home pay; no row for a month without a paid run; two totals only,
 * no per-component detail (data minimisation).
 */
public interface IncomeConfirmationSource {

    record MonthIncome(YearMonth month, BigDecimal gross, BigDecimal net, String currency) {
    }

    /** Months with paid payroll runs between {@code from} and {@code to} (inclusive), oldest first. */
    List<MonthIncome> income(UUID employmentId, YearMonth from, YearMonth to);
}
