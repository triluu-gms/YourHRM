package vn.yourhrm.payroll.internal.domain.component;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Canonical JSON for hashing configuration (NFR-PAY-002/003; {@code pay.run_config_snapshot.config_sha256}): one
 * spelling per value so that equal configurations always hash equally.
 *
 * <ul>
 * <li>Object keys sorted (String natural order), no whitespace; a {@code null} value is omitted (absent = null);
 * <li>{@link BigDecimal} as a JSON string in plain notation without trailing zeros ({@code "730000"}, {@code "0.5"},
 * never {@code 7.3E+5}); integers as JSON numbers; booleans as JSON booleans;
 * <li>{@link LocalDate} as {@code yyyy-MM-dd}, {@link UUID} lower case, enums by name;
 * <li>strings escaped per RFC 8259 ({@code "}, {@code \}, control characters as {@code \}{@code uXXXX}); other
 * characters as UTF-8;
 * <li>no timestamps, no floating point.
 * </ul>
 */
public final class CanonicalJson {

    private CanonicalJson() {
    }

    /** The canonical text of {@code value} (Map with String keys, List, String, Boolean, Integer, Long, ...). */
    public static String write(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value);
        return out.toString();
    }

    /** The value with every number, date, id and enum in its canonical string form and every map sorted. */
    public static Object normalise(Object value) {
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            map.forEach((k, v) -> {
                if (v != null) {
                    sorted.put((String) k, normalise(v));
                }
            });
            return sorted;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(CanonicalJson::normalise).toList();
        }
        if (value instanceof BigDecimal d) {
            return plain(d);
        }
        if (value instanceof LocalDate || value instanceof UUID) {
            return value.toString();
        }
        if (value instanceof Enum<?> e) {
            return e.name();
        }
        return value;
    }

    /** Lower-case hex SHA-256 of the UTF-8 bytes of {@code text}. */
    public static String sha256Hex(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }

    static String plain(BigDecimal d) {
        return d.signum() == 0 ? "0" : d.stripTrailingZeros().toPlainString();
    }

    private static void write(StringBuilder out, Object value) {
        Object v = normalise(value);
        switch (v) {
            case null -> out.append("null");
            case Map<?, ?> map -> {
                out.append('{');
                boolean first = true;
                for (var e : map.entrySet()) {
                    if (!first) {
                        out.append(',');
                    }
                    first = false;
                    string(out, (String) e.getKey());
                    out.append(':');
                    write(out, e.getValue());
                }
                out.append('}');
            }
            case List<?> list -> {
                out.append('[');
                for (int i = 0; i < list.size(); i++) {
                    if (i > 0) {
                        out.append(',');
                    }
                    write(out, list.get(i));
                }
                out.append(']');
            }
            case String s -> string(out, s);
            case Boolean b -> out.append(b.booleanValue());
            case Integer i -> out.append(i.intValue());
            case Long l -> out.append(l.longValue());
            default -> throw new IllegalArgumentException("Not a canonical JSON value: " + v.getClass().getName());
        }
    }

    private static void string(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
                out.append('\\').append(c);
            } else if (c < 0x20) {
                out.append(String.format("\\u%04x", (int) c));
            } else {
                out.append(c);
            }
        }
        out.append('"');
    }
}
