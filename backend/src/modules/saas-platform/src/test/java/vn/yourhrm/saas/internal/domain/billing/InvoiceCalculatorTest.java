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
}
