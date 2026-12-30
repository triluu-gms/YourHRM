package vn.yourhrm.saas.internal.domain.billing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import vn.yourhrm.saas.internal.domain.billing.BillingPeriods.Period;
import vn.yourhrm.saas.internal.domain.billing.Pricing.Price;

/**
 * The lines of a subscription invoice for a billing period (BR-SAAS-010/011/012/014, BRD P4). Billed in arrears, month
 * by month (a quarter or a year is the sum of its months, BR-SAAS-012):
 * <ul>
 *   <li>each item (module / add-on) of each subscription active in the month pays its monthly amount × the share of
 *       the month it was active, so a mid-month upgrade, module start or end is prorated by day (BR-SAAS-011);</li>
 *   <li>PEPM quantity = max(committed seats, billable persons of the module on the last day of the month, D-10);
 *       FLAT = 1; USAGE = the month's metered counter of the add-on ({@code addon.sms_sent} → SMS_SENT);</li>
 *   <li>the contract price of the item replaces the list price; the minimum monthly fee applies;</li>
 *   <li>then the promotion codes and the prepay discount of the billing cycle, each a negative line, both on the
 *       amount before promotions and stacked (D-dev1-05); all discounts together never exceed the amount, nor take
 *       it below the items' minimum monthly fees; a non-stackable promotion is never combined: the larger of it and
 *       the stack applies;</li>
 *   <li>line amounts are whole dong (half-up); VAT is computed once on the subtotal of the VAT group (one group per
 *       price book), rounded half-up, never line by line (D-dev1-03) [verify-legal].</li>
 * </ul>
 * Pure: everything it needs is passed in.
 */
public final class InvoiceCalculator {

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");

    /** One item of a subscription; {@code endDate} inclusive, null = open; price null = take it from the book. */
    public record Item(String code, String basis, LocalDate startDate, LocalDate endDate, BigDecimal priceOverride,
            Integer committedSeats) {
    }

    /** A subscription with its own dates (inclusive) and the items that ran on it. */
    public record Sub(String planCode, LocalDate startDate, LocalDate endDate, Integer committedSeats,
            List<Item> items) {
    }

    /** A promotion applied to the tenant: {@code validTo} exclusive, null = open. */
    public record Promo(String code, String type, BigDecimal value, List<String> appliesTo, LocalDate validFrom,
            LocalDate validTo, boolean stackable) {

        public Promo(String code, String type, BigDecimal value, List<String> appliesTo, LocalDate validFrom,
                LocalDate validTo) {
            this(code, type, value, appliesTo, validFrom, validTo, true);
        }
    }

    /** Price lookup: (item code, plan code) → list price, empty when the book has none. */
    public interface PriceList {
        Optional<Price> price(String itemCode, String planCode);
    }

    public record Input(Period period, String billingCycle, List<Sub> subscriptions, PriceList prices,
            Map<YearMonth, Map<String, BigDecimal>> billable, Map<YearMonth, Map<String, BigDecimal>> counters,
            List<Promo> promos, BigDecimal cycleDiscountRate, BigDecimal vatRate) {
    }

    public record Line(String itemCode, String description, BigDecimal quantity, BigDecimal unitPrice,
            BigDecimal amount, String month) {
    }

    public record Result(List<Line> lines, BigDecimal subtotal, BigDecimal vat, BigDecimal total,
            List<String> warnings) {
    }

    private InvoiceCalculator() {
    }

    public static Result calculate(Input in) {
        List<Line> lines = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        BigDecimal floor = BigDecimal.ZERO;
        for (YearMonth m : in.period().months()) {
            for (Sub s : in.subscriptions()) {
                for (Item item : s.items()) {
                    LocalDate from = later(item.startDate(), s.startDate());
                    LocalDate to = earlier(item.endDate(), s.endDate());
                    if (to != null && to.isBefore(from)) {
                        continue;
                    }
                    long days = BillingPeriods.activeDays(from, to, m);
                    if (days == 0) {
                        continue;
                    }
                    Line l = line(in, s, item, m, days, warnings);
                    if (l != null) {
                        lines.add(l);
                        if (item.priceOverride() == null) {
                            BigDecimal min = in.prices().price(item.code(), s.planCode())
                                    .map(Price::minimumMonthly).orElse(BigDecimal.ZERO);
                            floor = floor.add(min.multiply(BillingPeriods.monthFraction(days, m)));
                        }
                    }
                }
            }
        }
        BigDecimal gross = sum(lines);
        BigDecimal allowance = gross.subtract(Pricing.vnd(floor)).max(BigDecimal.ZERO);
        List<Line> stack = new ArrayList<>();
        BigDecimal left = allowance;
        Line best = null;
        for (Promo p : in.promos()) {
            BigDecimal d = promoDiscount(p, in.period(), lines);
            if (!p.stackable()) {
                BigDecimal alone = d.min(allowance);
                if (alone.signum() > 0 && (best == null || alone.compareTo(best.amount().negate()) > 0)) {
                    best = discountLine("promo." + p.code(), "Khuyến mại " + p.code(), alone);
                }
                continue;
            }
            d = d.min(left);
            if (d.signum() > 0) {
                stack.add(discountLine("promo." + p.code(), "Khuyến mại " + p.code(), d));
                left = left.subtract(d);
            }
        }
        BigDecimal rate = in.cycleDiscountRate() == null ? BigDecimal.ZERO : in.cycleDiscountRate();
        if (rate.signum() > 0 && gross.signum() > 0) {
            BigDecimal d = Pricing.vnd(gross.multiply(rate)).min(left);
            if (d.signum() > 0) {
                stack.add(discountLine("discount.prepay", "Chiết khấu trả trước theo kỳ " + in.billingCycle(), d));
            }
        }
        if (best != null && best.amount().compareTo(sum(stack)) < 0) {
            lines.add(best);
        } else {
            lines.addAll(stack);
        }
        BigDecimal subtotal = sum(lines);
        BigDecimal vat = Pricing.vnd(subtotal.multiply(in.vatRate() == null ? BigDecimal.ZERO : in.vatRate()));
        return new Result(List.copyOf(lines), subtotal, vat, subtotal.add(vat), List.copyOf(warnings));
    }

