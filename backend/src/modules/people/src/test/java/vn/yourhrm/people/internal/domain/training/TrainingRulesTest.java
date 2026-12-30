package vn.yourhrm.people.internal.domain.training;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import vn.yourhrm.people.internal.domain.training.TrainingRules.Compliance;

class TrainingRulesTest {

    private static final LocalDate START = LocalDate.of(2027, 1, 1);

    @Test
    void commitmentEndIsInclusive() {
        assertThat(TrainingRules.commitmentEnd(START, 12)).isEqualTo(LocalDate.of(2027, 12, 31));
        assertThatThrownBy(() -> TrainingRules.commitmentEnd(START, 0)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void proRataRefundRoundsToWholeDong() {
        LocalDate end = TrainingRules.commitmentEnd(START, 12); // 365 days
        // last day 2027-07-01 -> 183 days not served
        BigDecimal refund = TrainingRules.refund(new BigDecimal("10000000"), "VND", START, end,
                LocalDate.of(2027, 7, 1), "PRO_RATA");
        assertThat(refund).isEqualByComparingTo("5013699");
        assertThat(refund.scale()).isZero();
    }

    @Test
    void fullRefundAndServedCommitment() {
        LocalDate end = TrainingRules.commitmentEnd(START, 12);
        assertThat(TrainingRules.refund(new BigDecimal("1000.555"), "USD", START, end, LocalDate.of(2027, 3, 1),
                "FULL")).isEqualByComparingTo("1000.56");
        assertThat(TrainingRules.refund(new BigDecimal("1000"), "VND", START, end, end, "PRO_RATA")).isZero();
        assertThat(TrainingRules.refund(new BigDecimal("1000"), "VND", START, end, START.minusDays(1), "PRO_RATA"))
                .isEqualByComparingTo("1000");
    }

    @Test
    void attendanceAndDefaultResult() {
        BigDecimal pct = TrainingRules.attendancePct(new BigDecimal("14"), new BigDecimal("16"));
        assertThat(pct).isEqualByComparingTo("87.50");
        assertThat(TrainingRules.attendancePct(new BigDecimal("20"), new BigDecimal("16"))).isEqualByComparingTo("100");
        assertThat(TrainingRules.attendancePct(null, new BigDecimal("16"))).isZero();
        assertThat(TrainingRules.defaultResult(pct, new BigDecimal("80"))).isEqualTo("PASS");
        assertThat(TrainingRules.defaultResult(pct, new BigDecimal("90"))).isEqualTo("FAIL");
    }

    @Test
    void complianceStates() {
        LocalDate asOf = LocalDate.of(2027, 6, 1);
        assertThat(TrainingRules.compliance(asOf, null, null, asOf.minusDays(10), 30, 30)).isEqualTo(Compliance.GRACE);
        assertThat(TrainingRules.compliance(asOf, null, null, asOf.minusDays(40), 30, 30))
                .isEqualTo(Compliance.MISSING);
        assertThat(TrainingRules.compliance(asOf, START, null, null, 30, 30)).isEqualTo(Compliance.COMPLIANT);
        assertThat(TrainingRules.compliance(asOf, START, asOf.minusDays(1), null, 30, 30))
                .isEqualTo(Compliance.EXPIRED);
        assertThat(TrainingRules.compliance(asOf, START, asOf.plusDays(20), null, 30, 30))
                .isEqualTo(Compliance.EXPIRING);
        assertThat(TrainingRules.compliance(asOf, START, asOf.plusDays(60), null, 30, 30))
                .isEqualTo(Compliance.COMPLIANT);
    }
}
