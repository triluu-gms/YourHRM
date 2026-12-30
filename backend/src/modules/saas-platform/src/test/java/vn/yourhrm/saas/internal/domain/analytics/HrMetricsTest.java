package vn.yourhrm.saas.internal.domain.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.internal.domain.analytics.HrMetrics.Period;

/** BR-SAAS-051: headcount, hires, leavers, turnover per month. */
class HrMetricsTest {

    @Test
    void monthlyHeadcountHiresLeaversAndTurnover() {
        List<Period> p = List.of(new Period(LocalDate.of(2026, 1, 5), null),
                new Period(LocalDate.of(2026, 2, 1), null),
                new Period(LocalDate.of(2025, 6, 1), LocalDate.of(2026, 2, 15)),
                new Period(LocalDate.of(2025, 1, 1), null));
        List<HrMetrics.Month> m = HrMetrics.monthly(p, YearMonth.of(2026, 1), YearMonth.of(2026, 3));
        assertThat(m).extracting(HrMetrics.Month::month).containsExactly("2026-01", "2026-02", "2026-03");
        assertThat(m.get(0)).isEqualTo(new HrMetrics.Month("2026-01", 3, 1, 0, new BigDecimal("0.00")));
        // February: opening 3, closing 3 (one hire, one leaver), turnover 1 / 3 = 33.33 %
        assertThat(m.get(1)).isEqualTo(new HrMetrics.Month("2026-02", 3, 1, 1, new BigDecimal("33.33")));
        assertThat(m.get(2).headcount()).isEqualTo(3);
        assertThat(HrMetrics.monthly(List.of(), YearMonth.of(2026, 1), YearMonth.of(2026, 1)).get(0)
                .turnoverPercent()).isEqualByComparingTo("0");
    }
}
