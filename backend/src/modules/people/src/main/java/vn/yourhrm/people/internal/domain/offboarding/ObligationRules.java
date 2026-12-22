package vn.yourhrm.people.internal.domain.offboarding;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * Pure rules of post-separation obligations (BR-PPL-076). The due days are the legal parameter {@link #LEGAL_KEY}:
 * a map {@code code -> {"days": n, "basis": "CALENDAR"|"WORKING"}}; example values of the BRD/Labour Code art. 48
 * are 14 working days, extendable to 30 [verify-legal]. A code without a rule has no due date.
 */
public final class ObligationRules {

    public static final String LEGAL_KEY = "hr.post_separation.obligation_days";

    public static final String SI_BOOK_RETURN = "SI_BOOK_RETURN";
    public static final String ORIGINAL_DOCS_RETURN = "ORIGINAL_DOCS_RETURN";
    public static final String WORK_CONFIRMATION = "WORK_CONFIRMATION";
    public static final String PIT_WITHHOLDING_CERT = "PIT_WITHHOLDING_CERT";

    /** Opened for every scheduled separation, in display order. */
    public static final List<String> STANDARD = List.of(SI_BOOK_RETURN, ORIGINAL_DOCS_RETURN, WORK_CONFIRMATION,
            PIT_WITHHOLDING_CERT);

    private ObligationRules() {
    }

    public record DueRule(int days, boolean workingDays) {
    }

    /** TERMINATION: due from the termination date; REQUEST: due from the former employee's request. */
    public static String anchorOf(String code) {
        return WORK_CONFIRMATION.equals(code) || PIT_WITHHOLDING_CERT.equals(code) ? "REQUEST" : "TERMINATION";
    }

    @SuppressWarnings("unchecked")
    public static Map<String, DueRule> parse(Map<String, Object> raw) {
        Map<String, DueRule> out = new HashMap<>();
        if (raw == null) {
            return out;
        }
        for (var e : raw.entrySet()) {
            if (!(e.getValue() instanceof Map<?, ?> m)) {
                continue;
            }
            Object days = ((Map<String, Object>) m).get("days");
            if (days == null) {
                continue;
            }
            int d = days instanceof Number n ? n.intValue() : Integer.parseInt(days.toString().strip());
            if (d < 0) {
                continue;
            }
            Object basis = ((Map<String, Object>) m).get("basis");
            boolean working = basis != null && "WORKING".equals(basis.toString().toUpperCase(Locale.ROOT));
            out.put(e.getKey().toUpperCase(Locale.ROOT), new DueRule(d, working));
        }
        return out;
    }

    /** The due date, or null without a rule. {@code workingDaysAfter(from, n)} counts working days. */
    public static LocalDate due(LocalDate from, DueRule rule, BiFunction<LocalDate, Integer, LocalDate> workingDaysAfter) {
        if (from == null || rule == null) {
            return null;
        }
        return rule.workingDays() ? workingDaysAfter.apply(from, rule.days()) : from.plusDays(rule.days());
    }
}
