package vn.yourhrm.payroll.internal.domain.pit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** US-PAY-075: 10% from the threshold unless a commitment, 20% for non-residents (BRD §5 examples). */
class CasualWithholdingTest {

    static final BigDecimal TEN = new BigDecimal("10");
    static final BigDecimal TWENTY = new BigDecimal("20");
    static final BigDecimal THRESHOLD = new BigDecimal("2000000");

    static CasualWithholding.Decision decide(String gross, boolean nonResident, boolean commitment) {
        return CasualWithholding.decide(new BigDecimal(gross), nonResident, commitment, TEN, TWENTY, THRESHOLD);
    }

    @Test
    void residents() {
        assertThat(decide("1999999", false, false).method()).isEqualTo("NONE_BELOW_THRESHOLD");
        CasualWithholding.Decision d = decide("2000000", false, false);
        assertThat(d.method()).isEqualTo("FLAT_10");
        assertThat(d.rate()).isEqualByComparingTo("0.1");
        assertThat(d.pit()).isEqualByComparingTo("200000");
        assertThat(d.net(new BigDecimal("2000000"))).isEqualByComparingTo("1800000");
        assertThat(decide("5000000", false, true).method()).isEqualTo("NONE_COMMITMENT");
        assertThat(decide("1234567", false, false).pit()).isZero();
        assertThat(decide("3333335", false, false).pit()).isEqualByComparingTo("333334");
    }

    @Test
    void nonResidentsOnEveryPayment() {
        CasualWithholding.Decision d = decide("1000000", true, true);
        assertThat(d.method()).isEqualTo("FLAT_20");
        assertThat(d.pit()).isEqualByComparingTo("200000");
    }

    @Test
    void aPaymentIsPositive() {
        assertThatThrownBy(() -> decide("0", false, false)).isInstanceOf(IllegalArgumentException.class);
    }
}
