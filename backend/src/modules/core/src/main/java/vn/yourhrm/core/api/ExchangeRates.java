package vn.yourhrm.core.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

/**
 * Exchange rate in effect on a date (P-26, BR-CORE-088; consumed by Payroll IF-PAY-C-33 / BR-PAY-013 for foreign
 * currency pay, P2). The rate in effect on {@code date} is the one with the latest rate date on or before it; on the
 * same rate date the tenant's own rate shadows the reference rate (R2-11). Evaluated for the tenant of the current
 * {@code TenantContext}; no user permission check (the caller authorised its own action).
 */
public interface ExchangeRates {

    /** SBV central rate, bank buy / sell / transfer rates (DDL {@code core.exchange_rate.rate_type}). */
    String SBV_CENTRAL = "SBV_CENTRAL";
    String BANK_BUY = "BANK_BUY";
    String BANK_SELL = "BANK_SELL";
    String BANK_TRANSFER = "BANK_TRANSFER";

    /**
     * @param rateDate       the date the rate was published for (on or before the asked date)
     * @param rate           units of {@code toCurrency} per one unit of {@code fromCurrency}
     * @param tenantOverride true when the tenant's own row supplied it
     */
    record Rate(String fromCurrency, String toCurrency, String rateType, LocalDate rateDate, BigDecimal rate,
            String source, boolean tenantOverride) {
    }

    /** The rate in effect on {@code date}; empty when none was published on or before it. */
    Optional<Rate> rateAsOf(String fromCurrency, String toCurrency, String rateType, LocalDate date);
}
