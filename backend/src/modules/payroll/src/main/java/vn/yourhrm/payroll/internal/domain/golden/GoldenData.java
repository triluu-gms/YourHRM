package vn.yourhrm.payroll.internal.domain.golden;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Typed reads of the plain data of a golden file (US-PAY-115): maps, lists, text, booleans. Numbers and dates arrive as
 * text (the loader resolves only booleans and null) and are parsed exactly, never through floating point.
 */
final class GoldenData {

    private static final Pattern NUMBER = Pattern.compile("-?\\d+(\\.\\d+)?");

    private GoldenData() {
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Object o) {
        if (o == null) {
            return Map.of();
        }
        if (!(o instanceof Map<?, ?>)) {
            throw new GoldenFormatException("expected a mapping, found " + o);
        }
        return (Map<String, Object>) o;
    }

    static Map<String, Object> map(Map<String, Object> m, String key) {
        return map(m.get(key));
    }

    @SuppressWarnings("unchecked")
    static List<Object> list(Object o) {
        if (o == null) {
            return List.of();
        }
        if (!(o instanceof List<?>)) {
            throw new GoldenFormatException("expected a list, found " + o);
        }
        return (List<Object>) o;
    }

    static List<Object> list(Map<String, Object> m, String key) {
        return list(m.get(key));
    }

    static String str(Object o) {
        return o == null ? null : String.valueOf(o).strip();
    }

    static String str(Map<String, Object> m, String key, String fallback) {
        Object v = m.get(key);
        return v == null ? fallback : str(v);
    }

    static BigDecimal dec(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof BigDecimal b) {
            return b;
        }
        String s = str(o).replace("_", "");
        if (!NUMBER.matcher(s).matches()) {
            throw new GoldenFormatException("not a number: " + o);
        }
        return new BigDecimal(s);
    }

    static BigDecimal dec(Map<String, Object> m, String key) {
        return dec(m.get(key));
    }

    static LocalDate date(Object o) {
        return o == null ? null : LocalDate.parse(str(o));
    }

    static LocalDate date(Map<String, Object> m, String key) {
        return date(m.get(key));
    }

    static boolean bool(Map<String, Object> m, String key, boolean fallback) {
        Object v = m.get(key);
        if (v == null) {
            return fallback;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        throw new GoldenFormatException(key + " is true or false, found " + v);
    }

    static int integer(Map<String, Object> m, String key, int fallback) {
        Object v = m.get(key);
        return v == null ? fallback : dec(v).intValueExact();
    }

    static boolean numeric(Object o) {
        return o != null && !(o instanceof Boolean) && !(o instanceof Map<?, ?>) && !(o instanceof List<?>)
                && NUMBER.matcher(str(o).replace("_", "")).matches();
    }

    /** A legal value with every numeric text turned into an exact decimal (maps and lists deeply). */
    static Object exact(Object v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            m.forEach((k, x) -> out.put(String.valueOf(k), exact(x)));
            return out;
        }
        if (v instanceof List<?> l) {
            return l.stream().map(GoldenData::exact).toList();
        }
        return numeric(v) ? dec(v) : v;
    }

    /** Section-wise merge: keys of {@code over} replace those of {@code base}; nested mappings are merged too. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> merge(Map<String, Object> base, Map<String, Object> over) {
        Map<String, Object> out = new LinkedHashMap<>(base);
        over.forEach((k, v) -> {
            if (v instanceof Map<?, ?> vm && base.get(k) instanceof Map<?, ?> bm) {
                out.put(k, merge((Map<String, Object>) bm, (Map<String, Object>) vm));
            } else {
                out.put(k, v);
            }
        });
        return out;
    }
}
