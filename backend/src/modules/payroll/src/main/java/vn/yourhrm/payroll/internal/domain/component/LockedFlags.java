package vn.yourhrm.payroll.internal.domain.component;

import java.util.ArrayList;
import java.util.List;

/**
 * System components whose PIT / SI flags are fixed by the vendor and cannot be edited (decision PAY-P2-27).
 * {@value #ADVANCE_PAY} pays a salary advance in an OFFCYCLE (ADVANCE) run; the regular run of the deduction month
 * taxes and insures the full salary and recovers the advance, so the advance itself must be PIT-EXEMPT and outside
 * the SI and trade-union bases, else the same money is taxed or insured twice. The database trigger
 * {@code pay.tg_component_locked_flags} enforces the same rule.
 */
public final class LockedFlags {

    public static final String ADVANCE_PAY = "ADVANCE_PAY";
    public static final String ADVANCE_PAY_NAME_VI = "Chi tạm ứng lương";
    public static final String ADVANCE_PAY_NAME_EN = "Salary advance payment";

    /** The flags the seeded ADVANCE_PAY version carries: EXEMPT, in no basis, not prorated, both GROSS and NET. */
    public static final TreatmentFlags ADVANCE_PAY_FLAGS = new TreatmentFlags(
            new TreatmentFlags.Pit(PitTreatment.EXEMPT, null, null, null),
            new TreatmentFlags.Bases(false, false, false, false, false, false),
            new TreatmentFlags.Proration(false, null, null, null),
            new TreatmentFlags.GrossNet(GrossNetScope.BOTH, false));

    private LockedFlags() {
    }

    /** Whether the code of a system component has locked flags. */
    public static boolean locked(String code) {
        return ADVANCE_PAY.equals(code);
    }

    /**
     * The API names of the locked flags that {@code flags} would change ({@code pitTreatment}, {@code siBasis},
     * {@code tuBasis}); empty when none or when {@code code} has no locked flags.
     */
    public static List<String> violations(String code, TreatmentFlags flags) {
        List<String> out = new ArrayList<>();
        if (!locked(code) || flags == null) {
            return out;
        }
        if (flags.pit().treatment() != PitTreatment.EXEMPT) {
            out.add("pitTreatment");
        }
        if (flags.bases().si()) {
            out.add("siBasis");
        }
        if (flags.bases().tradeUnion()) {
            out.add("tuBasis");
        }
        return out;
    }
}
