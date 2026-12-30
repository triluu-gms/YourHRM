package vn.yourhrm.payroll.internal.domain.closeblock;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The configurable blockers of the payroll close (BR-PAY-080, Payroll P2 Dev2), pure. Closing a PAID run (PAID →
 * CLOSED) is checked against the tenant's rules: each rule counts something about the run and fires when the count is
 * above its tolerance ({@code maxCount}, 0 = any); a fired BLOCK rule refuses the close, a fired WARN rule is reported.
 * A rule without a configured level is OFF, so a tenant that configured nothing closes exactly as in P1.
 *
 * <ul>
 * <li>Outputs of the run (count 0 or 1): {@link #BANK_FILE_MISSING} (no bank file that is not cancelled while the net
 * is positive), {@link #GL_NOT_EXPORTED} (no EXPORTED GL journal), {@link #SI_DECLARATION_MISSING} (no D02-LT of the
 * legal entity and month past DRAFT while the run has SI contributions), {@link #PIT_DECLARATION_MISSING} (no PIT
 * return of the tax month or its quarter past DRAFT while PIT was withheld).</li>
 * <li>Counts of employees: {@link #PAYSLIPS_NOT_PUBLISHED}, {@link #UNRESOLVED_EXCEPTIONS} (WARNING, EXCEPTION or
 * ERROR status), {@link #VARIANCE_ABOVE_THRESHOLD} and {@link #BANK_ACCOUNT_MISSING} (the run's own findings,
 * BR-PAY-074); the P2 findings {@link #FX_DEFAULT_POLICY}, {@link #PIT_RETRO_ORIGIN_PARAMS_MISSING},
 * {@link #BANK_ACCOUNTS_ABOVE_LIMIT} and {@link #RETRO_PAID_ON_REVERSED_ORIGIN}.</li>
 * </ul>
 */
public final class CloseBlocks {

    public static final String BANK_FILE_MISSING = "BANK_FILE_MISSING";
    public static final String GL_NOT_EXPORTED = "GL_NOT_EXPORTED";
    public static final String SI_DECLARATION_MISSING = "SI_DECLARATION_MISSING";
    public static final String PIT_DECLARATION_MISSING = "PIT_DECLARATION_MISSING";
    public static final String PAYSLIPS_NOT_PUBLISHED = "PAYSLIPS_NOT_PUBLISHED";
    public static final String UNRESOLVED_EXCEPTIONS = "UNRESOLVED_EXCEPTIONS";
    public static final String VARIANCE_ABOVE_THRESHOLD = "VARIANCE_ABOVE_THRESHOLD";
    public static final String BANK_ACCOUNT_MISSING = "BANK_ACCOUNT_MISSING";
    // Payroll P2 integration: run findings added by the P2 decisions, counted like VARIANCE_ABOVE_THRESHOLD
    /** PAY-P2-02: employees paid in a foreign currency converted with the default exchange-rate policy. */
    public static final String FX_DEFAULT_POLICY = "FX_DEFAULT_POLICY";
    /** PAY-P2-19: employees whose retro PIT was taxed in the payment month for lack of origin-month parameters. */
    public static final String PIT_RETRO_ORIGIN_PARAMS_MISSING = "PIT_RETRO_ORIGIN_PARAMS_MISSING";
    /** PAY-P2-25: employees with more than 2 active salary accounts. */
    public static final String BANK_ACCOUNTS_ABOVE_LIMIT = "BANK_ACCOUNTS_ABOVE_LIMIT";
    /** PAY-P2-35: employees of a re-paid reversed month whose retro of that month was already paid. */
    public static final String RETRO_PAID_ON_REVERSED_ORIGIN = "RETRO_PAID_ON_REVERSED_ORIGIN";

    /** Every rule, in the order they are reported; the BRD's three first (bank, GL, SI / PIT liabilities). */
    public static final List<String> CODES = List.of(BANK_FILE_MISSING, GL_NOT_EXPORTED, SI_DECLARATION_MISSING,
            PIT_DECLARATION_MISSING, PAYSLIPS_NOT_PUBLISHED, UNRESOLVED_EXCEPTIONS, VARIANCE_ABOVE_THRESHOLD,
            BANK_ACCOUNT_MISSING, FX_DEFAULT_POLICY, PIT_RETRO_ORIGIN_PARAMS_MISSING, BANK_ACCOUNTS_ABOVE_LIMIT,
            RETRO_PAID_ON_REVERSED_ORIGIN);

    /** The level the catalogue suggests when a tenant turns a rule on (the default stays OFF). */
    public static final Map<String, String> SUGGESTED = Map.ofEntries(Map.entry(BANK_FILE_MISSING, "BLOCK"),
            Map.entry(GL_NOT_EXPORTED, "BLOCK"), Map.entry(SI_DECLARATION_MISSING, "WARN"),
            Map.entry(PIT_DECLARATION_MISSING, "WARN"), Map.entry(PAYSLIPS_NOT_PUBLISHED, "WARN"),
            Map.entry(UNRESOLVED_EXCEPTIONS, "WARN"), Map.entry(VARIANCE_ABOVE_THRESHOLD, "WARN"),
            Map.entry(BANK_ACCOUNT_MISSING, "BLOCK"), Map.entry(FX_DEFAULT_POLICY, "WARN"),
            Map.entry(PIT_RETRO_ORIGIN_PARAMS_MISSING, "WARN"), Map.entry(BANK_ACCOUNTS_ABOVE_LIMIT, "BLOCK"),
            Map.entry(RETRO_PAID_ON_REVERSED_ORIGIN, "WARN"));

    public static final String OFF = "OFF";
    public static final String WARN = "WARN";
    public static final String BLOCK = "BLOCK";
    public static final List<String> LEVELS = List.of(OFF, WARN, BLOCK);

    public static final String PASSED = "PASSED";
    public static final String WARNED = "WARNED";
    public static final String BLOCKED = "BLOCKED";

    /** A configured rule; {@code legalEntityId} null = tenant-wide. */
    public record Rule(UUID id, UUID legalEntityId, String code, String level, int maxCount, String note, int version) {
    }

    /** One rule evaluated on a run; {@code fired} = the count is above the tolerance. */
    public record Finding(String code, String level, int count, int maxCount, boolean fired) {
    }

    public record Outcome(String outcome, List<Finding> findings) {

        public boolean blocked() {
            return BLOCKED.equals(outcome);
        }
    }

    private CloseBlocks() {
    }

    /** The rules that apply to a legal entity: its own rows over the tenant-wide ones. */
    public static Map<String, Rule> effective(List<Rule> rules, UUID legalEntityId) {
        Map<String, Rule> out = new LinkedHashMap<>();
        for (Rule r : rules) {
            if (r.legalEntityId() == null) {
                out.putIfAbsent(r.code(), r);
            }
        }
        for (Rule r : rules) {
            if (r.legalEntityId() != null && r.legalEntityId().equals(legalEntityId)) {
                out.put(r.code(), r);
            }
        }
        return out;
    }

    /** The codes worth counting (level not OFF). */
    public static List<String> active(Map<String, Rule> rules) {
        return CODES.stream().filter(c -> rules.containsKey(c) && !OFF.equals(rules.get(c).level())).toList();
    }

    /** Evaluates the counts against the rules; a code without a count counts 0. */
    public static Outcome evaluate(Map<String, Rule> rules, Map<String, Integer> counts) {
        List<Finding> findings = new ArrayList<>();
        boolean block = false;
        boolean warn = false;
        for (String code : active(rules)) {
            Rule r = rules.get(code);
            int count = counts.getOrDefault(code, 0);
            boolean fired = count > r.maxCount();
            findings.add(new Finding(code, r.level(), count, r.maxCount(), fired));
            block |= fired && BLOCK.equals(r.level());
            warn |= fired && WARN.equals(r.level());
        }
        return new Outcome(block ? BLOCKED : warn ? WARNED : PASSED, findings);
    }
}
