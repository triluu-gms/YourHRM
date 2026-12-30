package vn.yourhrm.payroll.internal.domain.costalloc;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Cost allocation of one employee's cost in a run (BR-PAY-114, Phase 2). Pure and deterministic.
 *
 * <ul>
 * <li>The employee cost is gross + employer contributions (SI/HI/UI/TNLĐ-BNN employer shares and KPCĐ): the result
 * lines of the kinds {@link #COST_KINDS}.</li>
 * <li>PERCENT: the rule's splits (they sum to 100). PROJECT_TIME: the employee's project hours of the period, each
 * target's share = its hours / all hours. Neither (no rule, or PROJECT_TIME without hours): DEFAULT_ASSIGNMENT, 100 %
 * to the employee's default cost centre from People/Core; without one nothing is allocated (reported).</li>
 * <li>Amounts are whole VND, HALF_UP; the rounding difference goes to the largest share (the first on a tie), so the
 * shares always add up to the cost. Percentages keep 4 decimals.</li>
 * </ul>
 */
public final class CostAllocator {

    /**
     * A project is named by the customer's ERP project code (decision PAY-P2-07; Core has no project catalogue yet,
     * a code can be mapped to one later): 1..50 characters, letters / digits first, then letters, digits, space and
     * {@code . _ - /}.
     */
    public static final int PROJECT_CODE_MAX = 50;
    private static final java.util.regex.Pattern PROJECT_CODE =
            java.util.regex.Pattern.compile("[\\p{L}\\p{N}][\\p{L}\\p{N} ._/-]{0," + (PROJECT_CODE_MAX - 1) + "}");

    /** Result-line kinds that make the employee cost. */
    public static final Set<String> COST_KINDS = Set.of("EARNING", "ALLOWANCE", "EMPLOYER_CONTRIBUTION");

    public enum Basis {
        DEFAULT_ASSIGNMENT, PERCENT, PROJECT_TIME, MANUAL
    }

    /** A target with its weight: a percent (PERCENT) or hours (PROJECT_TIME). */
    public record Target(UUID costCentreId, String projectCode, BigDecimal weight) {
    }

    /** One allocated share. */
    public record Share(UUID costCentreId, String projectCode, Basis basis, BigDecimal pct, BigDecimal amount) {
    }

    /** The outcome; {@code note} says why the default was used or nothing was allocated (null when none). */
    public record Allocation(List<Share> shares, String note) {
    }

    private CostAllocator() {
    }

    /**
     * @param cost              the employee cost
     * @param basis             the rule's basis, null = no rule
     * @param targets           PERCENT splits or PROJECT_TIME hours
     * @param defaultCostCentre the employee's default cost centre (may be null)
     */
    public static Allocation allocate(BigDecimal cost, Basis basis, List<Target> targets, UUID defaultCostCentre) {
        List<Target> weighted = targets == null ? List.of() : targets.stream()
                .filter(t -> t.weight() != null && t.weight().signum() > 0).toList();
        String note = null;
        if (basis == Basis.PROJECT_TIME && weighted.isEmpty()) {
            note = "no-project-hours";
        }
        if (basis == null || basis == Basis.DEFAULT_ASSIGNMENT || weighted.isEmpty()) {
            if (defaultCostCentre == null) {
                return new Allocation(List.of(), note == null ? "no-cost-centre" : note + ",no-cost-centre");
            }
            return new Allocation(List.of(new Share(defaultCostCentre, null, Basis.DEFAULT_ASSIGNMENT,
                    new BigDecimal("100.0000"), whole(cost))), note);
        }
        BigDecimal total = weighted.stream().map(Target::weight).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal wholeCost = whole(cost);
        List<Share> shares = new ArrayList<>();
        BigDecimal allocated = BigDecimal.ZERO;
        for (Target t : weighted) {
            BigDecimal pct = t.weight().multiply(BigDecimal.valueOf(100)).divide(total, 4, RoundingMode.HALF_UP);
            BigDecimal amount = wholeCost.multiply(t.weight()).divide(total, 0, RoundingMode.HALF_UP);
            allocated = allocated.add(amount);
            shares.add(new Share(t.costCentreId(), t.projectCode(), basis, pct, amount));
        }
        BigDecimal diff = wholeCost.subtract(allocated);
        if (diff.signum() != 0) {
            Share big = shares.stream().max(Comparator.comparing(Share::amount)
                    .thenComparing(s -> -shares.indexOf(s))).orElseThrow();
            int i = shares.indexOf(big);
            shares.set(i, new Share(big.costCentreId(), big.projectCode(), big.basis(), big.pct(),
                    big.amount().add(diff)));
        }
        return new Allocation(List.copyOf(shares), null);
    }

    /**
     * Splits one amount by the shares' percentages, whole VND HALF_UP, the difference on the largest part: the parts
     * add up to {@code amount} (used to split each GL cost line of the employee).
     */
    public static List<BigDecimal> split(BigDecimal amount, List<BigDecimal> pcts) {
        List<BigDecimal> parts = new ArrayList<>();
        BigDecimal sum = BigDecimal.ZERO;
        BigDecimal totalPct = pcts.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        for (BigDecimal p : pcts) {
            BigDecimal part = amount.multiply(p).divide(totalPct, 0, RoundingMode.HALF_UP);
            parts.add(part);
            sum = sum.add(part);
        }
        BigDecimal diff = amount.subtract(sum);
        if (diff.signum() != 0 && !parts.isEmpty()) {
            int big = 0;
            for (int i = 1; i < parts.size(); i++) {
                if (parts.get(i).abs().compareTo(parts.get(big).abs()) > 0) {
                    big = i;
                }
            }
            parts.set(big, parts.get(big).add(diff));
        }
        return parts;
    }

    /** The project code as stored: stripped, null when blank. */
    public static String projectCode(String raw) {
        return raw == null || raw.isBlank() ? null : raw.strip();
    }

    /** Whether a (stripped, non-null) project code is acceptable (PAY-P2-07). */
    public static boolean validProjectCode(String code) {
        return code != null && PROJECT_CODE.matcher(code).matches();
    }

    /** Validates PERCENT splits: at least one, each above 0, distinct targets, sum exactly 100. */
    public static String checkPercent(List<Target> splits) {
        if (splits == null || splits.isEmpty()) {
            return "splits-required";
        }
        BigDecimal sum = BigDecimal.ZERO;
        List<String> seen = new ArrayList<>();
        for (Target t : splits) {
            if (t.costCentreId() == null && t.projectCode() == null) {
                return "split-target-required";
            }
            if (t.projectCode() != null && !validProjectCode(t.projectCode())) {
                return "invalid-project-code";
            }
            if (t.weight() == null || t.weight().signum() <= 0 || t.weight().scale() > 4) {
                return "invalid-split-pct";
            }
            String key = Objects.toString(t.costCentreId()) + "|" + Objects.toString(t.projectCode());
            if (seen.contains(key)) {
                return "duplicate-split";
            }
            seen.add(key);
            sum = sum.add(t.weight());
        }
        return sum.compareTo(BigDecimal.valueOf(100)) == 0 ? null : "splits-not-100";
    }

    private static BigDecimal whole(BigDecimal v) {
        return v.setScale(0, RoundingMode.HALF_UP);
    }
}
