package vn.yourhrm.shared.workflow.api;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * A no-code condition on a request (BR-CORE-051/053): {@code field op values}. Used by definition applicability rules
 * and by a step's {@code skipIf}. The field is one of the process type's condition fields or a built-in field of the
 * request ({@link #BUILT_IN}). Comparisons are numeric when both sides are numbers, else textual.
 */
public record StepCondition(String field, Op op, List<String> values) {

    /** Request attributes every process type has. */
    public static final Set<String> BUILT_IN = Set.of("legalEntityId", "orgUnitId", "locationId",
            "employeeCategoryId", "gradeId");

    public enum Op {
        EQ, NE, IN, NOT_IN, GT, GTE, LT, LTE, EMPTY, NOT_EMPTY;

        /** Operators that compare with exactly one value. */
        public boolean singleValue() {
            return this == EQ || this == NE || this == GT || this == GTE || this == LT || this == LTE;
        }

        public boolean numeric() {
            return this == GT || this == GTE || this == LT || this == LTE;
        }
    }

    public StepCondition {
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(op, "op");
        values = values == null ? List.of() : List.copyOf(values);
    }

    /** Does {@code request} (field -> value) satisfy the condition? A missing value only satisfies EMPTY / NE / NOT_IN. */
    public boolean test(Map<String, ?> request) {
        Object raw = request.get(field);
        String v = raw == null ? null : String.valueOf(raw);
        boolean empty = v == null || v.isBlank();
        return switch (op) {
            case EMPTY -> empty;
            case NOT_EMPTY -> !empty;
            case EQ -> !empty && equal(v, first());
            case NE -> empty || !equal(v, first());
            case IN -> !empty && values.stream().anyMatch(x -> equal(v, x));
            case NOT_IN -> empty || values.stream().noneMatch(x -> equal(v, x));
            case GT, GTE, LT, LTE -> !empty && compare(v, first());
        };
    }

    private String first() {
        return values.isEmpty() ? null : values.getFirst();
    }

    private static boolean equal(String a, String b) {
        if (b == null) {
            return false;
        }
        BigDecimal x = number(a);
        BigDecimal y = number(b);
        return x != null && y != null ? x.compareTo(y) == 0 : a.equals(b);
    }

    private boolean compare(String a, String b) {
        if (b == null) {
            return false;
        }
        BigDecimal x = number(a);
        BigDecimal y = number(b);
        int c = x != null && y != null ? x.compareTo(y) : a.compareTo(b);
        return switch (op) {
            case GT -> c > 0;
            case GTE -> c >= 0;
            case LT -> c < 0;
            case LTE -> c <= 0;
            default -> false;
        };
    }

    static BigDecimal number(String s) {
        if (s == null) {
            return null;
        }
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Every condition holds (an empty list holds). */
    public static boolean all(List<StepCondition> conditions, Map<String, ?> request) {
        return conditions.stream().allMatch(c -> c.test(request));
    }
}
