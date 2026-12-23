package vn.yourhrm.attendance.internal.domain.policy;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The rules of a T&amp;A policy set ({@code att.policy_set.rules}, BR-ATT-083), one record per kind, parsed from and
 * written back to a JSON object. Parsing validates and normalises (upper-case enums, defaults), so the stored JSON of a
 * set is always the canonical form of its record and can be hashed into the daily inputs.
 */
public final class PolicyRules {

    private PolicyRules() {
    }

    public static final String TOLERANCE = "TOLERANCE";
    public static final String OT_DETECTION = "OT_DETECTION";
    public static final String TOIL = "TOIL";
    public static final Set<String> KINDS = Set.of(TOLERANCE, OT_DETECTION, TOIL);

    /** Target types from the most to the least specific (the order of precedence, BR-ATT-083). */
    public static final List<String> TARGET_PRECEDENCE = List.of("EMPLOYMENT", "ORG_UNIT", "EMPLOYEE_GROUP",
            "LEGAL_ENTITY", "TENANT");

    /** An invalid rule value; {@code field} names the JSON field. */
    public static final class InvalidRules extends RuntimeException {

        private final String field;

        public InvalidRules(String field, String message) {
            super(message);
            this.field = field;
        }

        public String field() {
            return field;
        }
    }

    // ================================================================================================= kinds

