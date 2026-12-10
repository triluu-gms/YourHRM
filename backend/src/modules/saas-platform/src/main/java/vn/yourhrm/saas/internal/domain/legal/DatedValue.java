package vn.yourhrm.saas.internal.domain.legal;

import java.time.LocalDate;
import java.util.UUID;

/**
 * One effective-dated value of a key inside a pack ({@code saas.legal_param_value}), decoded: a {@code BigDecimal}
 * ({@code value_num}), a {@code String} ({@code value_text}, or a {@code Boolean} for BOOL keys) or a JSON value
 * (Map, List, BigDecimal, String, Boolean) from {@code value_json}.
 *
 * @param validTo exclusive; {@code null} = open-ended
 */
public record DatedValue(UUID id, LocalDate validFrom, LocalDate validTo, Object value, String legalRef) {

    public boolean covers(LocalDate date) {
        return !date.isBefore(validFrom) && (validTo == null || date.isBefore(validTo));
    }

    /** True when the value's period and [{@code from}, {@code to}) overlap ({@code to} null = open-ended). */
    public boolean overlaps(LocalDate from, LocalDate to) {
        return (to == null || validFrom.isBefore(to)) && (validTo == null || from.isBefore(validTo));
    }
}
