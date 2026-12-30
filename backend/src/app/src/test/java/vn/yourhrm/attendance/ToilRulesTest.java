package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.internal.domain.toil.ToilRules;
import vn.yourhrm.attendance.internal.domain.toil.ToilRules.Draw;
import vn.yourhrm.attendance.internal.domain.toil.ToilRules.Lot;

/** Pure rules of time off in lieu (BR-ATT-050). */
class ToilRulesTest {

    private static final LocalDate D1 = LocalDate.of(2027, 1, 4);
    private static final LocalDate D2 = LocalDate.of(2027, 1, 9);

    @Test
    void creditAndExpiry() {
        assertThat(ToilRules.credit(90, new BigDecimal("1.5"))).isEqualTo(135);
        assertThat(ToilRules.credit(1, new BigDecimal("1.5"))).isEqualTo(2);
        assertThat(ToilRules.expiry(D1, 3)).isEqualTo(LocalDate.of(2027, 4, 30));
        assertThat(ToilRules.expiry(D1, null)).isNull();
    }

    @Test
    void fifoTakesTheOldestUnexpiredLotsFirst() {
        List<Lot> lots = List.of(new Lot(D2, "OT-RD", 240, 120, null), new Lot(D1, "OT-WD", 120, 60, null),
                new Lot(D1.minusMonths(6), "OT-WD", 60, 60, D1.minusMonths(1)), new Lot(D1, "OT-PH", 0, 0, null));
        List<Draw> d = ToilRules.fifo(lots, 200, D2);
        assertThat(d).extracting(Draw::workDate, Draw::category, Draw::minutes, Draw::otMinutes)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(D1, "OT-WD", 120, 60),
                        org.assertj.core.groups.Tuple.tuple(D2, "OT-RD", 80, 40));
        assertThat(ToilRules.fifo(lots, 1000, D2)).extracting(Draw::minutes).containsExactly(120, 240);
    }

    @Test
    void daysAndMinutes() {
        assertThat(ToilRules.minutesOfDays(new BigDecimal("0.5"), 480)).isEqualTo(240);
        assertThat(ToilRules.daysOf(360, 480)).isEqualByComparingTo("0.75");
        assertThat(ToilRules.daysOf(100, 480)).isEqualByComparingTo("0.2083");
    }
}
