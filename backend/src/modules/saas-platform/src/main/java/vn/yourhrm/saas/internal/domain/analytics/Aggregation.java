package vn.yourhrm.saas.internal.domain.analytics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import vn.yourhrm.saas.internal.domain.reporting.Cells;

/**
 * The in-memory engine of the report designer and dashboards (BR-SAAS-049/050, D-dev4-12 (b)): filters, groups by up
 * to two dimensions and aggregates the rows of one governed dataset (already scoped and masked for the viewer). No
 * SQL is ever written by a user: a design names dataset columns and closed-list operators only. A masked cell
 * ({@link Cells#MASKED}) stays masked: a measure over a column the viewer may not see is masked as a whole, and a
 * masked dimension groups under the masked value.
 */
public final class Aggregation {

    public static final Set<String> AGGREGATES = Set.of("COUNT", "SUM", "AVG", "MIN", "MAX");
    public static final Set<String> OPERATORS = Set.of("EQ", "NE", "CONTAINS", "GT", "GE", "LT", "LE", "EMPTY",
            "NOT_EMPTY");
    public static final int MAX_DIMENSIONS = 2;
    public static final int MAX_MEASURES = 6;

    public record Measure(String column, String aggregate) {
    }

    public record Filter(String column, String operator, String value) {
    }

    /**
     * @param dimensions group-by columns (0..2); none = one total row (or the raw rows when there is no measure)
     * @param measures   aggregates; COUNT may name no column
     * @param sortBy     an output column key ({@code dimension} or {@code AGG(column)}), null = by dimensions
     * @param limit      max output rows
     */
    public record Spec(List<String> dimensions, List<Measure> measures, List<Filter> filters, String sortBy,
            Boolean descending, Integer limit) {

        public Spec {
            descending = Boolean.TRUE.equals(descending);
            limit = limit == null || limit <= 0 ? 1000 : limit;
            dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
            measures = measures == null ? List.of() : List.copyOf(measures);
            filters = filters == null ? List.of() : List.copyOf(filters);
        }
    }

    public record Result(List<String> columns, List<List<Object>> rows, boolean truncated) {
    }

    private Aggregation() {
    }

    /** The output key of a measure, e.g. {@code SUM(amount)} or {@code COUNT}. */
    public static String key(Measure m) {
        return m.column() == null || m.column().isBlank() ? m.aggregate() : m.aggregate() + "(" + m.column() + ")";
    }

    /**
     * Checks a spec against the dataset's columns; returns the problem or null.
     */
    public static String problem(Spec spec, List<String> columns) {
        if (spec.dimensions().size() > MAX_DIMENSIONS) {
            return "At most " + MAX_DIMENSIONS + " dimensions";
        }
        if (spec.measures().size() > MAX_MEASURES) {
            return "At most " + MAX_MEASURES + " measures";
        }
        for (String d : spec.dimensions()) {
            if (!columns.contains(d)) {
                return "Unknown column " + d;
            }
        }
        for (Measure m : spec.measures()) {
            if (m.aggregate() == null || !AGGREGATES.contains(m.aggregate())) {
                return "Unknown aggregate " + m.aggregate();
            }
            boolean noColumn = m.column() == null || m.column().isBlank();
            if (noColumn ? !"COUNT".equals(m.aggregate()) : !columns.contains(m.column())) {
                return "Unknown column " + m.column();
            }
        }
        for (Filter f : spec.filters()) {
            if (!columns.contains(f.column())) {
                return "Unknown column " + f.column();
            }
            if (f.operator() == null || !OPERATORS.contains(f.operator())) {
                return "Unknown operator " + f.operator();
            }
        }
        if (spec.limit() < 1 || spec.limit() > 10_000) {
            return "The row limit is 1..10000";
        }
        return null;
    }

    public static Result run(Spec spec, List<String> columns, List<List<Object>> rows) {
        String p = problem(spec, columns);
        if (p != null) {
            throw new IllegalArgumentException(p);
        }
        List<List<Object>> kept = rows.stream().filter(r -> spec.filters().stream()
                .allMatch(f -> matches(r.get(columns.indexOf(f.column())), f))).toList();
        if (spec.measures().isEmpty()) {
            List<String> out = spec.dimensions().isEmpty() ? columns : spec.dimensions();
            List<List<Object>> projected = new ArrayList<>();
            for (List<Object> r : kept) {
                projected.add(out.stream().map(c -> r.get(columns.indexOf(c))).toList());
            }
            return finish(out, projected, spec);
        }
        Map<List<Object>, List<List<Object>>> groups = new LinkedHashMap<>();
        for (List<Object> r : kept) {
            List<Object> k = spec.dimensions().stream().map(d -> r.get(columns.indexOf(d))).toList();
            groups.computeIfAbsent(k, x -> new ArrayList<>()).add(r);
        }
        if (groups.isEmpty() && spec.dimensions().isEmpty()) {
            groups.put(List.of(), List.of());
        }
        List<String> out = new ArrayList<>(spec.dimensions());
        spec.measures().forEach(m -> out.add(key(m)));
        List<List<Object>> result = new ArrayList<>();
        groups.forEach((k, members) -> {
            List<Object> row = new ArrayList<>(k);
            for (Measure m : spec.measures()) {
                row.add(aggregate(m, members, m.column() == null || m.column().isBlank() ? -1
                        : columns.indexOf(m.column())));
            }
            result.add(row);
        });
        return finish(out, result, spec);
    }

