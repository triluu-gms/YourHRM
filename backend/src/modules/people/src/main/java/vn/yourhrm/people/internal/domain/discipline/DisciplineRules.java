package vn.yourhrm.people.internal.domain.discipline;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Labour discipline rules (BR-PPL-080..084, Labour Code art. 122-128 [verify-legal]). Every number is a legal
 * parameter; the values in the javadoc are the BRD examples only.
 * <ul>
 *   <li>sanctions are REPRIMAND, EXTEND_RAISE (at most {@code max_extend_raise_months}, 6), DEMOTION, DISMISSAL; a fine
 *       or a pay cut instead of a sanction is forbidden (art. 127): such codes are refused with {@code fine-prohibited};
 *   </li>
 *   <li>limitation (art. 123): {@code months.GENERAL} (6) or {@code months.FINANCE_ASSET_SECRET} (12) after the
 *       violation; when the deadline falls in a period in which discipline is forbidden (art. 122(4)) it may be
 *       extended by at most {@code extension_days} (60) after that period;</li>
 *   <li>expungement (art. 126): REPRIMAND after {@code expunge_months.REPRIMAND} (3), EXTEND_RAISE after
 *       {@code expunge_months.EXTEND_RAISE} (6), DEMOTION after {@code expunge_months.DEMOTION} (36) from the
 *       sanction start without a new violation; never for DISMISSAL; EXTEND_RAISE may be expunged early after half of
 *       its period (art. 126(2));</li>
 *   <li>work suspension (art. 128): at most {@code max_days.STANDARD} (15) or {@code max_days.SPECIAL} (90) days with a
 *       salary advance of {@code advance_pct} (50) percent.</li>
 * </ul>
 */
public final class DisciplineRules {

    /** Legal parameter (JSON object) of the discipline rules. */
    public static final String LEGAL_KEY = "hr.discipline.rules";

    public static final Set<String> SANCTIONS = Set.of("REPRIMAND", "EXTEND_RAISE", "DEMOTION", "DISMISSAL");
    /** Codes someone may try for a monetary penalty: refused as such (art. 127). */
    public static final Set<String> MONETARY = Set.of("FINE", "PAY_CUT", "SALARY_CUT", "SALARY_DEDUCTION",
            "MONETARY_PENALTY");
    public static final Set<String> CATEGORIES = Set.of("GENERAL", "FINANCE_ASSET_SECRET");

    /** The parsed legal parameter. */
    public record Params(Map<String, Integer> limitationMonths, int extensionDays, int maxExtendRaiseMonths,
            Map<String, Integer> expungeMonths, int maxSuspensionDays, int maxSpecialSuspensionDays,
            BigDecimal advancePct) {
    }

    private DisciplineRules() {
    }

    @SuppressWarnings("unchecked")
    public static Params parse(Map<String, Object> raw) {
        if (raw == null) {
            throw new IllegalStateException("Legal parameter " + LEGAL_KEY + " is missing");
        }
        Map<String, Object> months = (Map<String, Object>) raw.getOrDefault("months", Map.of());
        Map<String, Object> expunge = (Map<String, Object>) raw.getOrDefault("expunge_months", Map.of());
        Map<String, Object> maxDays = (Map<String, Object>) raw.getOrDefault("max_days", Map.of());
        return new Params(
                Map.of("GENERAL", intOf(months.get("GENERAL"), "months.GENERAL"),
                        "FINANCE_ASSET_SECRET", intOf(months.get("FINANCE_ASSET_SECRET"),
                                "months.FINANCE_ASSET_SECRET")),
                intOf(raw.get("extension_days"), "extension_days"),
                intOf(raw.get("max_extend_raise_months"), "max_extend_raise_months"),
                Map.of("REPRIMAND", intOf(expunge.get("REPRIMAND"), "expunge_months.REPRIMAND"),
                        "EXTEND_RAISE", intOf(expunge.get("EXTEND_RAISE"), "expunge_months.EXTEND_RAISE"),
                        "DEMOTION", intOf(expunge.get("DEMOTION"), "expunge_months.DEMOTION")),
                intOf(maxDays.get("STANDARD"), "max_days.STANDARD"),
                intOf(maxDays.get("SPECIAL"), "max_days.SPECIAL"),
                new BigDecimal(String.valueOf(require(raw.get("advance_pct"), "advance_pct"))));
    }

    /** Normalised sanction code; throws {@link IllegalArgumentException} with {@code fine-prohibited} for a fine. */
    public static String sanction(String code) {
        String c = code == null ? "" : code.strip().toUpperCase(Locale.ROOT);
        if (MONETARY.contains(c)) {
            throw new IllegalArgumentException("fine-prohibited");
        }
        if (!SANCTIONS.contains(c)) {
            throw new IllegalArgumentException("invalid-sanction");
        }
        return c;
    }

    public static LocalDate limitationDeadline(Params p, String category, LocalDate violationDate) {
        return violationDate.plusMonths(p.limitationMonths().get(category));
    }

    /** Latest allowed extension of a deadline: the end of the forbidden period + extension days. */
    public static LocalDate maxExtension(Params p, LocalDate deadline, LocalDate forbiddenPeriodEnd) {
        LocalDate base = forbiddenPeriodEnd == null || forbiddenPeriodEnd.isBefore(deadline) ? deadline
                : forbiddenPeriodEnd;
        return base.plusDays(p.extensionDays());
    }

    /** Is a decision on {@code decisionDate} within the (possibly extended) limitation? */
    public static boolean withinLimitation(LocalDate deadline, LocalDate extendedTo, LocalDate decisionDate) {
        LocalDate last = extendedTo != null && extendedTo.isAfter(deadline) ? extendedTo : deadline;
        return !decisionDate.isAfter(last);
    }

    /** End of the sanction period: EXTEND_RAISE lasts its months; the others have no end. */
    public static Optional<LocalDate> sanctionEnd(String sanction, LocalDate from, Integer months) {
        return "EXTEND_RAISE".equals(sanction) && months != null
                ? Optional.of(from.plusMonths(months).minusDays(1)) : Optional.empty();
    }

    /** Planned expungement date; empty for DISMISSAL. */
    public static Optional<LocalDate> expungeDate(Params p, String sanction, LocalDate from) {
        Integer m = p.expungeMonths().get(sanction);
        return m == null ? Optional.empty() : Optional.of(from.plusMonths(m));
    }

    /** May an EXTEND_RAISE be expunged early on {@code on} (after half of its period)? */
    public static boolean earlyExpungeAllowed(String sanction, LocalDate from, LocalDate planned, LocalDate on) {
        if (!"EXTEND_RAISE".equals(sanction) || planned == null) {
            return false;
        }
        long total = ChronoUnit.DAYS.between(from, planned);
        return ChronoUnit.DAYS.between(from, on) * 2 >= total;
    }

    /** Days of a suspension (both ends inclusive). */
    public static long suspensionDays(LocalDate from, LocalDate to) {
        return ChronoUnit.DAYS.between(from, to) + 1;
    }

    public static int maxSuspensionDays(Params p, boolean special) {
        return special ? p.maxSpecialSuspensionDays() : p.maxSuspensionDays();
    }

    private static Object require(Object v, String name) {
        if (v == null) {
            throw new IllegalStateException("Legal parameter " + LEGAL_KEY + " lacks " + name);
        }
        return v;
    }

    private static int intOf(Object v, String name) {
        Object o = require(v, name);
        return o instanceof Number n ? n.intValue() : Integer.parseInt(o.toString());
    }
}
