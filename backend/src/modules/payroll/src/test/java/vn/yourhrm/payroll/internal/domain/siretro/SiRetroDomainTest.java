package vn.yourhrm.payroll.internal.domain.siretro;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Late-payment interest and D02-LT lines of retroactive SI adjustments (BR-PAY-048; rates are examples). */
class SiRetroDomainTest {

    static final UUID E1 = UUID.fromString("00000000-0000-7000-8000-000000000001");
    static final UUID P1 = UUID.fromString("00000000-0000-7000-8000-000000000011");

    @Test
    void dueDateIsTheLastDayOfTheFollowingMonth() {
        assertThat(LateInterest.dueDate(LocalDate.of(2027, 1, 1), 1)).isEqualTo(LocalDate.of(2027, 2, 28));
        assertThat(LateInterest.dueDate(LocalDate.of(2027, 1, 15), 0)).isEqualTo(LocalDate.of(2027, 1, 31));
    }

    @Test
    void interestOnTheUnderpaymentPerDayAfterTheDueDate() {
        // 1,000,000 underpaid, due 28/02/2027, paid on 30/04/2027: 61 days x 0.03% = 18,300
        LateInterest.Result r = LateInterest.compute(LocalDate.of(2027, 1, 1), new BigDecimal("1000000"),
                new BigDecimal("0.0003"), 1, LocalDate.of(2027, 4, 30));
        assertThat(r.lateDays()).isEqualTo(61);
        assertThat(r.amount()).isEqualByComparingTo("18300");
    }

    @Test
    void noInterestBeforeTheDueDateOnARefundOrWithoutTheRate() {
        assertThat(LateInterest.compute(LocalDate.of(2027, 1, 1), new BigDecimal("1000000"), new BigDecimal("0.0003"),
                1, LocalDate.of(2027, 2, 10)).amount()).isEqualByComparingTo("0");
        assertThat(LateInterest.compute(LocalDate.of(2027, 1, 1), new BigDecimal("-500000"), new BigDecimal("0.0003"),
                1, LocalDate.of(2027, 6, 1)).amount()).isEqualByComparingTo("0");
        LateInterest.Result none = LateInterest.compute(LocalDate.of(2027, 1, 1), new BigDecimal("1000000"), null, 1,
                LocalDate.of(2027, 6, 1));
        assertThat(none.amount()).isNull();
        assertThat(none.lateDays()).isEqualTo(93);
    }

    @Test
    void consecutiveMonthsWithTheSameSalariesMergeIntoOneLine() {
        BigDecimal o = new BigDecimal("10000000");
        BigDecimal n = new BigDecimal("12000000.0000");
        List<RetroDeclarationLines.Item> items = List.of(
                new RetroDeclarationLines.Item(E1, P1, "RETRO_RECALC", LocalDate.of(2027, 1, 1), "SI", o, n),
                new RetroDeclarationLines.Item(E1, P1, "RETRO_RECALC", LocalDate.of(2027, 1, 1), "HI", o, n),
                new RetroDeclarationLines.Item(E1, P1, "RETRO_RECALC", LocalDate.of(2027, 2, 1), "UI", o,
                        new BigDecimal("12000000")),
                new RetroDeclarationLines.Item(E1, P1, "RETRO_RECALC", LocalDate.of(2027, 4, 1), "SI", o, n),
                new RetroDeclarationLines.Item(E1, P1, "LATE_INCREASE", LocalDate.of(2026, 11, 1), "SI", null, n));
        List<RetroDeclarationLines.Line> lines = RetroDeclarationLines.lines(items, Map.of("RETRO_ADJUST", "DC2"));
        assertThat(lines).hasSize(3);
        assertThat(lines.get(0).changeType()).isEqualTo("INCREASE");
        assertThat(lines.get(0).planCode()).isEqualTo("TM");
        assertThat(lines.get(0).fromMonth()).isEqualTo(LocalDate.of(2026, 11, 1));
        assertThat(lines.get(1).changeType()).isEqualTo("RETRO");
        assertThat(lines.get(1).planCode()).isEqualTo("DC2");
        assertThat(lines.get(1).fromMonth()).isEqualTo(LocalDate.of(2027, 1, 1));
        assertThat(lines.get(1).toMonth()).isEqualTo(LocalDate.of(2027, 2, 1));
        assertThat(lines.get(1).insuranceTypes()).containsExactly("SI", "HI", "UI");
        assertThat(lines.get(2).fromMonth()).isEqualTo(LocalDate.of(2027, 4, 1));
        assertThat(lines.get(2).toMonth()).isEqualTo(LocalDate.of(2027, 4, 1));
    }
}
