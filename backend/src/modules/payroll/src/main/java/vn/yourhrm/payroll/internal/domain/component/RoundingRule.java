package vn.yourhrm.payroll.internal.domain.component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

/**
 * Per-component rounding (BR-PAY-012, DESIGN §4.6): a mode and a unit. Allowed values follow DDL
 * {@code component_version_rounding_ck}; for VND only the units 1, 10, 100 and 1000 are accepted (0.01 / 0.0001 are
 * for foreign-currency contracts, BR-PAY-013, Phase 2).
 */
public record RoundingRule(String mode, BigDecimal unit) {

    /** DDL mode code to the Java rounding mode ({@code DOWN} / {@code UP} are towards / away from zero). */
    static final Map<String, RoundingMode> MODES = Map.of("HALF_UP", RoundingMode.HALF_UP, "DOWN", RoundingMode.DOWN,
            "UP", RoundingMode.UP, "HALF_EVEN", RoundingMode.HALF_EVEN);

    public static final List<BigDecimal> VND_UNITS = List.of(new BigDecimal("1"), new BigDecimal("10"),
            new BigDecimal("100"), new BigDecimal("1000"));

    public static final RoundingRule DEFAULT = new RoundingRule("HALF_UP", BigDecimal.ONE);

    public RoundingRule {
        if (!MODES.containsKey(mode)) {
            throw Inputs.invalid("invalid-rounding", "The rounding mode is one of HALF_UP, DOWN, UP, HALF_EVEN");
        }
        BigDecimal given = unit;
        unit = VND_UNITS.stream().filter(u -> given != null && u.compareTo(given) == 0).findFirst()
                .orElseThrow(() -> Inputs.invalid("invalid-rounding", "The rounding unit is 1, 10, 100 or 1000 VND"));
    }

    /** Mode and unit from request values; {@code null} takes the default (HALF_UP to 1). */
    public static RoundingRule of(String rawMode, BigDecimal unit) {
        String m = Inputs.upperOrNull(rawMode);
        return new RoundingRule(m == null ? DEFAULT.mode() : m, unit == null ? DEFAULT.unit() : unit);
    }

    /** Rounds {@code amount} to a multiple of the unit with the mode. */
    public BigDecimal apply(BigDecimal amount) {
        return amount.divide(unit, 0, MODES.get(mode)).multiply(unit);
    }
}
