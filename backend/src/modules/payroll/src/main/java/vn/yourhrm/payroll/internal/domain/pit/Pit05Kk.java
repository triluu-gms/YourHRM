package vn.yourhrm.payroll.internal.domain.pit;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The indicators of the 05/KK-TNCN return (BR-PAY-056, US-PAY-078; TT 80/2021 form 05/KK-TNCN, {@code [verify-legal]})
 * of one legal entity and period, from the period's withholding entries: employees' PIT of frozen runs and casual
 * payments (10% residents, 20% non-residents). Indicator names are semantic; the form codes ({@code ct21} ..) are
 * mapped by the caller from the legal pack.
 * <ul>
 * <li>HEADCOUNT_TOTAL [21]: individuals paid taxable income; HEADCOUNT_RESIDENT_CONTRACT [22]: of them, residents
 * with a labour contract (progressive tax);</li>
 * <li>WITHHELD_* [23]..[25]: individuals with tax withheld in the period, by residency;</li>
 * <li>TAXABLE_* [26]..[28]: taxable income paid, by residency; TAXABLE_INSURANCE [29]: from insurance premiums (none
 * in Phase 1);</li>
 * <li>TAXABLE_WITHHELD_* [30]..[32]: taxable income of the individuals with tax withheld;</li>
 * <li>PIT_* [33]..[35]: tax withheld, by residency; PIT_INSURANCE [36]: on insurance premiums (none).</li>
 * </ul>
 * An individual counts once per residency class: the period's entries of one payee and class are added up first.
 */
public final class Pit05Kk {

    public static final List<String> COUNTS = List.of("HEADCOUNT_TOTAL", "HEADCOUNT_RESIDENT_CONTRACT",
            "WITHHELD_TOTAL", "WITHHELD_RESIDENT", "WITHHELD_NON_RESIDENT");
    public static final List<String> ORDER = List.of("HEADCOUNT_TOTAL", "HEADCOUNT_RESIDENT_CONTRACT",
            "WITHHELD_TOTAL", "WITHHELD_RESIDENT", "WITHHELD_NON_RESIDENT", "TAXABLE_TOTAL", "TAXABLE_RESIDENT",
            "TAXABLE_NON_RESIDENT", "TAXABLE_INSURANCE", "TAXABLE_WITHHELD_TOTAL", "TAXABLE_WITHHELD_RESIDENT",
            "TAXABLE_WITHHELD_NON_RESIDENT", "PIT_TOTAL", "PIT_RESIDENT", "PIT_NON_RESIDENT", "PIT_INSURANCE");
    /** Default form codes of TT 80/2021 ({@code [verify-legal]}). */
    public static final Map<String, String> DEFAULT_CODES;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < ORDER.size(); i++) {
            m.put(ORDER.get(i), "ct" + (21 + i));
        }
        DEFAULT_CODES = Map.copyOf(m);
    }

    /**
     * One withholding entry.
     *
     * @param payeeKey   the individual (person id of an employee, payee id of a casual payee)
     * @param contract   true for an employee's pay under a labour contract taxed progressively
     */
    public record Entry(String payeeKey, boolean nonResident, boolean contract, BigDecimal taxable, BigDecimal pit) {
    }

    /** Indicator values: a count ({@link #COUNTS}) or an amount, in {@link #ORDER}. */
    public record Indicators(Map<String, BigDecimal> values) {

        public BigDecimal get(String name) {
            return values.get(name);
        }

        public boolean isCount(String name) {
            return COUNTS.contains(name);
        }
    }

    private Pit05Kk() {
    }

    public static Indicators compute(List<Entry> entries) {
        record Key(String payee, boolean nonResident) {
        }
        Map<Key, BigDecimal[]> byPayee = new LinkedHashMap<>();
        Set<String> paid = new HashSet<>();
        Set<String> contract = new HashSet<>();
        for (Entry e : entries) {
            BigDecimal[] sum = byPayee.computeIfAbsent(new Key(e.payeeKey(), e.nonResident()),
                    k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
            sum[0] = sum[0].add(nz(e.taxable()));
            sum[1] = sum[1].add(nz(e.pit()));
            if (e.contract() && !e.nonResident()) {
                contract.add(e.payeeKey());
            }
        }
        Map<String, BigDecimal> v = new HashMap<>();
        ORDER.forEach(n -> v.put(n, BigDecimal.ZERO));
        for (Map.Entry<Key, BigDecimal[]> e : byPayee.entrySet()) {
            String cls = e.getKey().nonResident() ? "NON_RESIDENT" : "RESIDENT";
            BigDecimal taxable = e.getValue()[0];
            BigDecimal pit = e.getValue()[1];
            if (taxable.signum() > 0) {
                paid.add(e.getKey().payee());
            }
            add(v, "TAXABLE_" + cls, taxable);
            add(v, "PIT_" + cls, pit);
            if (pit.signum() > 0) {
                add(v, "WITHHELD_" + cls, BigDecimal.ONE);
                add(v, "TAXABLE_WITHHELD_" + cls, taxable);
            }
        }
        v.put("HEADCOUNT_TOTAL", BigDecimal.valueOf(paid.size()));
        contract.retainAll(paid);
        v.put("HEADCOUNT_RESIDENT_CONTRACT", BigDecimal.valueOf(contract.size()));
        for (String g : List.of("WITHHELD", "TAXABLE", "TAXABLE_WITHHELD", "PIT")) {
            v.put(g + "_TOTAL", v.get(g + "_RESIDENT").add(v.get(g + "_NON_RESIDENT")));
        }
        Map<String, BigDecimal> ordered = new LinkedHashMap<>();
        ORDER.forEach(n -> ordered.put(n, v.get(n)));
        return new Indicators(ordered);
    }

    private static void add(Map<String, BigDecimal> v, String k, BigDecimal x) {
        v.merge(k, x, BigDecimal::add);
    }

    private static BigDecimal nz(BigDecimal x) {
        return x == null ? BigDecimal.ZERO : x;
    }
}
