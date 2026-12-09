package vn.yourhrm.saas.internal.domain.legal;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;

/**
 * What a new pack changes against the pack it supersedes, by effective value: a key is changed when, on some date,
 * the two packs answer differently (a value added, changed or removed, MAP rows included), and the effective date is
 * the earliest such date. Re-cutting a period without changing the value (closing an open-ended value and adding the
 * same value from the cut) is no change; legal references and notes are not changes for consumers.
 */
public record PackContentDiff(List<String> changedKeys, LocalDate effectiveDate) {

    /** One value of a pack as compared here ({@code validTo} exclusive, null = open-ended). */
    public record Entry(String key, LocalDate validFrom, LocalDate validTo, Object value, Map<String, Object> rows) {

        boolean covers(LocalDate d) {
            return !d.isBefore(validFrom) && (validTo == null || d.isBefore(validTo));
        }
    }

    public static PackContentDiff of(List<Entry> before, List<Entry> after) {
        Map<String, List<Entry>> old = byKey(before);
        Map<String, List<Entry>> now = byKey(after);
        TreeSet<String> all = new TreeSet<>(old.keySet());
        all.addAll(now.keySet());
        List<String> keys = new ArrayList<>();
        LocalDate earliest = null;
        for (String key : all) {
            List<Entry> a = old.getOrDefault(key, List.of());
            List<Entry> b = now.getOrDefault(key, List.of());
            TreeSet<LocalDate> cuts = new TreeSet<>();
            for (List<Entry> side : List.of(a, b)) {
                for (Entry e : side) {
                    cuts.add(e.validFrom());
                    if (e.validTo() != null) {
                        cuts.add(e.validTo());
                    }
                }
            }
            // the answer is constant between two cuts, so comparing on every cut finds the first difference
            for (LocalDate d : cuts) {
                if (!Objects.equals(answer(a, d), answer(b, d))) {
                    keys.add(key);
                    earliest = earliest == null || d.isBefore(earliest) ? d : earliest;
                    break;
                }
            }
        }
        return new PackContentDiff(List.copyOf(keys), earliest);
    }

    private static Optional<List<Object>> answer(List<Entry> entries, LocalDate d) {
        return entries.stream().filter(e -> e.covers(d)).findFirst()
                .map(e -> List.of(comparable(e.value()), e.rows()));
    }

    private static Map<String, List<Entry>> byKey(List<Entry> entries) {
        Map<String, List<Entry>> m = new HashMap<>();
        entries.forEach(e -> m.computeIfAbsent(e.key(), k -> new ArrayList<>()).add(e));
        return m;
    }

    private static Object comparable(Object v) {
        return v instanceof BigDecimal d ? d.stripTrailingZeros() : v;
    }
}
