package vn.yourhrm.payroll.internal.domain.reversal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReversalsTest {

    @Test
    void onlyAPaidOrClosedLiveRunThatIsNotASettlementOrAReversalIsReversible() {
        assertThat(Reversals.refusal("REGULAR", null, "PAID", false)).isNull();
        assertThat(Reversals.refusal("OFFCYCLE", null, "CLOSED", false)).isNull();
        assertThat(Reversals.refusal("BONUS", "TET_BONUS", "PAID", false)).isNull();
        assertThat(Reversals.refusal("REGULAR", null, "APPROVED", false)).isEqualTo("run-not-paid");
        assertThat(Reversals.refusal("REGULAR", null, "REVERSED", false)).isEqualTo("run-not-paid");
        assertThat(Reversals.refusal("REGULAR", null, "PAID", true)).isEqualTo("run-not-reversible");
        assertThat(Reversals.refusal("COMPARISON", null, "CALCULATED", false)).isEqualTo("run-not-reversible");
        assertThat(Reversals.refusal("FINAL_SETTLEMENT", null, "PAID", false))
                .isEqualTo("settlement-not-reversible");
        assertThat(Reversals.refusal("CORRECTION", "REVERSAL", "PAID", false)).isEqualTo("reversal-not-reversible");
    }

    @Test
    void theRequesterNeverApprovesTheirOwnReversal() {
        UUID a = UUID.randomUUID();
        assertThat(Reversals.fourEyes(a, UUID.randomUUID())).isTrue();
        assertThat(Reversals.fourEyes(a, a)).isFalse();
        assertThat(Reversals.fourEyes(a, null)).isFalse();
        assertThat(Reversals.runNo("WRL-202701-REGULAR-1")).isEqualTo("WRL-202701-REGULAR-1-REV");
    }

    @Test
    void aReversalIsTaxedInTheMonthItIsAppliedNeverBeforeTheOriginal() {
        java.time.LocalDate feb = java.time.LocalDate.of(2027, 2, 1);
        assertThat(Reversals.taxMonth(feb, java.time.LocalDate.of(2027, 4, 17))).isEqualTo("2027-04-01");
        assertThat(Reversals.taxMonth(feb, java.time.LocalDate.of(2027, 2, 20))).isEqualTo("2027-02-01");
        assertThat(Reversals.taxMonth(feb, java.time.LocalDate.of(2026, 12, 24))).isEqualTo("2027-02-01");
        assertThat(Reversals.taxMonth(null, java.time.LocalDate.of(2027, 3, 3))).isEqualTo("2027-03-01");
    }
}