    /**
     * Late arrival / early departure (BR-ATT-034). Minutes within the grace are not late. Beyond it, {@code mode}:
     * MINUTES counts the minutes (all of them, or only those above the grace when {@code deductGrace} is false); BLOCK
     * rounds them up to whole blocks of {@code blockMin}; HALF_DAY counts the minutes like MINUTES up to
     * {@code halfDayAfterMin} and, above it, turns half of the day into absence (V) instead of late minutes.
     */
    public record Tolerance(Side late, Side early) {

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("late", late.toMap());
            m.put("early", early.toMap());
            return m;
        }
    }

    public static final Set<String> TOLERANCE_MODES = Set.of("MINUTES", "BLOCK", "HALF_DAY");

    public record Side(int graceMin, String mode, boolean deductGrace, Integer blockMin, Integer halfDayAfterMin) {

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("graceMin", graceMin);
            m.put("mode", mode);
            m.put("deductGrace", deductGrace);
            if (blockMin != null) {
                m.put("blockMin", blockMin);
            }
            if (halfDayAfterMin != null) {
                m.put("halfDayAfterMin", halfDayAfterMin);
            }
            return m;
        }
    }

    /**
     * Overtime detection (BR-ATT-043). {@code mode}: PRE_APPROVAL (phase-1 behaviour, only requested overtime is paid),
     * CONFIRM (presence outside the shift becomes a DETECTED draft the manager or the employee confirms) or AUTO (the
     * first {@code autoApproveMaxMin} detected minutes are approved at once, the rest is a draft to confirm). Detected
     * minutes below {@code minBlockMin} are ignored; the rest is rounded down to {@code roundingMin}.
     * {@code paidAsApproved} overrides the legal entity's setting for the group (BR-ATT-044), null = the setting.
     */
    public record OtDetection(String mode, int minBlockMin, int roundingMin, Integer autoApproveMaxMin,
            Boolean paidAsApproved) {

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("mode", mode);
            m.put("minBlockMin", minBlockMin);
            m.put("roundingMin", roundingMin);
            if (autoApproveMaxMin != null) {
                m.put("autoApproveMaxMin", autoApproveMaxMin);
            }
            if (paidAsApproved != null) {
                m.put("paidAsApproved", paidAsApproved);
            }
            return m;
        }
    }

    public static final Set<String> DETECTION_MODES = Set.of("PRE_APPROVAL", "CONFIRM", "AUTO");

    /**
     * Time off in lieu (BR-ATT-050). {@code allowed}: overtime of the group may be compensated by time off. Earned
     * minutes = paid OT minutes x {@code ratio} (per category when {@code categoryRatios} names it). Earned time expires
     * after {@code expiryMonths} (null = never); expired or, at termination, remaining minutes are PAY (handed to
     * Payroll as overtime hours of their category) or FORFEIT. {@code minutesPerDay} converts a TOIL leave day.
     */
    public record Toil(boolean allowed, BigDecimal ratio, Map<String, BigDecimal> categoryRatios, Integer expiryMonths,
            String expiryAction, String terminationAction, int minutesPerDay) {

        public BigDecimal ratioOf(String category) {
            return categoryRatios.getOrDefault(category, ratio);
        }

        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("allowed", allowed);
            m.put("ratio", ratio);
            if (!categoryRatios.isEmpty()) {
                m.put("categoryRatios", new TreeMap<>(categoryRatios));
            }
            if (expiryMonths != null) {
                m.put("expiryMonths", expiryMonths);
            }
            m.put("expiryAction", expiryAction);
            m.put("terminationAction", terminationAction);
            m.put("minutesPerDay", minutesPerDay);
            return m;
        }
    }

    public static final Set<String> TOIL_ACTIONS = Set.of("PAY", "FORFEIT");
    public static final Set<String> OT_CATEGORIES = Set.of("OT-WD", "OT-RD", "OT-PH", "OT-WD-N", "OT-RD-N", "OT-PH-N");

    // =============================================================================================== parsing

    /** Parses and validates the rules of {@code kind}; returns the canonical map. */
    public static Map<String, Object> canonical(String kind, Map<String, Object> raw) {
        return switch (kind) {
            case TOLERANCE -> tolerance(raw).toMap();
            case OT_DETECTION -> otDetection(raw).toMap();
            case TOIL -> toil(raw).toMap();
            default -> throw new InvalidRules("policyKind", "Unknown policy kind " + kind);
        };
    }

    public static Tolerance tolerance(Map<String, Object> raw) {
        Map<String, Object> m = raw == null ? Map.of() : raw;
        return new Tolerance(side("late", map(m.get("late"), "late")), side("early", map(m.get("early"), "early")));
    }

    private static Side side(String name, Map<String, Object> m) {
        int grace = intValue(m, "graceMin", name, 0, 0, 240);
        String mode = enumValue(m, "mode", name, "MINUTES", TOLERANCE_MODES);
        boolean deductGrace = boolValue(m, "deductGrace", true);
        Integer block = null;
        Integer halfDay = null;
        if ("BLOCK".equals(mode)) {
            block = intValue(m, "blockMin", name, null, 1, 480);
        }
        if ("HALF_DAY".equals(mode)) {
            halfDay = intValue(m, "halfDayAfterMin", name, null, 1, 480);
            if (halfDay < grace) {
                throw new InvalidRules(name + ".halfDayAfterMin", "halfDayAfterMin must be at least the grace");
            }
        }
        return new Side(grace, mode, deductGrace, block, halfDay);
    }

    public static OtDetection otDetection(Map<String, Object> raw) {
        Map<String, Object> m = raw == null ? Map.of() : raw;
        String mode = enumValue(m, "mode", "", "PRE_APPROVAL", DETECTION_MODES);
        int minBlock = intValue(m, "minBlockMin", "", 30, 0, 720);
        int rounding = intValue(m, "roundingMin", "", 15, 1, 240);
        Integer auto = null;
        if ("AUTO".equals(mode)) {
            auto = intValue(m, "autoApproveMaxMin", "", null, 1, 720);
        }
        Boolean paidAsApproved = m.get("paidAsApproved") == null ? null : boolValue(m, "paidAsApproved", false);
        return new OtDetection(mode, minBlock, rounding, auto, paidAsApproved);
    }

    public static Toil toil(Map<String, Object> raw) {
        Map<String, Object> m = raw == null ? Map.of() : raw;
        boolean allowed = boolValue(m, "allowed", true);
        BigDecimal ratio = decimal(m.get("ratio"), "ratio", BigDecimal.ONE);
        Map<String, BigDecimal> cats = new TreeMap<>();
        Object rawCats = m.get("categoryRatios");
        if (rawCats != null) {
            map(rawCats, "categoryRatios").forEach((k, v) -> {
                String c = k.toUpperCase(Locale.ROOT);
                if (!OT_CATEGORIES.contains(c)) {
                    throw new InvalidRules("categoryRatios", "Unknown overtime category " + k);
                }
                cats.put(c, decimal(v, "categoryRatios." + c, null));
            });
        }
        Integer expiry = m.get("expiryMonths") == null ? null : intValue(m, "expiryMonths", "", null, 1, 120);
        String expiryAction = enumValue(m, "expiryAction", "", "PAY", TOIL_ACTIONS);
        String terminationAction = enumValue(m, "terminationAction", "", "PAY", TOIL_ACTIONS);
        int perDay = intValue(m, "minutesPerDay", "", 480, 60, 720);
        return new Toil(allowed, ratio, Map.copyOf(cats), expiry, expiryAction, terminationAction, perDay);
    }

    // =============================================================================================== helpers

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object v, String field) {
        if (v == null) {
            return Map.of();
        }
        if (v instanceof Map<?, ?> m) {
            return (Map<String, Object>) m;
        }
        throw new InvalidRules(field, field + " must be an object");
    }

    private static String path(String prefix, String key) {
        return prefix.isEmpty() ? key : prefix + "." + key;
    }

    private static int intValue(Map<String, Object> m, String key, String prefix, Integer dflt, int min, int max) {
        Object v = m.get(key);
        if (v == null) {
            if (dflt == null) {
                throw new InvalidRules(path(prefix, key), path(prefix, key) + " is required");
            }
            return dflt;
        }
        int i;
        try {
            i = new BigDecimal(v.toString()).intValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new InvalidRules(path(prefix, key), path(prefix, key) + " must be a whole number");
        }
        if (i < min || i > max) {
            throw new InvalidRules(path(prefix, key), path(prefix, key) + " must be between " + min + " and " + max);
        }
        return i;
    }

    private static boolean boolValue(Map<String, Object> m, String key, boolean dflt) {
        Object v = m.get(key);
        if (v == null) {
            return dflt;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        throw new InvalidRules(key, key + " must be true or false");
    }

    private static String enumValue(Map<String, Object> m, String key, String prefix, String dflt, Set<String> allowed) {
        Object v = m.get(key);
        String s = v == null ? dflt : v.toString().strip().toUpperCase(Locale.ROOT);
        if (!allowed.contains(s)) {
            throw new InvalidRules(path(prefix, key), path(prefix, key) + " must be one of " + new java.util.TreeSet<>(allowed));
        }
        return s;
    }

    private static BigDecimal decimal(Object v, String field, BigDecimal dflt) {
        if (v == null) {
            if (dflt == null) {
                throw new InvalidRules(field, field + " is required");
            }
            return dflt;
        }
        BigDecimal d;
        try {
            d = new BigDecimal(v.toString());
        } catch (NumberFormatException e) {
            throw new InvalidRules(field, field + " must be a number");
        }
        if (d.signum() <= 0 || d.compareTo(BigDecimal.TEN) > 0) {
            throw new InvalidRules(field, field + " must be above 0 and at most 10");
        }
        BigDecimal r = d.stripTrailingZeros();
        return r.scale() < 0 ? r.setScale(0) : r;
    }
}
