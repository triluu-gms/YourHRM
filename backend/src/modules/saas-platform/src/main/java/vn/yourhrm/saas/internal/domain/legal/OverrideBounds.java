package vn.yourhrm.saas.internal.domain.legal;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * FLOOR / CAP check of an override against the statutory values its period overlaps (ADR-0010 §4): a FLOOR override
 * may not go below, a CAP override not above, any statutory value in effect during the override. The DB trigger
 * {@code saas.tg_legal_param_override_scope} already enforces the rule ≠ NONE and the scope; this needs the pack.
 */
public final class OverrideBounds {

    private OverrideBounds() {
    }

    /** A statutory value the override breaks. */
    public record Violation(String key, LocalDate statutoryFrom, BigDecimal statutory, BigDecimal override,
            OverrideRule rule) {
    }

    public static List<Violation> check(ParamDefinition def, ParamOverride o, List<DatedValue> statutory) {
        if (def.overrideRule() != OverrideRule.FLOOR && def.overrideRule() != OverrideRule.CAP) {
            return List.of();
        }
        BigDecimal ov = decimal(o.value());
        List<Violation> out = new ArrayList<>();
        for (DatedValue v : statutory) {
            BigDecimal st = decimal(v.value());
            if (ov == null || st == null || !v.overlaps(o.validFrom(), o.validTo())) {
                continue;
            }
            if (breaks(def.overrideRule(), ov, st)) {
                out.add(new Violation(def.key(), v.validFrom(), st, ov, def.overrideRule()));
            }
        }
        return out;
    }

    /** The value a lookup returns: the override, kept within the statutory bound when the pack has since moved. */
    public static Object clamp(OverrideRule rule, Object override, Object statutory) {
        BigDecimal ov = decimal(override);
        BigDecimal st = decimal(statutory);
        if (ov == null || st == null || !breaks(rule, ov, st)) {
            return override;
        }
        return statutory;
    }

    static boolean breaks(OverrideRule rule, BigDecimal override, BigDecimal statutory) {
        return switch (rule) {
            case FLOOR -> override.compareTo(statutory) < 0;
            case CAP -> override.compareTo(statutory) > 0;
            default -> false;
        };
    }

    static BigDecimal decimal(Object v) {
        if (v instanceof BigDecimal d) {
            return d;
        }
        if (v instanceof Number n) {
            return new BigDecimal(n.toString());
        }
        return null;
    }
}
