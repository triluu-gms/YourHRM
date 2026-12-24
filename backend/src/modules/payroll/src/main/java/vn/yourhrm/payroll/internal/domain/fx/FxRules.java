package vn.yourhrm.payroll.internal.domain.fx;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Foreign-currency salaries in VND (BR-PAY-013). Pure: the rate comes from Core's exchange rates (IF-PAY-C-33), the
 * policy from {@code pay.fx_policy}. An amount is converted once, from the salary version, to whole VND (HALF_UP);
 * everything after (proration, SI, PIT) is computed on the VND amounts, so SI and PIT are always VND.
 */
public final class FxRules {

    public static final String VND = "VND";
    public static final Set<String> RATE_TYPES = Set.of("SBV_CENTRAL", "BANK_BUY", "BANK_SELL", "BANK_TRANSFER");
    public static final Set<String> DATE_RULES = Set.of("PAY_DATE", "PERIOD_END", "PERIOD_START");

    /** The BRD example when the tenant has no policy: the bank's buying rate on the pay date. */
    public static final Policy DEFAULT = new Policy("BANK_BUY", "PAY_DATE", true);

    private FxRules() {
    }

    /** @param byDefault true when no policy is configured */
    public record Policy(String rateType, String rateDateRule, boolean byDefault) {
    }

    /**
     * The rate one payroll calculation used for one salary version: kept with the result ({@code pay.fx_conversion})
     * and in the input snapshot. {@code defaultPolicy}: no policy was configured, {@link #DEFAULT} was used (the run
     * shows the WARN exception {@code FX_DEFAULT_POLICY}, decision PAY-P2-02).
     */
    public record Applied(UUID salaryRecordId, String fromCurrency, String toCurrency, String rateType,
            String rateDateRule, LocalDate askedDate, LocalDate rateDate, BigDecimal rate, String source,
            boolean tenantOverride, boolean defaultPolicy) {
    }

    public static boolean foreign(String currency) {
        return currency != null && !VND.equals(currency.strip().toUpperCase(Locale.ROOT));
    }

    /** The date the rule picks for a pay period; PAY_DATE falls back to the period end when there is no pay date. */
    public static LocalDate askedDate(String rule, LocalDate periodStart, LocalDate periodEnd, LocalDate payDate) {
        return switch (rule) {
            case "PERIOD_START" -> periodStart;
            case "PERIOD_END" -> periodEnd;
            default -> payDate != null ? payDate : periodEnd;
        };
    }

    /**
     * {@code amount} x {@code rate} in whole VND, HALF_UP, per amount of the salary version; null stays null. Interim
     * rule pending the tax / accounting adviser (decision PAY-P2-03) [verify-legal].
     */
    public static BigDecimal toVnd(BigDecimal amount, BigDecimal rate) {
        return amount == null ? null : amount.multiply(rate).setScale(0, RoundingMode.HALF_UP);
    }

    public static String rateType(String raw) {
        String v = raw == null ? null : raw.strip().toUpperCase(Locale.ROOT);
        if (v == null || !RATE_TYPES.contains(v)) {
            throw ApiException.unprocessable("invalid-rate-type", "The rate type is one of " + RATE_TYPES);
        }
        return v;
    }

    public static String dateRule(String raw) {
        String v = raw == null ? null : raw.strip().toUpperCase(Locale.ROOT);
        if (v == null || !DATE_RULES.contains(v)) {
            throw ApiException.unprocessable("invalid-rate-date-rule", "The rate date rule is one of " + DATE_RULES);
        }
        return v;
    }
}