    private static Result finish(List<String> out, List<List<Object>> rows, Spec spec) {
        List<List<Object>> sorted = new ArrayList<>(rows);
        int sortIndex = spec.sortBy() == null ? -1 : out.indexOf(spec.sortBy());
        Comparator<List<Object>> cmp;
        if (sortIndex >= 0) {
            cmp = Comparator.comparing(r -> r.get(sortIndex), Aggregation::compare);
        } else {
            int dims = spec.measures().isEmpty() ? 0 : spec.dimensions().size();
            cmp = (a, b) -> {
                for (int i = 0; i < dims; i++) {
                    int c = compare(a.get(i), b.get(i));
                    if (c != 0) {
                        return c;
                    }
                }
                return 0;
            };
        }
        sorted.sort(spec.descending() ? cmp.reversed() : cmp);
        boolean truncated = sorted.size() > spec.limit();
        return new Result(List.copyOf(out), truncated ? List.copyOf(sorted.subList(0, spec.limit()))
                : List.copyOf(sorted), truncated);
    }

    static Object aggregate(Measure m, List<List<Object>> rows, int index) {
        if ("COUNT".equals(m.aggregate())) {
            return index < 0 ? (long) rows.size() : rows.stream().filter(r -> r.get(index) != null).count();
        }
        List<Object> values = rows.stream().map(r -> r.get(index)).filter(Objects::nonNull).toList();
        if (values.stream().anyMatch(Cells.MASKED::equals)) {
            return Cells.MASKED;
        }
        if (values.isEmpty()) {
            return null;
        }
        switch (m.aggregate()) {
            case "MIN":
                return values.stream().min(Aggregation::compare).orElse(null);
            case "MAX":
                return values.stream().max(Aggregation::compare).orElse(null);
            default:
                BigDecimal sum = BigDecimal.ZERO;
                for (Object v : values) {
                    BigDecimal n = number(v);
                    if (n == null) {
                        return null;
                    }
                    sum = sum.add(n);
                }
                return "SUM".equals(m.aggregate()) ? sum
                        : sum.divide(BigDecimal.valueOf(values.size()), 4, RoundingMode.HALF_UP).stripTrailingZeros();
        }
    }

    static boolean matches(Object cell, Filter f) {
        String op = f.operator();
        if ("EMPTY".equals(op)) {
            return cell == null || cell.toString().isBlank();
        }
        if ("NOT_EMPTY".equals(op)) {
            return cell != null && !cell.toString().isBlank();
        }
        if (cell == null || Cells.MASKED.equals(cell)) {
            return "NE".equals(op);
        }
        String v = f.value() == null ? "" : f.value();
        return switch (op) {
            case "EQ" -> compare(cell, parse(cell, v)) == 0;
            case "NE" -> compare(cell, parse(cell, v)) != 0;
            case "CONTAINS" -> cell.toString().toLowerCase(Locale.ROOT).contains(v.toLowerCase(Locale.ROOT));
            case "GT" -> compare(cell, parse(cell, v)) > 0;
            case "GE" -> compare(cell, parse(cell, v)) >= 0;
            case "LT" -> compare(cell, parse(cell, v)) < 0;
            case "LE" -> compare(cell, parse(cell, v)) <= 0;
            default -> false;
        };
    }

    /** The filter value in the cell's type (number, ISO date, else text). */
    static Object parse(Object cell, String v) {
        try {
            if (cell instanceof Number) {
                return new BigDecimal(v.strip());
            }
            if (cell instanceof LocalDate) {
                return LocalDate.parse(v.strip());
            }
        } catch (RuntimeException e) {
            return v;
        }
        return v;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    static int compare(Object a, Object b) {
        if (a == null || b == null) {
            return a == null ? (b == null ? 0 : -1) : 1;
        }
        BigDecimal na = number(a);
        BigDecimal nb = number(b);
        if (na != null && nb != null) {
            return na.compareTo(nb);
        }
        if (a instanceof Comparable ca && a.getClass().isInstance(b)) {
            return ca.compareTo(b);
        }
        return a.toString().compareTo(b.toString());
    }

    static BigDecimal number(Object v) {
        if (v instanceof BigDecimal b) {
            return b;
        }
        if (v instanceof Long || v instanceof Integer || v instanceof Short) {
            return BigDecimal.valueOf(((Number) v).longValue());
        }
        if (v instanceof Number n) {
            return new BigDecimal(n.toString());
        }
        return null;
    }
}
