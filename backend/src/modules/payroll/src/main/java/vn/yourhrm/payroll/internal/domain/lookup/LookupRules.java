package vn.yourhrm.payroll.internal.domain.lookup;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;
import vn.yourhrm.payroll.internal.domain.component.ComponentRules;
import vn.yourhrm.payroll.internal.domain.formula.Band;
import vn.yourhrm.payroll.internal.domain.formula.LookupKeys;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.expression.YflType;

/**
 * Rules of lookup tables (BR-PAY-005, US-PAY-004): the definition, the rows of a version (typed keys in canonical form,
 * no duplicate keys, typed values; bands ordered, contiguous and open only at the end) and the canonical hash of the
 * rows that is frozen at publication. Every problem is a 422 naming the rows concerned.
 */
public final class LookupRules {

    /** Same pattern as DDL {@code lookup_table_code_ck} (and component codes). */
    static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,39}$");

    public static final Set<YflType> KEY_TYPES = Set.of(YflType.TEXT, YflType.INTEGER, YflType.DECIMAL);
    public static final Set<YflType> VALUE_TYPES = Set.of(YflType.DECIMAL, YflType.INTEGER, YflType.TEXT,
            YflType.BOOLEAN);

    /** Rows of one version; enough for any pay scale or rate table, small enough to snapshot. */
    public static final int MAX_ROWS = 5_000;
    public static final int MAX_TEXT = 200;

    /** A row as entered: keys and value as text (numbers are written as text so they stay exact). */
    public record RowInput(List<String> keys, String value, BigDecimal from, BigDecimal to, BigDecimal rate,
            BigDecimal fixed) {
    }

    private LookupRules() {
    }

    public static LookupTableDef definition(String code, String nameVi, String nameEn, String kind,
            List<String> keyTypes, String valueType) {
        LookupTableDef.Kind k = parseKind(kind);
        List<YflType> keys = keyTypes == null ? List.of() : keyTypes.stream().map(LookupRules::parseType).toList();
        YflType value = valueType == null || valueType.isBlank() ? YflType.DECIMAL : parseType(valueType);
        if (k == LookupTableDef.Kind.KEYED) {
            if (keys.isEmpty() || keys.size() > 3 || !KEY_TYPES.containsAll(keys)) {
                throw invalid("invalid-key-types", "A KEYED table has 1 to 3 keys, each TEXT, INTEGER or DECIMAL");
            }
            if (!VALUE_TYPES.contains(value)) {
                throw invalid("invalid-value-type", "The value type is DECIMAL, INTEGER, TEXT or BOOLEAN");
            }
        } else if (!keys.isEmpty() || value != YflType.DECIMAL) {
            throw invalid("invalid-key-types", "A BANDS table has no keys and DECIMAL bands");
        }
        return new LookupTableDef(code(code), ComponentRules.nameVi(nameVi), ComponentRules.nameEn(nameEn), k, keys,
                value);
    }

    public static String code(String raw) {
        String c = raw == null ? null : raw.strip().toUpperCase(Locale.ROOT);
        if (c == null || !CODE.matcher(c).matches()) {
            throw invalid("invalid-table-code", "The table code is 2-40 upper-case letters, digits or '_', starting"
                    + " with a letter (e.g. BANG_LUONG_VP, TY_LE_CA_DEM)");
        }
        return c;
    }

    /**
     * Validates the rows of a version of {@code def}. KEYED: each key parsed by its type and written canonically
     * ({@link LookupKeys}), the value by the value type, no two rows with the same keys. BANDS: bands sorted by their
     * lower bound, then {@link Band#problems} (contiguous, open only at the end). At least one row.
     */
    public static List<LookupRow> rows(LookupTableDef def, List<RowInput> input) {
        if (input == null || input.isEmpty()) {
            throw invalid("rows-required", "A version needs at least one row");
        }
        if (input.size() > MAX_ROWS) {
            throw invalid("too-many-rows", "A version has at most " + MAX_ROWS + " rows");
        }
        return def.kind() == LookupTableDef.Kind.KEYED ? keyed(def, input) : bands(input);
    }

    private static List<LookupRow> keyed(LookupTableDef def, List<RowInput> input) {
        List<LookupRow> out = new ArrayList<>();
        List<Map<String, Object>> problems = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>();
        for (int i = 0; i < input.size(); i++) {
            int rowNo = i + 1;
            RowInput r = input.get(i);
            try {
                if (r.from() != null || r.to() != null || r.rate() != null || r.fixed() != null) {
                    throw new RowProblem("Band columns belong to BANDS tables");
                }
                List<String> raw = r.keys() == null ? List.of() : r.keys();
                if (raw.size() != def.keyTypes().size()) {
                    throw new RowProblem("Expected " + def.keyTypes().size() + " key(s), got " + raw.size());
                }
                List<String> keys = new ArrayList<>();
                for (int k = 0; k < raw.size(); k++) {
                    keys.add(LookupKeys.canonical(typed(def.keyTypes().get(k), raw.get(k), "key " + (k + 1))));
                }
                String joined = String.join("|", keys);
                Integer dup = seen.putIfAbsent(joined, rowNo);
                if (dup != null) {
                    throw new RowProblem("Same keys as row " + dup + " " + keys);
                }
                out.add(new LookupRow(rowNo, keys, typed(def.valueType(), r.value(), "value"), null));
            } catch (RowProblem e) {
                problems.add(problem(rowNo, e.getMessage()));
            }
        }
        if (!problems.isEmpty()) {
            throw rowsInvalid(problems);
        }
        return out;
    }

    private static List<LookupRow> bands(List<RowInput> input) {
        List<Map<String, Object>> problems = new ArrayList<>();
        List<Band> bands = new ArrayList<>();
        for (int i = 0; i < input.size(); i++) {
            RowInput r = input.get(i);
            if (r.keys() != null && !r.keys().isEmpty() || r.value() != null) {
                problems.add(problem(i + 1, "Keys and values belong to KEYED tables"));
                continue;
            }
            if (r.from() == null || r.rate() == null) {
                problems.add(problem(i + 1, "A band needs 'from' and 'rate'"));
                continue;
            }
            if (r.to() != null && r.to().compareTo(r.from()) <= 0) {
                problems.add(problem(i + 1, "'to' must be above 'from'"));
                continue;
            }
            bands.add(new Band(r.from(), r.to(), r.rate(), r.fixed()));
        }
        if (!problems.isEmpty()) {
            throw rowsInvalid(problems);
        }
        List<Band> sorted = bands.stream().sorted(Comparator.comparing(Band::from)).toList();
        List<String> shape = Band.problems(sorted);
        if (!shape.isEmpty()) {
            throw ApiException.unprocessable("invalid-bands", "The bands must be contiguous"
                    + " (each 'from' equals the previous 'to') with only the last one open-ended: " + shape,
                    Map.of("problems", shape));
        }
        List<LookupRow> out = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            out.add(new LookupRow(i + 1, List.of(), null, sorted.get(i)));
        }
        return out;
    }

    /** {@code raw} as a value of {@code type}: exact decimal, integral, text (trimmed, at most 200) or boolean. */
    static Object typed(YflType type, String raw, String what) {
        String s = raw == null ? null : raw.strip();
        if (s == null || s.isEmpty()) {
            throw new RowProblem(what + " is required");
        }
        return switch (type) {
            case DECIMAL, INTEGER -> {
                BigDecimal d;
                try {
                    d = new BigDecimal(s);
                } catch (NumberFormatException e) {
                    throw new RowProblem(what + " '" + s + "' is not a number (use '.' for decimals)");
                }
                if (type == YflType.INTEGER && d.stripTrailingZeros().scale() > 0) {
                    throw new RowProblem(what + " '" + s + "' is not a whole number");
                }
                if (d.abs().compareTo(new BigDecimal("1E18")) >= 0 || d.stripTrailingZeros().scale() > 10) {
                    throw new RowProblem(what + " '" + s + "' is out of range (below 10^18, at most 10 decimals)");
                }
                yield d;
            }
            case BOOLEAN -> switch (s.toUpperCase(Locale.ROOT)) {
                case "TRUE" -> Boolean.TRUE;
                case "FALSE" -> Boolean.FALSE;
                default -> throw new RowProblem(what + " '" + s + "' is not TRUE or FALSE");
            };
            default -> {
                if (s.length() > MAX_TEXT) {
                    throw new RowProblem(what + " is longer than " + MAX_TEXT + " characters");
                }
                yield s;
            }
        };
    }

    /**
     * The canonical SHA-256 of a version's rows (frozen with the PUBLISHED version and copied into the run snapshot):
     * the same rows always give the same hash, whatever order they were entered in for bands.
     */
    public static String rowsSha256(LookupTableDef def, List<LookupRow> rows) {
        return CanonicalJson.sha256Hex(CanonicalJson.write(CanonicalJson.normalise(canonical(def, rows))));
    }

    /** The rows as the canonical list stored in a run snapshot. */
    public static List<Map<String, Object>> canonical(LookupTableDef def, List<LookupRow> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (LookupRow r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            if (def.kind() == LookupTableDef.Kind.KEYED) {
                m.put("keys", r.keys());
                m.put("value", r.value() instanceof BigDecimal d ? LookupKeys.canonical(d) : r.value());
            } else {
                Band b = r.band();
                m.put("from", LookupKeys.canonical(b.from()));
                m.put("to", b.to() == null ? null : LookupKeys.canonical(b.to()));
                m.put("rate", LookupKeys.canonical(b.rate()));
                m.put("fixed", LookupKeys.canonical(b.fixed()));
            }
            out.add(m);
        }
        if (def.kind() == LookupTableDef.Kind.KEYED) {
            out.sort(Comparator.comparing(m -> String.join("|", castKeys(m.get("keys")))));
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<String> castKeys(Object o) {
        return (List<String>) o;
    }

    private static LookupTableDef.Kind parseKind(String raw) {
        String k = raw == null ? "" : raw.strip().toUpperCase(Locale.ROOT);
        return switch (k) {
            case "KEYED" -> LookupTableDef.Kind.KEYED;
            case "BANDS" -> LookupTableDef.Kind.BANDS;
            default -> throw invalid("invalid-table-kind", "The table kind is KEYED (LOOKUP) or BANDS (BRACKET)");
        };
    }

    private static YflType parseType(String raw) {
        try {
            return YflType.valueOf(raw.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException | NullPointerException e) {
            throw invalid("invalid-type", "Unknown type '" + raw + "'; use TEXT, INTEGER, DECIMAL or BOOLEAN");
        }
    }

    private static Map<String, Object> problem(int rowNo, String message) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("row", rowNo);
        m.put("message", message);
        return m;
    }

    private static ApiException rowsInvalid(List<Map<String, Object>> problems) {
        return ApiException.unprocessable("invalid-rows", problems.size()
                + " row(s) are invalid; first: row " + problems.getFirst().get("row") + ": "
                + problems.getFirst().get("message"), Map.of("problems", problems));
    }

    static ApiException invalid(String code, String message) {
        return ApiException.unprocessable(code, message);
    }

    /** A problem of one row, collected with its row number. */
    private static final class RowProblem extends RuntimeException {
        RowProblem(String message) {
            super(message, null, false, false);
        }
    }
}
