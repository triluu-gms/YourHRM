package vn.yourhrm.payroll.internal.domain.calc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;

/**
 * Typed reads of the kernel's legal parameters. A missing value the calculation needs is a {@link CalcError}
 * ({@code legal-parameter-missing}), never a silent zero (US-PAY-024).
 */
final class LegalReader {

    /** One bracket of the monthly progressive schedule; {@code upTo} null = no upper bound. */
    record Bracket(BigDecimal upTo, BigDecimal ratePct) {
    }

    private final LegalSource source;

    LegalReader(LegalSource source) {
        this.source = source;
    }

    Optional<Object> raw(String key, LocalDate asOf) {
        return source.value(key, asOf);
    }

    /** An optional yes/no value ({@code true}/{@code false}, also as text); {@code dflt} when absent. */
    boolean flag(String key, LocalDate asOf, boolean dflt) {
        Optional<Object> v = source.value(key, asOf);
        if (v.isEmpty() || v.get() == null) {
            return dflt;
        }
        Object x = v.get();
        if (x instanceof Boolean b) {
            return b;
        }
        String t = String.valueOf(x).strip();
        if ("true".equalsIgnoreCase(t) || "false".equalsIgnoreCase(t)) {
            return Boolean.parseBoolean(t);
        }
        throw CalcError.legal(key, "is not true or false");
    }

    BigDecimal decimal(String key, LocalDate asOf) {
        return toDecimal(key, required(key, asOf));
    }

    /** A map of decimals ({@code {"SI": 8, ...}}). */
    Map<String, BigDecimal> decimals(String key, LocalDate asOf) {
        Object v = required(key, asOf);
        if (!(v instanceof Map<?, ?> m)) {
            throw CalcError.legal(key, "is not a map");
        }
        Map<String, BigDecimal> out = new LinkedHashMap<>();
        m.forEach((k, x) -> out.put(String.valueOf(k), x == null ? null : toDecimal(key, x)));
        return out;
    }

    /** A map entry that must be there (e.g. the floor of an OT category). */
    BigDecimal entry(String key, String entry, LocalDate asOf) {
        BigDecimal v = decimals(key, asOf).get(entry);
        if (v == null) {
            throw CalcError.legal(key, "has no value for " + entry);
        }
        return v;
    }

    List<Bracket> brackets(String key, LocalDate asOf) {
        Object v = required(key, asOf);
        if (!(v instanceof List<?> list) || list.isEmpty()) {
            throw CalcError.legal(key, "is not a list of brackets");
        }
        List<Bracket> out = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m) || m.get("rate") == null) {
                throw CalcError.legal(key, "has a bracket without a rate");
            }
            Object up = m.get("upTo");
            out.add(new Bracket(up == null ? null : toDecimal(key, up), toDecimal(key, m.get("rate"))));
        }
        for (int i = 0; i < out.size() - 1; i++) {
            if (out.get(i).upTo() == null || (out.get(i + 1).upTo() != null
                    && out.get(i + 1).upTo().compareTo(out.get(i).upTo()) <= 0)) {
                throw CalcError.legal(key, "brackets must be ascending, only the last one open");
            }
        }
        return out;
    }

    private Object required(String key, LocalDate asOf) {
        return source.value(key, asOf).orElseThrow(() -> CalcError.legal(key, "is not defined on " + asOf));
    }

    private static BigDecimal toDecimal(String key, Object v) {
        if (v instanceof BigDecimal d) {
            return d;
        }
        if (v instanceof Number || v instanceof String) {
            try {
                return new BigDecimal(v.toString());
            } catch (NumberFormatException e) {
                throw CalcError.legal(key, "is not a number");
            }
        }
        throw CalcError.legal(key, "is not a number");
    }
}
