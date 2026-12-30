package vn.yourhrm.payroll.internal.domain.component;

import java.util.ArrayList;
import java.util.List;

/**
 * System components whose PIT / SI flags are fixed by the vendor and cannot be edited (decision PAY-P2-27).
 * {@value #ADVANCE_PAY} pays a salary advance in an OFFCYCLE (ADVANCE) run; the regular run of the deduction month
 * taxes and insures the full salary and recovers the advance, so the advance itself must be PIT-EXEMPT and outside
 * the SI and trade-union bases, else the same money is taxed or insured twice.
 * {@value #SI_ARREARS_RECOVERY} (decision PAY-P2C-01) deducts employee SI arrears from a later net pay, after SI and
 * PIT: the employee share was already left out of the taxable income of the month it arose, so the deduction must not
 * be PIT-deductible (a DEDUCTION that is EXEMPT / PARTIAL_EXEMPT lowers the taxable income) nor in the SI or
 * trade-union basis; it is a system DEDUCTION without a version (the deduction step writes its lines), and a version
 * the tenant adds is held to TAXABLE and no SI / trade-union basis. The database trigger
 * {@code pay.tg_component_locked_flags} enforces the same rules.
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

    public static final String SI_ARREARS_RECOVERY = "SI_ARREARS_RECOVERY";
    public static final String SI_ARREARS_RECOVERY_NAME_VI = "Thu hồi BHXH truy thu";
    public static final String SI_ARREARS_RECOVERY_NAME_EN = "SI arrears recovery";

    private LockedFlags() {
    }

    /** Whether the code of a system component has locked flags. */
    public static boolean locked(String code) {
        return ADVANCE_PAY.equals(code) || SI_ARREARS_RECOVERY.equals(code);
    }

    /** The component type a locked system code is seeded with. */
    public static ComponentType type(String code) {
        return SI_ARREARS_RECOVERY.equals(code) ? ComponentType.DEDUCTION : ComponentType.EARNING;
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
        PitTreatment pit = SI_ARREARS_RECOVERY.equals(code) ? PitTreatment.TAXABLE : PitTreatment.EXEMPT;
        if (flags.pit().treatment() != pit) {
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
