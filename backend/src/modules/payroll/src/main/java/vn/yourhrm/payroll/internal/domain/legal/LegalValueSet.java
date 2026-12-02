package vn.yourhrm.payroll.internal.domain.legal;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;

/**
 * The legal values a payroll configuration resolved for one legal entity and period (BR-PAY-010, US-PAY-024), as
 * stored in the {@code legal} section of {@code pay.run_config_snapshot.payload} with the pack stamps on the row. Pure:
 * the values are read from the Legal Parameter Service by the caller.
 *
 * <p>Each key is read as of the first and the last day of the period. When they differ the change happened inside the
 * period (BR-PAY-024: the calculation splits the period into segments); both values are kept and the key is listed
 * in {@code midPeriodChanges}. Every value must come from the same published pack (overrides excepted, which carry the
 * pack they override); a key the pack does not define is missing and the snapshot is refused (fail closed: there is
 * never a fallback constant).
 */
public final class LegalValueSet {

    public static final String FORMAT = "pay.legal-values/1";

    /**
     * One key as read.
     *
     * @param atStart value on the first day of the period (null when not defined that day)
     * @param atEnd   value on the last day of the period (null when not defined that day)
     */
    public record Read(String key, Resolved atStart, Resolved atEnd) {
    }

    /** One LPS value: a JSON-compatible value, its pack and whether a tenant override supplied it. */
    public record Resolved(Object value, UUID packId, long packVersion, boolean overridden) {
    }

    /** The resolved set: pack stamps, payload and what is missing or changes inside the period. */
    public record Built(UUID packId, long packVersion, Map<String, Object> payload, List<String> missing,
            List<String> midPeriodChanges, List<String> overridden) {

        public boolean complete() {
            return missing.isEmpty() && packId != null;
        }
    }

    private LegalValueSet() {
    }

    /**
     * @param from first day of the period
     * @param to   last day of the period (inclusive)
     */
    public static Built build(UUID legalEntityId, LocalDate from, LocalDate to, List<Read> reads) {
        SortedSet<String> missing = new TreeSet<>();
        SortedSet<String> changes = new TreeSet<>();
        SortedSet<String> overridden = new TreeSet<>();
        Map<String, Object> values = new TreeMap<>();
        UUID packId = null;
        long packVersion = 0;
        for (Read r : reads.stream().sorted(java.util.Comparator.comparing(Read::key)).toList()) {
            if (r.atStart() == null || r.atEnd() == null) {
                missing.add(r.key());
                continue;
            }
            for (Resolved v : List.of(r.atStart(), r.atEnd())) {
                if (v.overridden()) {
                    overridden.add(r.key());
                    continue;
                }
                if (packId == null) {
                    packId = v.packId();
                    packVersion = v.packVersion();
                } else if (!packId.equals(v.packId()) || packVersion != v.packVersion()) {
                    throw new IllegalStateException("Legal values of one snapshot come from two packs: " + packId
                            + " v" + packVersion + " and " + v.packId() + " v" + v.packVersion() + " (" + r.key()
                            + ")");
                }
            }
            Object start = CanonicalJson.normalise(decimals(r.atStart().value()));
            Object end = CanonicalJson.normalise(decimals(r.atEnd().value()));
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("value", end);
            entry.put("overridden", r.atEnd().overridden());
            if (!Objects.equals(CanonicalJson.write(start), CanonicalJson.write(end))) {
                entry.put("valueAtStart", start);
                entry.put("overriddenAtStart", r.atStart().overridden());
                changes.add(r.key());
            }
            values.put(r.key(), entry);
        }
        if (packId == null) {
            // every value overridden: the pack is the one the overrides were made against
            for (Read r : reads) {
                if (r.atEnd() != null) {
                    packId = r.atEnd().packId();
                    packVersion = r.atEnd().packVersion();
                    break;
                }
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("format", FORMAT);
        payload.put("legalEntityId", legalEntityId.toString());
        payload.put("from", from.toString());
        payload.put("to", to.toString());
        payload.put("packId", packId == null ? null : packId.toString());
        payload.put("packVersion", packVersion);
        payload.put("values", values);
        payload.put("midPeriodChanges", new ArrayList<>(changes));
        return new Built(packId, packVersion, payload, List.copyOf(missing), List.copyOf(changes),
                List.copyOf(overridden));
    }

    /**
     * Every number as a {@link java.math.BigDecimal}, so 730000 (Integer), 730000L and 730000.00 hash the same: the
     * LPS returns JSON numbers in whatever Java type its parser chose.
     */
    static Object decimals(Object v) {
        if (v instanceof java.math.BigDecimal) {
            return v;
        }
        if (v instanceof Integer || v instanceof Long || v instanceof Short || v instanceof Byte
                || v instanceof java.math.BigInteger) {
            return new java.math.BigDecimal(v.toString());
        }
        if (v instanceof Map<?, ?> m) {
            Map<Object, Object> out = new LinkedHashMap<>();
            m.forEach((k, x) -> out.put(k, decimals(x)));
            return out;
        }
        if (v instanceof List<?> l) {
            return l.stream().map(LegalValueSet::decimals).toList();
        }
        if (v instanceof Number n) {
            // a JSON parser without BigDecimal floats: take the shortest decimal text ("0.08"), never compute with it
            return new java.math.BigDecimal(n.toString());
        }
        return v;
    }
}
