package vn.yourhrm.payroll.internal.domain.lookup;

import java.util.List;
import vn.yourhrm.payroll.internal.domain.formula.Band;

/**
 * One validated row of a lookup table version: canonical keys and a typed value ({@code BigDecimal}, {@code String} or
 * {@code Boolean}) for a KEYED table, or a {@link Band} for a BANDS table.
 */
public record LookupRow(int rowNo, List<String> keys, Object value, Band band) {

    public LookupRow {
        keys = keys == null ? List.of() : List.copyOf(keys);
    }

    /** The keys joined with "|", the in-memory index key of a KEYED row. */
    public String joinedKeys() {
        return String.join("|", keys);
    }
}
