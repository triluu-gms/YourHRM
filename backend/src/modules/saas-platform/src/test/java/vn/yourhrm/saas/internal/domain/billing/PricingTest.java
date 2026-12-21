package vn.yourhrm.saas.internal.domain.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.internal.domain.billing.BillingPeriods.Period;
import vn.yourhrm.saas.internal.domain.billing.Pricing.Price;
import vn.yourhrm.saas.internal.domain.billing.Pricing.Tier;

class PricingTest {

    static BigDecimal d(long v) {
        return BigDecimal.valueOf(v);
    }

    final List<Tier> tiers = List.of(new Tier(1, 100, d(30_000)), new Tier(101, null, d(25_000)));

    @Test
    void pepmVolumeGraduatedAndFlat() {
        assertThat(Pricing.monthly(new Price("pay", "PEPM", d(30_000), null, null), 120)).isEqualByComparingTo("3600000");
        // volume: all 120 at the second tier's price
        assertThat(Pricing.monthly(new Price("pay", "PEPM_VOLUME", null, null, tiers), 120))
                .isEqualByComparingTo("3000000");
        // graduated: 100 x 30k + 20 x 25k
        assertThat(Pricing.monthly(new Price("pay", "PEPM_GRADUATED", null, null, tiers), 120))
                .isEqualByComparingTo("3500000");
        assertThat(Pricing.monthly(new Price("core", "FLAT", d(500_000), null, null), 999)).isEqualByComparingTo("500000");
    }

    @Test
    void theMinimumMonthlyFeeAndTheContractPriceApply() {
        Price p = new Price("pay", "PEPM", d(30_000), d(1_000_000), null);
        assertThat(Pricing.monthly(p, 10)).isEqualByComparingTo("1000000");
        assertThat(Pricing.monthly(p, 50)).isEqualByComparingTo("1500000");
        Price contract = Pricing.withOverride(p, "pay", "PEPM", d(20_000));
        assertThat(Pricing.monthly(contract, 10)).isEqualByComparingTo("200000");
        assertThat(Pricing.vnd(new BigDecimal("1234.5"))).isEqualByComparingTo("1235");
    }

    @Test
    void tiersMustBeContiguousFromOne() {
        Pricing.checkTiers(tiers);
        assertThatThrownBy(() -> Pricing.checkTiers(List.of(new Tier(2, null, d(1)))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Pricing.checkTiers(List.of(new Tier(1, null, d(1)), new Tier(5, null, d(1)))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void periodsAreCalendarAlignedAndProrationIsByDay() {
        assertThat(BillingPeriods.period("QUARTERLY", LocalDate.of(2026, 5, 20)))
                .isEqualTo(new Period(LocalDate.of(2026, 4, 1), LocalDate.of(2026, 6, 30)));
        assertThat(BillingPeriods.period("ANNUAL", LocalDate.of(2026, 5, 20)).days()).isEqualTo(365);
        assertThat(BillingPeriods.nextPeriodStart("MONTHLY", LocalDate.of(2026, 2, 10))).isEqualTo("2026-03-01");
        assertThat(BillingPeriods.activeDays(LocalDate.of(2026, 2, 15), null, YearMonth.of(2026, 2))).isEqualTo(14);
        assertThat(BillingPeriods.activeDays(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31), YearMonth.of(2026, 2)))
                .isZero();
        assertThat(BillingPeriods.monthFraction(14, YearMonth.of(2026, 2))).isEqualByComparingTo("0.5");
        Period april = BillingPeriods.period("MONTHLY", LocalDate.of(2026, 4, 1));
        assertThat(BillingPeriods.remainingFraction(april, LocalDate.of(2026, 4, 16))).isEqualByComparingTo("0.5");
    }
}
