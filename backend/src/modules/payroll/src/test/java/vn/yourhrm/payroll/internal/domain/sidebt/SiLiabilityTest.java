package vn.yourhrm.payroll.internal.domain.sidebt;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** SI liability of a month (BR-PAY-049; the daily rate is an example). */
class SiLiabilityTest {

    static final BigDecimal RATE = new BigDecimal("0.0003");
    static final LocalDate NOV = LocalDate.of(2026, 11, 1);
    static final LocalDate AS_OF = LocalDate.of(2027, 1, 20);

    static BigDecimal d(String s) {
        return new BigDecimal(s);
    }

    @Test
    void partialPaymentBearsInterestOnTheOutstanding() {
        SiLiability.Month m = SiLiability.of(NOV, d("800000"), d("1700000"), d("1500000"), RATE, 1, AS_OF,
                d("100"), d("200000"));
        assertThat(m.payable()).isEqualByComparingTo("2500000");
        assertThat(m.outstanding()).isEqualByComparingTo("1000000");
        assertThat(m.dueDate()).isEqualTo(LocalDate.of(2026, 12, 31));
        assertThat(m.interest()).isEqualByComparingTo("6000");
        assertThat(m.status()).isEqualTo("PARTIAL");
        assertThat(m.retroInterest()).isEqualByComparingTo("100");
        assertThat(m.employeeArrears()).isEqualByComparingTo("200000");
    }

    @Test
    void statuses() {
        assertThat(SiLiability.of(NOV, null, null, null, RATE, 1, AS_OF, null, null).status()).isEqualTo("NONE");
        assertThat(SiLiability.of(NOV, d("1"), d("2"), d("3"), RATE, 1, AS_OF, null, null).status()).isEqualTo("PAID");
        SiLiability.Month over = SiLiability.of(NOV, d("1"), d("2"), d("5"), RATE, 1, AS_OF, null, null);
        assertThat(over.status()).isEqualTo("OVERPAID");
        assertThat(over.interest()).isEqualByComparingTo("0");
        assertThat(SiLiability.of(NOV, d("1"), d("2"), null, null, 1, AS_OF, null, null).interest()).isNull();
        assertThat(SiLiability.of(NOV, d("1"), d("2"), null, RATE, 1, AS_OF, null, null).status()).isEqualTo("UNPAID");
    }
}
