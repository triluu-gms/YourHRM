package vn.yourhrm.payroll.internal.domain.lookup;

import java.util.List;
import vn.yourhrm.shared.expression.YflType;

/**
 * The definition of a lookup table (US-PAY-004): its code, names, kind and types. A KEYED table has 1-3 typed keys
 * (TEXT, INTEGER, DECIMAL) and a value type (DECIMAL, INTEGER, TEXT, BOOLEAN) and is read with {@code LOOKUP}; a BANDS
 * table has no keys, DECIMAL bands and is read with {@code BRACKET}.
 */
public record LookupTableDef(String code, String nameVi, String nameEn, Kind kind, List<YflType> keyTypes,
        YflType valueType) {

    public enum Kind {
        KEYED, BANDS
    }

    public LookupTableDef {
        keyTypes = List.copyOf(keyTypes);
    }

    /** The reference kind a formula uses for this table ({@code TABLE} for LOOKUP, {@code BANDS} for BRACKET). */
    public String referenceKind() {
        return kind == Kind.KEYED ? "TABLE" : "BANDS";
    }
}
