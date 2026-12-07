package vn.yourhrm.payroll.internal.domain.pit;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The main-form indicators of the 05/QTT-TNCN return (BR-PAY-057, US-PAY-081; TT 80/2021 form 05/QTT-TNCN,
 * {@code [verify-legal]}: the indicator list and its numbering are YourHRM's reading of the form and need the tax
 * consultant's confirmation) from the annex lines of the finalisation, and its reconciliation with the year's 05/KK-TNCN
 * returns. Indicator names are semantic; the form codes ({@code ct21} ..) are mapped by the caller from the legal pack.
 * <ul>
 * <li>HEADCOUNT_TOTAL: individuals paid taxable income (annexes 05-1 and 05-2); HEADCOUNT_RESIDENT_CONTRACT: of them,
 * residents with a labour contract (05-1);</li>
 * <li>WITHHELD_*: individuals with tax withheld, by residency; AUTHORISED: individuals who authorised the employer;</li>
 * <li>TAXABLE_*: taxable income paid; TAXABLE_WITHHELD_*: of the individuals with tax withheld;</li>
 * <li>PIT_*: tax withheld; PIT_AUTHORISED_DUE / _PAYABLE / _REFUND: the annual tax of the authorised individuals and
 * the extra tax to pay / the tax over-withheld after the finalisation.</li>
 * </ul>
 * An individual counts once: the lines of one individual and class are added up first.
 */
public final class Pit05Qtt {

    public static final List<String> COUNTS = List.of("HEADCOUNT_TOTAL", "HEADCOUNT_RESIDENT_CONTRACT",
            "WITHHELD_TOTAL", "WITHHELD_RESIDENT", "WITHHELD_NON_RESIDENT", "AUTHORISED");
    public static final List<String> ORDER = List.of("HEADCOUNT_TOTAL", "HEADCOUNT_RESIDENT_CONTRACT",
            "WITHHELD_TOTAL", "WITHHELD_RESIDENT", "WITHHELD_NON_RESIDENT", "AUTHORISED", "TAXABLE_TOTAL",
            "TAXABLE_RESIDENT", "TAXABLE_RESIDENT_CONTRACT", "TAXABLE_NON_RESIDENT", "TAXABLE_WITHHELD_TOTAL",
            "TAXABLE_WITHHELD_RESIDENT", "TAXABLE_WITHHELD_NON_RESIDENT", "PIT_TOTAL", "PIT_RESIDENT",
            "PIT_RESIDENT_CONTRACT", "PIT_NON_RESIDENT", "PIT_AUTHORISED_DUE", "PIT_AUTHORISED_PAYABLE",
            "PIT_AUTHORISED_REFUND");
    /** Default form codes ({@code [verify-legal]}). */
    public static final Map<String, String> DEFAULT_CODES;

    static {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < ORDER.size(); i++) {
            m.put(ORDER.get(i), "ct" + (21 + i));
        }
        DEFAULT_CODES = Map.copyOf(m);
    }

    /**
     * One annex line.
     *
     * @param individualKey the individual (person id of an employee, payee id of a casual payee)
     * @param contract      true for annex 05-1 (resident with a labour contract, progressive)
     * @param due           annual tax due (authorised lines only)
     */
    public record Entry(String individualKey, boolean nonResident, boolean contract, boolean authorised,
            BigDecimal taxable, BigDecimal withheld, BigDecimal due, BigDecimal payable, BigDecimal refund) {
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

    /** One 05/KK-TNCN return of the year (the latest non-cancelled one of its period). */
    public record KkReturn(LocalDate periodStart, int months, String status, BigDecimal taxable, BigDecimal pit) {
    }

    /**
     * The 05/QTT totals against the 05/KK returns: {@code taxableDifference} = QTT - KK (same for PIT);
     * {@code monthsWithoutReturn}: months of the year no return covers (e.g. before go-live).
     */
    public record Reconciliation(BigDecimal qttTaxable, BigDecimal kkTaxable, BigDecimal taxableDifference,
            BigDecimal qttPit, BigDecimal kkPit, BigDecimal pitDifference, List<LocalDate> monthsWithoutReturn,
            boolean matches) {
    }

    private Pit05Qtt() {
    }

    public static Indicators compute(List<Entry> entries) {
        record Key(String who, boolean nonResident, boolean contract) {
        }
        Map<Key, BigDecimal[]> by = new LinkedHashMap<>();
        Set<String> authorised = new HashSet<>();
        Map<String, BigDecimal> v = new HashMap<>();
        ORDER.forEach(n -> v.put(n, BigDecimal.ZERO));
        for (Entry e : entries) {
            BigDecimal[] sum = by.computeIfAbsent(new Key(e.individualKey(), e.nonResident(), e.contract()),
                    k -> new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO});
            sum[0] = sum[0].add(nz(e.taxable()));
            sum[1] = sum[1].add(nz(e.withheld()));
            if (e.authorised()) {
                authorised.add(e.individualKey());
                add(v, "PIT_AUTHORISED_DUE", nz(e.due()));
                add(v, "PIT_AUTHORISED_PAYABLE", nz(e.payable()));
                add(v, "PIT_AUTHORISED_REFUND", nz(e.refund()));
            }
        }
        Set<String> paid = new HashSet<>();
        Set<String> contract = new HashSet<>();
        Map<String, Set<String>> withheld = Map.of("RESIDENT", new HashSet<>(), "NON_RESIDENT", new HashSet<>());
        for (Map.Entry<Key, BigDecimal[]> e : by.entrySet()) {
            String cls = e.getKey().nonResident() ? "NON_RESIDENT" : "RESIDENT";
            BigDecimal taxable = e.getValue()[0];
            BigDecimal pit = e.getValue()[1];
            if (taxable.signum() > 0) {
                paid.add(e.getKey().who());
                if (e.getKey().contract() && !e.getKey().nonResident()) {
                    contract.add(e.getKey().who());
                }
            }
            add(v, "TAXABLE_" + cls, taxable);
            add(v, "PIT_" + cls, pit);
            if (e.getKey().contract() && !e.getKey().nonResident()) {
                add(v, "TAXABLE_RESIDENT_CONTRACT", taxable);
                add(v, "PIT_RESIDENT_CONTRACT", pit);
            }
            if (pit.signum() > 0) {
                withheld.get(cls).add(e.getKey().who());
                add(v, "TAXABLE_WITHHELD_" + cls, taxable);
            }
        }
        v.put("HEADCOUNT_TOTAL", BigDecimal.valueOf(paid.size()));
        v.put("HEADCOUNT_RESIDENT_CONTRACT", BigDecimal.valueOf(contract.size()));
        v.put("WITHHELD_RESIDENT", BigDecimal.valueOf(withheld.get("RESIDENT").size()));
        v.put("WITHHELD_NON_RESIDENT", BigDecimal.valueOf(withheld.get("NON_RESIDENT").size()));
        Set<String> anyWithheld = new HashSet<>(withheld.get("RESIDENT"));
        anyWithheld.addAll(withheld.get("NON_RESIDENT"));
        v.put("WITHHELD_TOTAL", BigDecimal.valueOf(anyWithheld.size()));
        v.put("AUTHORISED", BigDecimal.valueOf(authorised.size()));
        for (String g : List.of("TAXABLE", "TAXABLE_WITHHELD", "PIT")) {
            v.put(g + "_TOTAL", v.get(g + "_RESIDENT").add(v.get(g + "_NON_RESIDENT")));
        }
        Map<String, BigDecimal> ordered = new LinkedHashMap<>();
        ORDER.forEach(n -> ordered.put(n, v.get(n)));
        return new Indicators(ordered);
    }

    /** Compares the finalisation's taxable income and tax withheld with the sum of the year's 05/KK returns. */
    public static Reconciliation reconcile(int taxYear, Indicators qtt, List<KkReturn> returns) {
        BigDecimal kkTaxable = BigDecimal.ZERO;
        BigDecimal kkPit = BigDecimal.ZERO;
        Set<LocalDate> covered = new HashSet<>();
        for (KkReturn r : returns) {
            kkTaxable = kkTaxable.add(nz(r.taxable()));
            kkPit = kkPit.add(nz(r.pit()));
            for (int i = 0; i < r.months(); i++) {
                covered.add(r.periodStart().withDayOfMonth(1).plusMonths(i));
            }
        }
        List<LocalDate> missing = new ArrayList<>();
        for (int m = 1; m <= 12; m++) {
            LocalDate d = LocalDate.of(taxYear, m, 1);
            if (!covered.contains(d)) {
                missing.add(d);
            }
        }
        BigDecimal qttTaxable = qtt.get("TAXABLE_TOTAL");
        BigDecimal qttPit = qtt.get("PIT_TOTAL");
        BigDecimal dt = qttTaxable.subtract(kkTaxable);
        BigDecimal dp = qttPit.subtract(kkPit);
        return new Reconciliation(qttTaxable, kkTaxable, dt, qttPit, kkPit, dp, missing,
                dt.signum() == 0 && dp.signum() == 0 && missing.isEmpty());
    }

    private static void add(Map<String, BigDecimal> v, String k, BigDecimal x) {
        v.merge(k, x, BigDecimal::add);
    }

    private static BigDecimal nz(BigDecimal x) {
        return x == null ? BigDecimal.ZERO : x;
    }
}
