package vn.yourhrm.payroll.internal.domain.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** BR-PAY-091 P2 (Dev4 pay-p2): interest per instalment, reducing balance and flat. */
class LoanInterestTest {

    static List<BigDecimal> plan(String... v) {
        return java.util.Arrays.stream(v).map(BigDecimal::new).toList();
    }

    @Test
    void reducingBalanceChargesTheOpenPrincipal() {
        // 12,000,000 over 4 instalments at 12 %/year = 1 %/month of what is still open
        List<LoanInterest.Row> rows = LoanInterest.schedule(Instalments.byCount(new BigDecimal("12000000"), 4),
                LoanInterest.REDUCING, new BigDecimal("12"), null);
        assertThat(rows).extracting(r -> r.interest().toPlainString())
                .containsExactly("120000", "90000", "60000", "30000");
        assertThat(rows).allSatisfy(r -> assertThat(r.benefit()).isEqualByComparingTo("0"));
    }

    @Test
    void flatChargesTheOriginalPrincipalEveryMonth() {
        List<LoanInterest.Row> rows = LoanInterest.schedule(plan("4000000", "4000000", "4000000"),
                LoanInterest.FLAT, new BigDecimal("6.5"), null);
        // 12,000,000 x 6.5 % / 12 = 65,000
        assertThat(rows).extracting(r -> r.interest().toPlainString()).containsExactly("65000", "65000", "65000");
    }

    @Test
    void benefitOfAPreferentialRateIsTheRateGapAndRoundsHalfUp() {
        List<LoanInterest.Row> rows = LoanInterest.schedule(plan("1000001", "1000000"), LoanInterest.REDUCING,
                new BigDecimal("3"), new BigDecimal("9"));
        // 2,000,001 x 3 % / 12 = 5,000.0025 -> 5,000; gap 6 %: 10,000.005 -> 10,000
        assertThat(rows.getFirst().interest()).isEqualByComparingTo("5000");
        assertThat(rows.getFirst().benefit()).isEqualByComparingTo("10000");
        assertThat(rows.get(1).base()).isEqualByComparingTo("1000000");
        // a benchmark below the rate gives no benefit
        assertThat(LoanInterest.schedule(plan("1000000"), LoanInterest.FLAT, new BigDecimal("9"),
                new BigDecimal("3")).getFirst().benefit()).isEqualByComparingTo("0");
    }

    @Test
    void unknownMethodOrRateIsRefused() {
        assertThatThrownBy(() -> LoanInterest.schedule(plan("1"), "ANNUITY", BigDecimal.ONE, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> LoanInterest.schedule(plan("1"), LoanInterest.FLAT, BigDecimal.ZERO, null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
