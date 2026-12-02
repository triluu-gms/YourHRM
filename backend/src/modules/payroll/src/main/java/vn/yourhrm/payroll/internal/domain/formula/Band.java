package vn.yourhrm.payroll.internal.domain.formula;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;

/**
 * One band of a band table ({@code BRACKET}, US-PAY-003): {@code [from, to)}, {@code to} null = open-ended, with a
 * rate and an optional fixed amount.
 */
public record Band(BigDecimal from, BigDecimal to, BigDecimal rate, BigDecimal fixed) {

    public Band {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(rate, "rate");
        fixed = fixed == null ? BigDecimal.ZERO : fixed;
        if (to != null && to.compareTo(from) <= 0) {
            throw new IllegalArgumentException("band to must be above from: " + from + ".." + to);
        }
    }

    public boolean contains(BigDecimal x) {
        return x.compareTo(from) >= 0 && (to == null || x.compareTo(to) < 0);
    }

    /**
     * Problems of a band list as a table must publish it: ordered, contiguous (each {@code from} equals the previous
     * {@code to}), only the last open-ended. Empty when valid.
     */
    public static List<String> problems(List<Band> bands) {
        if (bands.isEmpty()) {
            return List.of("NO_BANDS");
        }
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        for (int i = 0; i < bands.size(); i++) {
            Band b = bands.get(i);
            boolean last = i == bands.size() - 1;
            if (b.to() == null && !last) {
                out.add("OPEN_BAND_NOT_LAST:" + i);
            }
            if (i > 0) {
                Band prev = bands.get(i - 1);
                if (prev.to() == null || prev.to().compareTo(b.from()) != 0) {
                    out.add((prev.to() != null && prev.to().compareTo(b.from()) > 0 ? "OVERLAP:" : "GAP:") + i);
                }
            }
        }
        return out;
    }
}
