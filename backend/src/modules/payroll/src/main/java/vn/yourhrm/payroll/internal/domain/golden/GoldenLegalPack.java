package vn.yourhrm.payroll.internal.domain.golden;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.LegalSource;

/**
 * A named set of legal parameter values the golden scenarios were hand-computed with (US-PAY-115). The values are the
 * examples of the BRD (04 §5) and of the kernel test fixtures, every one {@code [verify-legal]}: they are not the law,
 * they are what the expected amounts assume. A value applies from the start; {@code changes} replace values from a
 * date on (a mid-period legal change, BR-PAY-024).
 *
 * @param name    the pack name scenarios refer to ({@code legalPack})
 * @param origin  where the values come from (BRD section, fixture)
 * @param values  key → value in force from the start (numbers exact)
 * @param changes dated replacements, oldest first
 */
public record GoldenLegalPack(String name, String origin, Map<String, Object> values, List<Change> changes) {

    /** Values that replace earlier ones from {@code from} (inclusive). */
    public record Change(LocalDate from, Map<String, Object> values) {
    }

    public GoldenLegalPack {
        values = Map.copyOf(values);
        changes = changes.stream().sorted(Comparator.comparing(Change::from)).toList();
    }

    /** The value of {@code key} on {@code asOf}. */
    public Optional<Object> value(String key, LocalDate asOf) {
        Object v = values.get(key);
        for (Change c : changes) {
            if (!c.from().isAfter(asOf) && c.values().containsKey(key)) {
                v = c.values().get(key);
            }
        }
        return Optional.ofNullable(v);
    }

    /** The pack as the kernel reads it. */
    public LegalSource source() {
        return this::value;
    }

    /** The same pack with scenario-specific values on top (from the start). */
    public GoldenLegalPack with(Map<String, Object> overrides) {
        if (overrides.isEmpty()) {
            return this;
        }
        Map<String, Object> v = new LinkedHashMap<>(values);
        List<Change> ch = new ArrayList<>();
        for (Change c : changes) {
            Map<String, Object> cv = new LinkedHashMap<>(c.values());
            overrides.keySet().forEach(cv::remove);
            ch.add(new Change(c.from(), cv));
        }
        v.putAll(overrides);
        return new GoldenLegalPack(name + "+overrides", origin, v, ch);
    }

    /** Reads a pack file: {@code name}, {@code source}, {@code values}, {@code changes: [{from, values}]}. */
    static GoldenLegalPack parse(Map<String, Object> doc) {
        String name = GoldenData.str(doc.get("name"));
        if (name == null) {
            throw new GoldenFormatException("a legal pack has no name");
        }
        List<Change> changes = new ArrayList<>();
        for (Object o : GoldenData.list(doc, "changes")) {
            Map<String, Object> c = GoldenData.map(o);
            changes.add(new Change(GoldenData.date(c, "from"), exactValues(GoldenData.map(c, "values"))));
        }
        return new GoldenLegalPack(name, GoldenData.str(doc.get("source")),
                exactValues(GoldenData.map(doc, "values")), changes);
    }

    static Map<String, Object> exactValues(Map<String, Object> raw) {
        Map<String, Object> out = new LinkedHashMap<>();
        raw.forEach((k, v) -> out.put(k, GoldenData.exact(v)));
        return out;
    }
}
