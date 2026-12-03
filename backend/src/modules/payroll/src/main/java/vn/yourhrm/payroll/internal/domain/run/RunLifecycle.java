package vn.yourhrm.payroll.internal.domain.run;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The business status machine of a payroll run (BR-PAY-071, gap §7.1, D2/D3). The database enforces the same table in
 * {@code pay.tg_payroll_run_guard}; this copy lets the services refuse an illegal action with a clear 409 before
 * touching anything. "Locked" is reserved for T&amp;A periods: an APPROVED run is read-only.
 */
public final class RunLifecycle {

    public static final String DRAFT = "DRAFT";
    public static final String CALCULATED = "CALCULATED";
    public static final String SUBMITTED = "SUBMITTED";
    public static final String APPROVED = "APPROVED";
    public static final String PAID = "PAID";
    public static final String CLOSED = "CLOSED";
    public static final String REJECTED = "REJECTED";
    public static final String UNLOCKED = "UNLOCKED";
    public static final String REVERSED = "REVERSED";
    public static final String CANCELLED = "CANCELLED";

    private static final Map<String, Set<String>> NEXT = Map.of(
            DRAFT, Set.of(CALCULATED, CANCELLED),
            CALCULATED, Set.of(DRAFT, SUBMITTED, CANCELLED),
            SUBMITTED, Set.of(APPROVED, REJECTED, CALCULATED),
            REJECTED, Set.of(DRAFT, CANCELLED),
            APPROVED, Set.of(PAID, UNLOCKED),
            PAID, Set.of(CLOSED, REVERSED),
            CLOSED, Set.of(REVERSED),
            UNLOCKED, Set.of(DRAFT),
            CANCELLED, Set.of(),
            REVERSED, Set.of());

    /** Results are frozen (D2): no write to snapshots, results or PIT withholding. */
    public static final List<String> FROZEN = List.of(SUBMITTED, APPROVED, PAID, CLOSED, REVERSED, CANCELLED);

    /** A (re)calculation may start from these statuses; non-DRAFT ones go back to DRAFT first. */
    public static final List<String> CALCULABLE = List.of(DRAFT, CALCULATED, REJECTED, UNLOCKED);

    private RunLifecycle() {
    }

    public static boolean allowed(String from, String to) {
        return NEXT.getOrDefault(from, Set.of()).contains(to);
    }

    public static boolean frozen(String status) {
        return FROZEN.contains(status);
    }
}
