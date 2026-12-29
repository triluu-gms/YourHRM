package vn.yourhrm.saas.internal.domain.billing;

import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Dunning steps (BR-SAAS-017, BRD P5): days after the due date of the oldest unpaid invoice and what happens then.
 * Default D+1 reminder, D+15 reminder, D+30 read-only suspension, D+60 locked suspension; a contract may set its own
 * steps (saas.tenant_billing_profile.dunning_steps). Pure.
 */
public final class DunningPolicy {

    public static final String REMIND = "REMIND";
    public static final String SUSPEND_READ_ONLY = "SUSPEND_READ_ONLY";
    public static final String SUSPEND_LOCKED = "SUSPEND_LOCKED";
    public static final Set<String> ACTIONS = Set.of(REMIND, SUSPEND_READ_ONLY, SUSPEND_LOCKED);

    public record Step(int day, String action) {
    }

    public static final List<Step> DEFAULT = List.of(new Step(1, REMIND), new Step(15, REMIND),
            new Step(30, SUSPEND_READ_ONLY), new Step(60, SUSPEND_LOCKED));

    private DunningPolicy() {
    }

    /** Sorted, validated steps: days 1..365, unique, known actions, a lock never before a read-only step. */
    public static List<Step> validate(List<Step> steps) {
        if (steps == null || steps.isEmpty()) {
            throw new IllegalArgumentException("At least one dunning step is required");
        }
        List<Step> sorted = steps.stream().sorted(Comparator.comparingInt(Step::day)).toList();
        int last = 0;
        boolean locked = false;
        for (Step s : sorted) {
            if (s.day() < 1 || s.day() > 365 || s.day() == last) {
                throw new IllegalArgumentException("Dunning days are distinct, between 1 and 365");
            }
            if (!ACTIONS.contains(s.action())) {
                throw new IllegalArgumentException("Unknown dunning action " + s.action());
            }
            if (locked && !SUSPEND_LOCKED.equals(s.action()) && !REMIND.equals(s.action())) {
                throw new IllegalArgumentException("A read-only suspension cannot follow a locked suspension");
            }
            locked |= SUSPEND_LOCKED.equals(s.action());
            last = s.day();
        }
        return sorted;
    }

    /** The last step reached after {@code daysOverdue} days, or null when none is (not yet overdue). */
    public static Step reached(List<Step> steps, long daysOverdue) {
        Step out = null;
        for (Step s : steps) {
            if (s.day() <= daysOverdue) {
                out = s;
            }
        }
        return out;
    }

    /** The strongest suspension among the steps reached: null, SUSPEND_READ_ONLY or SUSPEND_LOCKED. */
    public static String suspension(List<Step> steps, long daysOverdue) {
        String out = null;
        for (Step s : steps) {
            if (s.day() <= daysOverdue) {
                if (SUSPEND_LOCKED.equals(s.action())) {
                    out = SUSPEND_LOCKED;
                } else if (SUSPEND_READ_ONLY.equals(s.action()) && out == null) {
                    out = SUSPEND_READ_ONLY;
                }
            }
        }
        return out;
    }
}
