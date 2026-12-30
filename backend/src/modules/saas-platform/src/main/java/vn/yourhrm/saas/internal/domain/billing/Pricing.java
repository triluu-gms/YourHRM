package vn.yourhrm.saas.internal.domain.billing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * List-price arithmetic of the price book (BR-SAAS-010). Amounts are VND excluding VAT. A price entry is priced per
 * employee-month (PEPM, one unit price), by volume tier (PEPM_VOLUME: the whole quantity at the price of the tier it
 * falls in), graduated (PEPM_GRADUATED: each tier's slice at its own price) or flat per month (FLAT). The item's
 * minimum monthly fee applies after the quantity price. Rounding to whole dong, half-up, happens once per line
 * ({@link #vnd}) [PO-confirm D-dev1-03].
 */
public final class Pricing {

    public static final Set<String> MODELS = Set.of("PEPM", "PEPM_VOLUME", "PEPM_GRADUATED", "FLAT");

    /** One volume tier: {@code from..to} inclusive, {@code to} null = no upper bound. */
    public record Tier(int from, Integer to, BigDecimal unitPrice) {

        boolean contains(long q) {
            return q >= from && (to == null || q <= to);
        }
    }

    /** One price-book entry. */
    public record Price(String itemCode, String model, BigDecimal unitPrice, BigDecimal minimumMonthly,
            List<Tier> tiers) {

        public Price {
            if (!MODELS.contains(model)) {
                throw new IllegalArgumentException("Unknown pricing model " + model);
            }
            tiers = tiers == null ? List.of()
                    : tiers.stream().sorted(Comparator.comparingInt(Tier::from)).toList();
            unitPrice = unitPrice == null ? BigDecimal.ZERO : unitPrice;
            minimumMonthly = minimumMonthly == null ? BigDecimal.ZERO : minimumMonthly;
        }

        public boolean perEmployee() {
            return !"FLAT".equals(model);
        }
    }

    private Pricing() {
    }

    /**
     * The amount of one full month for {@code quantity} employees (ignored for FLAT), before the minimum fee is
     * applied, unrounded.
     */
    public static BigDecimal quantityAmount(Price p, long quantity) {
        if (quantity < 0) {
            throw new IllegalArgumentException("A quantity cannot be negative");
        }
        return switch (p.model()) {
            case "FLAT" -> p.unitPrice();
            case "PEPM" -> p.unitPrice().multiply(BigDecimal.valueOf(quantity));
            case "PEPM_VOLUME" -> {
                if (quantity == 0) {
                    yield BigDecimal.ZERO;
                }
                Tier t = p.tiers().stream().filter(x -> x.contains(quantity)).findFirst()
                        .orElse(p.tiers().isEmpty() ? null : p.tiers().getLast());
                yield (t == null ? p.unitPrice() : t.unitPrice()).multiply(BigDecimal.valueOf(quantity));
            }
            case "PEPM_GRADUATED" -> {
                if (p.tiers().isEmpty()) {
                    yield p.unitPrice().multiply(BigDecimal.valueOf(quantity));
                }
                BigDecimal sum = BigDecimal.ZERO;
                for (Tier t : p.tiers()) {
                    if (quantity < t.from()) {
                        break;
                    }
                    long upper = t.to() == null ? quantity : Math.min(quantity, t.to());
                    long slice = upper - t.from() + 1;
                    sum = sum.add(t.unitPrice().multiply(BigDecimal.valueOf(slice)));
                }
                yield sum;
            }
            default -> throw new IllegalStateException(p.model());
        };
    }

    /** The amount of one full month: the quantity price, at least the minimum monthly fee; unrounded. */
    public static BigDecimal monthly(Price p, long quantity) {
        return quantityAmount(p, quantity).max(p.minimumMonthly());
    }

    /** A contract price (subscription item override) replaces the list price: PEPM at that unit price, or FLAT. */
    public static Price withOverride(Price listPrice, String itemCode, String basis, BigDecimal override) {
        if (override == null) {
            return listPrice;
        }
        String model = "FLAT".equals(basis) ? "FLAT" : "PEPM";
        return new Price(itemCode, model, override, BigDecimal.ZERO, List.of());
    }

    /** Whole dong, half-up. */
    public static BigDecimal vnd(BigDecimal amount) {
        return amount.setScale(0, RoundingMode.HALF_UP);
    }

    /** Validates tiers: start at 1, contiguous, only the last one open-ended. */
    public static void checkTiers(List<Tier> tiers) {
        List<Tier> sorted = tiers.stream().sorted(Comparator.comparingInt(Tier::from)).toList();
        int expect = 1;
        for (int i = 0; i < sorted.size(); i++) {
            Tier t = sorted.get(i);
            if (t.from() != expect) {
                throw new IllegalArgumentException("Tiers must start at 1 and be contiguous (expected " + expect
                        + ", got " + t.from() + ")");
            }
            if (t.to() == null && i < sorted.size() - 1) {
                throw new IllegalArgumentException("Only the last tier may be open-ended");
            }
            if (t.to() != null && t.to() < t.from()) {
                throw new IllegalArgumentException("Tier " + t.from() + " ends before it starts");
            }
            if (t.unitPrice() == null || t.unitPrice().signum() < 0) {
                throw new IllegalArgumentException("A tier price cannot be negative");
            }
            expect = t.to() == null ? Integer.MAX_VALUE : t.to() + 1;
        }
    }
}