    private static Line line(Input in, Sub s, Item item, YearMonth m, long days, List<String> warnings) {
        Optional<Price> list = in.prices().price(item.code(), s.planCode());
        if (list.isEmpty() && item.priceOverride() == null) {
            warnings.add("No price for " + item.code() + " (plan " + s.planCode() + ") in " + m.format(MONTH));
            return null;
        }
        String basis = item.basis() == null ? list.map(p -> p.perEmployee() ? "PEPM" : "FLAT").orElse("PEPM")
                : item.basis();
        Price price = item.priceOverride() != null
                ? Pricing.withOverride(list.orElse(null), item.code(), basis, item.priceOverride())
                : list.get();
        if ("FLAT".equals(basis) && price.perEmployee() && item.priceOverride() == null) {
            basis = "PEPM";
        }
        BigDecimal fraction = BillingPeriods.monthFraction(days, m);
        String when = m.format(MONTH) + (days == m.lengthOfMonth() ? "" : " (" + days + "/" + m.lengthOfMonth()
                + " ngày)");
        String key = m.format(MONTH);
        if ("USAGE".equals(basis)) {
            String metric = item.code().startsWith("addon.") ? item.code().substring(6).toUpperCase() : item.code();
            BigDecimal q = in.counters().getOrDefault(m, Map.of()).getOrDefault(metric, BigDecimal.ZERO);
            BigDecimal amount = Pricing.vnd(price.unitPrice().multiply(q));
            return new Line(item.code(), "Phí sử dụng " + item.code() + " tháng " + when, q, price.unitPrice(),
                    amount, key);
        }
        if (!price.perEmployee() || "FLAT".equals(basis)) {
            BigDecimal amount = Pricing.vnd(Pricing.monthly(price, 1).multiply(fraction));
            return new Line(item.code(), "Phí thuê bao " + item.code() + " tháng " + when, BigDecimal.ONE, amount,
                    amount, key);
        }
        BigDecimal billable = in.billable().getOrDefault(m, Map.of()).getOrDefault(item.code(), BigDecimal.ZERO);
        Integer committed = item.committedSeats() != null ? item.committedSeats() : s.committedSeats();
        long q = billable.setScale(0, RoundingMode.CEILING).longValue();
        if (committed != null && committed > q) {
            q = committed;
        }
        BigDecimal monthly = Pricing.monthly(price, q);
        String desc = "Phí thuê bao " + item.code() + " tháng " + when + ", " + q + " NV";
        if ("PEPM".equals(price.model()) && monthly.compareTo(Pricing.quantityAmount(price, q)) == 0) {
            BigDecimal qty = BigDecimal.valueOf(q).multiply(fraction).setScale(4, RoundingMode.HALF_UP);
            BigDecimal amount = Pricing.vnd(BigDecimal.valueOf(q).multiply(price.unitPrice()).multiply(fraction));
            return new Line(item.code(), desc, qty, price.unitPrice(), amount, key);
        }
        BigDecimal amount = Pricing.vnd(monthly.multiply(fraction));
        return new Line(item.code(), desc, BigDecimal.ONE, amount, amount, key);
    }

    /** A promotion's discount over the period, whole dong, before any cap. */
    private static BigDecimal promoDiscount(Promo p, Period period, List<Line> lines) {
        BigDecimal discount = BigDecimal.ZERO;
        for (YearMonth m : period.months()) {
            LocalDate last = p.validTo() == null ? null : p.validTo().minusDays(1);
            long days = BillingPeriods.activeDays(p.validFrom(), last, m);
            if (days == 0) {
                continue;
            }
            BigDecimal share = BillingPeriods.monthFraction(days, m);
            String key = m.format(MONTH);
            if ("PERCENT".equals(p.type())) {
                BigDecimal base = lines.stream().filter(l -> key.equals(l.month()))
                        .filter(l -> p.appliesTo() == null || p.appliesTo().contains(l.itemCode()))
                        .map(Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
                discount = discount.add(base.multiply(p.value()).multiply(share));
            } else {
                discount = discount.add(p.value().multiply(share));
            }
        }
        return Pricing.vnd(discount).max(BigDecimal.ZERO);
    }

    private static Line discountLine(String code, String description, BigDecimal discount) {
        return new Line(code, description, BigDecimal.ONE, discount.negate(), discount.negate(), null);
    }

    private static BigDecimal sum(List<Line> lines) {
        return lines.stream().map(Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static LocalDate later(LocalDate a, LocalDate b) {
        return b == null || a.isAfter(b) ? a : b;
    }

    private static LocalDate earlier(LocalDate a, LocalDate b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.isBefore(b) ? a : b;
    }
}
