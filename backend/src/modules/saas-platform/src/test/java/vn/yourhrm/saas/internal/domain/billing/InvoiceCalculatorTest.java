package vn.yourhrm.saas.internal.domain.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.internal.domain.billing.InvoiceCalculator.Input;
import vn.yourhrm.saas.internal.domain.billing.InvoiceCalculator.Item;
import vn.yourhrm.saas.internal.domain.billing.InvoiceCalculator.Line;
import vn.yourhrm.saas.internal.domain.billing.InvoiceCalculator.Promo;
import vn.yourhrm.saas.internal.domain.billing.InvoiceCalculator.Result;
import vn.yourhrm.saas.internal.domain.billing.InvoiceCalculator.Sub;
import vn.yourhrm.saas.internal.domain.billing.Pricing.Price;

class InvoiceCalculatorTest {

    static BigDecimal d(long v) {
        return BigDecimal.valueOf(v);
    }

    static final LocalDate JAN = LocalDate.of(2026, 1, 1);

    final InvoiceCalculator.PriceList prices = (item, plan) -> switch (item) {
        case "core" -> Optional.of(new Price("core", "FLAT", d(500_000), null, null));
        case "pay" -> Optional.of(new Price("pay", "PEPM", d(30_000), d(1_000_000), null));
        case "hr" -> Optional.of(new Price("hr", "PEPM", "STARTER".equals(plan) ? d(10_000) : d(20_000), null, null));
        case "addon.sms_sent" -> Optional.of(new Price("addon.sms_sent", "PEPM", d(500), null, null));
        default -> Optional.empty();
    };

    Input input(String cycle, LocalDate day, List<Sub> subs, List<Promo> promos, BigDecimal cycleDiscount) {
        return new Input(BillingPeriods.period(cycle, day), cycle, subs, prices,
                Map.of(YearMonth.of(2026, 1), Map.of("pay", d(37), "hr", d(37)),
                        YearMonth.of(2026, 2), Map.of("pay", d(80), "hr", d(80)),
                        YearMonth.of(2026, 3), Map.of("pay", d(10), "hr", d(10))),
                Map.of(YearMonth.of(2026, 1), Map.of("SMS_SENT", d(1000))), promos, cycleDiscount,
                new BigDecimal("0.08"));
    }

    @Test
    void aMonthBillsCommittedSeatsMinimumFeeFlatFeesAndUsage() {
        Sub s = new Sub("PRO", JAN, null, 50, List.of(new Item("core", "FLAT", JAN, null, null, null),
                new Item("pay", "PEPM", JAN, null, null, null), new Item("addon.sms_sent", "USAGE", JAN, null, null, null)));
        Result r = InvoiceCalculator.calculate(input("MONTHLY", JAN, List.of(s), List.of(), null));
        // core 500k + pay max(50 committed, 37) x 30k = 1.5M + 1000 SMS x 500
        assertThat(r.lines()).extracting(Line::amount).map(BigDecimal::longValue)
                .containsExactly(500_000L, 1_500_000L, 500_000L);
        assertThat(r.subtotal()).isEqualByComparingTo("2500000");
        assertThat(r.vat()).isEqualByComparingTo("200000");
        assertThat(r.total()).isEqualByComparingTo("2700000");
    }

    @Test
    void aMidMonthUpgradeIsProratedByDayOnBothSubscriptions() {
        // STARTER hr at 10k until 14 Jan, PRO hr at 20k from 15 Jan; 50 committed seats
        Sub starter = new Sub("STARTER", JAN, LocalDate.of(2026, 1, 14), 50,
                List.of(new Item("hr", "PEPM", JAN, null, null, null)));
        Sub pro = new Sub("PRO", LocalDate.of(2026, 1, 15), null, 50,
                List.of(new Item("hr", "PEPM", LocalDate.of(2026, 1, 15), null, null, null)));
        Result r = InvoiceCalculator.calculate(input("MONTHLY", JAN, List.of(starter, pro), List.of(), null));
        // 50 x 14/31 x 10k = 225,806 ; 50 x 17/31 x 20k = 548,387
        assertThat(r.lines()).extracting(Line::amount).map(BigDecimal::longValue).containsExactly(225_806L, 548_387L);
        assertThat(r.lines().getFirst().description()).contains("14/31");
    }

