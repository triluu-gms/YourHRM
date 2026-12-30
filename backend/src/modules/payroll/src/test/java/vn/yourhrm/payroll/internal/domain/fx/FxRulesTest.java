package vn.yourhrm.payroll.internal.domain.fx;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.common.error.ApiException;

/** BR-PAY-013: date rules, VND rounding and validation of the exchange-rate policy. */
class FxRulesTest {

    static final LocalDate START = LocalDate.of(2027, 1, 1);
    static final LocalDate END = LocalDate.of(2027, 1, 31);
    static final LocalDate PAY = LocalDate.of(2027, 2, 5);

    @Test
    void theRulePicksTheDate() {
        assertThat(FxRules.askedDate("PAY_DATE", START, END, PAY)).isEqualTo(PAY);
        assertThat(FxRules.askedDate("PAY_DATE", START, END, null)).isEqualTo(END);
        assertThat(FxRules.askedDate("PERIOD_END", START, END, PAY)).isEqualTo(END);
        assertThat(FxRules.askedDate("PERIOD_START", START, END, PAY)).isEqualTo(START);
    }

    @Test
    void amountsBecomeWholeVndHalfUp() {
        assertThat(FxRules.toVnd(new BigDecimal("1234.56"), new BigDecimal("25150.5")))
                .isEqualByComparingTo("31049801"); // 31,049,801.28
        assertThat(FxRules.toVnd(new BigDecimal("0.02"), new BigDecimal("25"))).isEqualByComparingTo("1");
        assertThat(FxRules.toVnd(null, BigDecimal.TEN)).isNull();
    }

    @Test
    void foreignAndValidation() {
        assertThat(FxRules.foreign("usd")).isTrue();
        assertThat(FxRules.foreign("VND")).isFalse();
        assertThat(FxRules.foreign(null)).isFalse();
        assertThat(FxRules.rateType("bank_sell")).isEqualTo("BANK_SELL");
        assertThatThrownBy(() -> FxRules.rateType("SPOT")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> FxRules.dateRule(null)).isInstanceOf(ApiException.class);
        assertThat(FxRules.DEFAULT.rateType()).isEqualTo("BANK_BUY");
    }
}
