package vn.yourhrm.people.internal.domain.expense;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Pure rules of expenses and cash advances (BR-PPL-110..113):
 * <ul>
 *   <li>Trip days: calendar days of the trip, a start on the afternoon (PM) or an end in the morning (AM) counting half
 *       a day.</li>
 *   <li>Policy limit: among the limits of the type valid on the expense date, the most specific one wins (legal entity,
 *       grade, trip scope each count one point; ties: the latest {@code validFrom}). The allowance of a line is
 *       the limit (PER_ITEM), limit x quantity (PER_DAY), or the limit less what other lines of the same trip / month
 *       already used (PER_TRIP / PER_MONTH).</li>
 *   <li>Settlement: a claim linked to a paid advance offsets the advance still open, line by line in line order;
 *       what is left of each line is reimbursed through the type's route; an advance larger than the claim leaves a
 *       receivable from the employee.</li>
 * </ul>
 * Amounts are rounded half up to the currency's minor unit (VND: whole dong).
 */
public final class ExpenseRules {

    /** One limit row. {@code legalEntityId}, {@code gradeId} null = any; {@code tripScope} ANY / DOMESTIC / OVERSEAS. */
    public record Limit(UUID id, UUID legalEntityId, UUID gradeId, String tripScope, String basis,
            BigDecimal amount, String enforcement, LocalDate validFrom, LocalDate validTo) {
    }

    /** {@code allowed} null = no limit; {@code over} = amount above the allowance (zero when within). */
    public record Check(Limit limit, BigDecimal allowed, BigDecimal over) {
        public boolean overLimit() {
            return over.signum() > 0;
        }

        public boolean blocking() {
            return overLimit() && "BLOCK".equals(limit.enforcement());
        }
    }

    public record Allocation(BigDecimal offset, BigDecimal reimbursed) {
    }

    public record Settlement(BigDecimal offset, BigDecimal payable, BigDecimal receivable, List<Allocation> lines) {
    }

    private ExpenseRules() {
    }

    public static int minorUnits(String currency) {
        return "VND".equals(currency) ? 0 : 2;
    }

    public static BigDecimal money(BigDecimal v, String currency) {
        return v == null ? null : v.setScale(minorUnits(currency), RoundingMode.HALF_UP);
    }

    public static BigDecimal tripDays(LocalDate start, LocalDate end, String startPart, String endPart) {
        BigDecimal days = BigDecimal.valueOf(ChronoUnit.DAYS.between(start, end) + 1);
        if (start.equals(end)) {
            return "FULL".equals(startPart) && "FULL".equals(endPart) ? BigDecimal.ONE : new BigDecimal("0.5");
        }
        if ("PM".equals(startPart)) {
            days = days.subtract(new BigDecimal("0.5"));
        }
        if ("AM".equals(endPart)) {
            days = days.subtract(new BigDecimal("0.5"));
        }
        return days;
    }

    /** The applicable limit on {@code date} for the employee's legal entity, grade and the trip scope (null = none). */
    public static Optional<Limit> applicable(List<Limit> limits, LocalDate date, UUID legalEntityId, UUID gradeId,
            Boolean overseas) {
        String scope = overseas == null ? null : overseas ? "OVERSEAS" : "DOMESTIC";
        return limits.stream()
                .filter(l -> !date.isBefore(l.validFrom()) && (l.validTo() == null || date.isBefore(l.validTo())))
                .filter(l -> l.legalEntityId() == null || l.legalEntityId().equals(legalEntityId))
                .filter(l -> l.gradeId() == null || l.gradeId().equals(gradeId))
                .filter(l -> "ANY".equals(l.tripScope()) || l.tripScope().equals(scope))
                .max(Comparator.comparingInt(ExpenseRules::specificity).thenComparing(Limit::validFrom));
    }

    private static int specificity(Limit l) {
        return (l.legalEntityId() == null ? 0 : 1) + (l.gradeId() == null ? 0 : 1)
                + ("ANY".equals(l.tripScope()) ? 0 : 1);
    }

    /**
     * Checks one line against the limit. {@code usedElsewhere} = amounts of other lines of the same type in the same
     * trip (PER_TRIP) or calendar month (PER_MONTH); ignored for the other bases.
     */
    public static Check check(Limit limit, BigDecimal amount, BigDecimal quantity, BigDecimal usedElsewhere,
            String currency) {
        if (limit == null) {
            return new Check(null, null, BigDecimal.ZERO);
        }
        BigDecimal allowed = switch (limit.basis()) {
            case "PER_DAY" -> limit.amount().multiply(quantity == null ? BigDecimal.ONE : quantity);
            case "PER_TRIP", "PER_MONTH" -> limit.amount()
                    .subtract(usedElsewhere == null ? BigDecimal.ZERO : usedElsewhere).max(BigDecimal.ZERO);
            default -> limit.amount();
        };
        allowed = money(allowed, currency);
        BigDecimal over = amount.subtract(allowed).max(BigDecimal.ZERO);
        return new Check(limit, allowed, money(over, currency));
    }

    /** Offsets {@code advanceOpen} (null / zero = no advance) against the line amounts in order. */
    public static Settlement settle(List<BigDecimal> lineAmounts, BigDecimal advanceOpen, String currency) {
        BigDecimal left = advanceOpen == null ? BigDecimal.ZERO : advanceOpen;
        BigDecimal total = BigDecimal.ZERO;
        List<Allocation> out = new ArrayList<>();
        for (BigDecimal a : lineAmounts) {
            BigDecimal off = a.min(left);
            left = left.subtract(off);
            total = total.add(a);
            out.add(new Allocation(money(off, currency), money(a.subtract(off), currency)));
        }
        BigDecimal open = advanceOpen == null ? BigDecimal.ZERO : advanceOpen;
        BigDecimal offset = open.subtract(left);
        return new Settlement(money(offset, currency), money(total.subtract(offset), currency), money(left, currency),
                List.copyOf(out));
    }

    /** Vietnamese enterprise tax code: 10 digits, or 10 digits + "-" + 3 digits for a branch. */
    public static boolean validTaxCode(String code) {
        return code != null && code.matches("^[0-9]{10}(-[0-9]{3})?$");
    }
}