    @Test
    void aQuarterSumsItsMonthsThenPromotionsAndThePrepayDiscountApply() {
        Sub s = new Sub("PRO", JAN, null, null, List.of(new Item("pay", "PEPM", JAN, null, d(25_000), null)));
        Promo promo = new Promo("TET", "PERCENT", new BigDecimal("0.10"), null, LocalDate.of(2026, 2, 1),
                LocalDate.of(2026, 3, 1));
        Result r = InvoiceCalculator.calculate(input("QUARTERLY", JAN, List.of(s), List.of(promo),
                new BigDecimal("0.05")));
        // contract price 25k, no minimum: 37, 80, 10 persons
        assertThat(r.lines()).extracting(Line::itemCode).containsExactly("pay", "pay", "pay", "promo.TET",
                "discount.prepay");
        assertThat(r.lines().get(0).amount()).isEqualByComparingTo("925000");
        assertThat(r.lines().get(3).amount()).isEqualByComparingTo("-200000");    // 10 % of February's 2M
        assertThat(r.lines().get(4).amount()).isEqualByComparingTo("-158750");    // 5 % of 3,175,000
        assertThat(r.subtotal()).isEqualByComparingTo("2816250");
    }

    @Test
    void anItemWithoutPriceIsReportedNotInvented() {
        Sub s = new Sub("PRO", JAN, null, null, List.of(new Item("rec", "PEPM", JAN, null, null, null)));
        Result r = InvoiceCalculator.calculate(input("MONTHLY", JAN, List.of(s), List.of(), null));
        assertThat(r.lines()).isEmpty();
        assertThat(r.warnings()).singleElement().asString().contains("rec");
    }

    @Test
    void vatIsComputedOnceOnTheSubtotalNotLineByLine() {
        // D-dev1-03: lines 3 x 333,333 (hr PEPM 20k with a contract price) at 8 %: per line 26,666.64 -> 26,667 x 3 =
        // 80,001; on the subtotal 999,999 x 0.08 = 79,999.92 -> 80,000
        Sub s = new Sub("PRO", JAN, null, 1, List.of(new Item("hr", "PEPM", JAN, null, d(333_333), 1),
                new Item("att", "PEPM", JAN, null, d(333_333), 1), new Item("rec", "PEPM", JAN, null, d(333_333), 1)));
        Result r = InvoiceCalculator.calculate(new Input(BillingPeriods.period("MONTHLY", JAN), "MONTHLY", List.of(s),
                (item, plan) -> Optional.empty(), Map.of(), Map.of(), List.of(), null, new BigDecimal("0.08")));
        assertThat(r.subtotal()).isEqualByComparingTo("999999");
        assertThat(r.vat()).isEqualByComparingTo("80000");
        assertThat(r.total()).isEqualByComparingTo("1079999");
    }

    @Test
    void discountsStackButNeverGoBelowTheMinimumFees() {
        // D-dev1-05: pay 50 x 30k = 1.5M with a minimum fee of 1M; 30 % promotion + 300k off + 5 % prepay would be
        // 450k + 300k + 75k = 825k, capped at 1.5M - 1M = 500k (prepay gets what is left: nothing)
        Sub s = new Sub("PRO", JAN, null, 50, List.of(new Item("pay", "PEPM", JAN, null, null, null)));
        Promo pct = new Promo("P30", "PERCENT", new BigDecimal("0.30"), null, JAN, null);
        Promo amt = new Promo("A300", "AMOUNT", d(300_000), null, JAN, null);
        Result r = InvoiceCalculator.calculate(input("MONTHLY", JAN, List.of(s), List.of(pct, amt),
                new BigDecimal("0.05")));
        assertThat(r.lines()).extracting(Line::itemCode).containsExactly("pay", "promo.P30", "promo.A300");
        assertThat(r.lines()).extracting(Line::amount).map(BigDecimal::longValue)
                .containsExactly(1_500_000L, -450_000L, -50_000L);
        assertThat(r.subtotal()).isEqualByComparingTo("1000000");
    }

    @Test
    void aNonStackablePromotionIsNeverCombinedTheLargerDiscountApplies() {
        Sub s = new Sub("PRO", JAN, null, null, List.of(new Item("core", "FLAT", JAN, null, null, null)));
        Promo small = new Promo("SOLO", "PERCENT", new BigDecimal("0.10"), null, JAN, null, false);
        Promo other = new Promo("WELCOME", "AMOUNT", d(100_000), null, JAN, null);
        Result r = InvoiceCalculator.calculate(input("MONTHLY", JAN, List.of(s), List.of(small, other), null));
        // SOLO alone 50k < stack 100k
        assertThat(r.lines()).extracting(Line::itemCode).containsExactly("core", "promo.WELCOME");
        Promo big = new Promo("SOLO", "PERCENT", new BigDecimal("0.50"), null, JAN, null, false);
        r = InvoiceCalculator.calculate(input("MONTHLY", JAN, List.of(s), List.of(big, other), null));
        assertThat(r.lines()).extracting(Line::itemCode).containsExactly("core", "promo.SOLO");
        assertThat(r.subtotal()).isEqualByComparingTo("250000");
    }
}
