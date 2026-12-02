package vn.yourhrm.payroll.internal.domain.component;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * How a version obtains and rounds its amount (BR-PAY-001/012): the method, the formula (FORMULA only), the default
 * amount (FIXED only; money, never floating point), the currency and the rounding rule. Built through
 * {@link VersionRules#calc}.
 */
public record CalcSettings(CalcMethod method, UUID formulaId, BigDecimal defaultAmount, String currencyCode,
        RoundingRule rounding) {
}
