package vn.yourhrm.recruitment.internal.report;

import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Turns the result of a Recruitment report service (a record with scalars, maps and lists of records or maps) into
 * "long" rows {@code (section, item, metric, value, text)} for the SaaS report framework, without compiling against
 * the field names of the result. The pipeline, selection and hiring report services belong to other slices and change
 * shape this round (R-07, R-13 by recruiter); a new or renamed field becomes new rows instead of a broken build or a
 * lost column.
 *
 * <ul>
 *   <li>a top-level scalar → section {@code SUMMARY}, metric = the field name;</li>
 *   <li>a top-level map of scalars → section = the field name, item = the key, metric {@code value};</li>
 *   <li>a top-level list of records / maps → section = the field name, item = the element's text fields joined with
 *       " / ", one row per numeric or boolean field (metric = the field name);</li>
 *   <li>nested values deeper than that are written as text.</li>
 * </ul>
 */
final class ReportFields {

    static final String SUMMARY = "SUMMARY";

    /** One output row. */
    record Row(String section, String item, String metric, BigDecimal value, String text) {
    }

    private ReportFields() {
    }

    /** The fields of a record (component order) or a map (iteration order); anything else has none. */
    static Map<String, Object> fields(Object o) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (o instanceof Map<?, ?> m) {
            m.forEach((k, v) -> out.put(String.valueOf(k), v));
        } else if (o != null && o.getClass().isRecord()) {
            for (RecordComponent c : o.getClass().getRecordComponents()) {
                try {
                    c.getAccessor().setAccessible(true);
                    out.put(c.getName(), c.getAccessor().invoke(o));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException("Cannot read " + c.getName() + " of " + o.getClass(), e);
                }
            }
        }
        return out;
    }

    static List<Row> flatten(Object result) {
        List<Row> rows = new ArrayList<>();
        for (Map.Entry<String, Object> f : fields(result).entrySet()) {
            Object v = f.getValue();
            if (v instanceof Collection<?> list) {
                for (Object element : list) {
                    element(rows, f.getKey(), element);
                }
            } else if (v instanceof Map<?, ?> map) {
                map.forEach((k, x) -> rows.add(scalar(f.getKey(), String.valueOf(k), "value", x)));
            } else if (v != null && v.getClass().isRecord()) {
                element(rows, f.getKey(), v);
            } else {
                rows.add(scalar(SUMMARY, "", f.getKey(), v));
            }
        }
        return rows;
    }

    private static void element(List<Row> rows, String section, Object element) {
        Map<String, Object> fields = fields(element);
        if (fields.isEmpty()) {
            rows.add(scalar(section, "", "value", element));
            return;
        }
        StringJoiner item = new StringJoiner(" / ");
        List<Map.Entry<String, Object>> metrics = new ArrayList<>();
        for (Map.Entry<String, Object> e : fields.entrySet()) {
            if (e.getValue() instanceof Number || e.getValue() instanceof Boolean) {
                metrics.add(e);
            } else if (e.getValue() != null && !(e.getValue() instanceof Collection<?>)
                    && !(e.getValue() instanceof Map<?, ?>)) {
                item.add(String.valueOf(e.getValue()));
            } else if (e.getValue() != null) {
                metrics.add(e);
            }
        }
        if (metrics.isEmpty()) {
            rows.add(new Row(section, item.toString(), "", null, null));
        }
        for (Map.Entry<String, Object> m : metrics) {
            rows.add(scalar(section, item.toString(), m.getKey(), m.getValue()));
        }
    }

    private static Row scalar(String section, String item, String metric, Object v) {
        BigDecimal n = number(v);
        return new Row(section, item, metric, n, n == null && v != null ? String.valueOf(v) : null);
    }

    static BigDecimal number(Object v) {
        return switch (v) {
            case BigDecimal d -> d;
            case Long l -> BigDecimal.valueOf(l);
            case Integer i -> BigDecimal.valueOf(i);
            case Short s -> BigDecimal.valueOf(s);
            case Double d -> BigDecimal.valueOf(d);
            case Float f -> BigDecimal.valueOf(f.doubleValue());
            case null, default -> null;
        };
    }
}
