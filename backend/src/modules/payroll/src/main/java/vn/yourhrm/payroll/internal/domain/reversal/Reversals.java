package vn.yourhrm.payroll.internal.domain.reversal;

import java.util.List;
import java.util.UUID;
import vn.yourhrm.payroll.internal.domain.run.RunLifecycle;
import vn.yourhrm.payroll.internal.domain.run.RunTypes;

/**
 * The reversal of a paid payroll run (BR-PAY-079, Payroll P2 Dev2), pure.
 *
 * <p>A PAID or CLOSED run (e.g. paid to the wrong bank account) is never deleted nor edited: a request with a reason is
 * approved by a second person in Core's workflow ({@code pay.RUN_REVERSAL}; the requester never decides). Applying it
 * creates the reversal run, a CORRECTION run of subtype {@link #SUBTYPE} with {@code reverses_run_id} = the original,
 * whose employees and result lines are the original's with the sign changed, and approves it; the original goes to
 * REVERSED. Postings (PAY-P2-10): the reversal run is taxed in its own month ({@link #taxMonth}); year-to-date
 * balances get its opposite rows and its PIT withholding rows are the original's with the sign changed, while the
 * original keeps counting in the month-cumulative PIT, the ledger and the filed returns (REVERSED is in
 * {@code PitStore.FROZEN}); the SI contribution history goes back to what it was before the original; loan / advance
 * recoveries, variable inputs and PIT finalisation adjustments of the original are given back; open retro cases that
 * originate from the original are cancelled, and retro deltas the original paid are pending again (PAY-P2-11: its
 * paid retro items CANCELLED, their cases DETECTED with a reference to the reversal) so the next paying run pays them
 * once more. The period then has no live run of the original's type any more, so the
 * pay can be made again by a new run.</p>
 */
public final class Reversals {

    /** {@code payroll_run.run_subtype_code} of a reversal run. */
    public static final String SUBTYPE = "REVERSAL";

    public static final String PENDING = "PENDING";
    public static final String APPLIED = "APPLIED";
    public static final String REJECTED = "REJECTED";
    public static final String WITHDRAWN = "WITHDRAWN";
    public static final String FAILED = "FAILED";

    /** Run statuses that may be reversed. */
    public static final List<String> REVERSIBLE = List.of(RunLifecycle.PAID, RunLifecycle.CLOSED);

    private Reversals() {
    }

    /**
     * PAY-P2-10: the tax month of a reversal run, the month it is applied in ({@code today}) and never before the
     * original's tax month.
     */
    public static java.time.LocalDate taxMonth(java.time.LocalDate originalTaxMonth, java.time.LocalDate today) {
        java.time.LocalDate applied = today.withDayOfMonth(1);
        return originalTaxMonth == null || applied.isAfter(originalTaxMonth) ? applied
                : originalTaxMonth.withDayOfMonth(1);
    }

    /**
     * Why the run cannot be reversed, or null when it can.
     *
     * @param simulation the run is a simulation (BR-PAY-073), never approved anyway
     */
    public static String refusal(String runType, String subtypeCode, String status, boolean simulation) {
        if (simulation || RunTypes.COMPARISON.equals(runType)) {
            return "run-not-reversible";
        }
        if (RunTypes.FINAL_SETTLEMENT.equals(runType)) {
            return "settlement-not-reversible";       // the settlement is corrected by its own flow (US-PAY-087/088)
        }
        if (SUBTYPE.equals(subtypeCode)) {
            return "reversal-not-reversible";
        }
        if (!REVERSIBLE.contains(status)) {
            return "run-not-paid";
        }
        return null;
    }

    /** The number of the reversal run: the original's number with {@code -REV}. */
    public static String runNo(String originalRunNo) {
        return originalRunNo + "-REV";
    }

    /** Four eyes: the approver is a known user other than the requester. */
    public static boolean fourEyes(UUID requestedBy, UUID approver) {
        return approver != null && !approver.equals(requestedBy);
    }
}
