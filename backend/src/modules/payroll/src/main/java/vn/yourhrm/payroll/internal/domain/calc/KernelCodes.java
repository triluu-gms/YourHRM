package vn.yourhrm.payroll.internal.domain.calc;

/**
 * Codes of the lines the kernel itself produces (engine-owned, {@code salary_component.is_system} once the run stories
 * seed them). Tenant components never use these codes; a formula may read the earning ones through
 * {@code ELEMENT()} (they are computed first).
 */
public final class KernelCodes {

    /** Base salary for the days worked (BR-PAY-022/023). */
    public static final String BASE_SALARY = "BASE_SALARY";
    /** Pay of paid leave and holidays at the contract basis (BR-PAY-031). */
    public static final String LEAVE_PAY = "LEAVE_PAY";
    /** Overtime pay per OT category (BR-PAY-025/026). */
    public static final String OT_PAY = "OT_PAY";
    /** Night premium of normal-hours night work (BR-PAY-025). */
    public static final String NIGHT_PAY = "NIGHT_PAY";
    /** Information: what unpaid days / absences took off the base (BR-PAY-023). */
    public static final String UNPAID_DEDUCTION = "UNPAID_DEDUCTION";
    /** Information: SI-paid leave days not paid by the employer (BR-PAY-030). */
    public static final String SI_LEAVE_DAYS = "SI_LEAVE_DAYS";

    public static final String SI_EE = "SI_EE";
    public static final String HI_EE = "HI_EE";
    public static final String UI_EE = "UI_EE";
    public static final String SI_ER = "SI_ER";
    public static final String HI_ER = "HI_ER";
    public static final String UI_ER = "UI_ER";
    public static final String OA_OD_ER = "OA_OD_ER";
    /** Trade union: dues of members (employee, a deduction) and KPCĐ (employer), BR-PAY-046. */
    public static final String TU_EE = "TU_EE";
    public static final String TU_ER = "TU_ER";

    public static final String PIT = "PIT";
    /** Information: the PIT the employer bears for a NET employee (BR-PAY-020). */
    public static final String PIT_EMPLOYER_BORNE = "PIT_EMPLOYER_BORNE";
    public static final String NET_PAY = "NET_PAY";
    /** Loan instalment recovered from the net when the loan names no component of its own (BR-PAY-091). */
    public static final String LOAN_RECOVERY = "LOAN_RECOVERY";
    /** Salary / cash advance recovered from the net when the advance names no component (BR-PAY-091). */
    public static final String ADVANCE_RECOVERY = "ADVANCE_RECOVERY";
    /** Information: what the net-pay rounding added (positive) or took off (negative), US-PAY-013. */
    public static final String NET_ROUNDING = "NET_ROUNDING";
    /** US-PAY-053: the salary of the working days of a contract suspension, taken away (no timesheet). */
    public static final String SUSPENSION_UNPAID = "SUSPENSION_UNPAID";
    /** US-PAY-053: the top-up to the protected wage during a temporary transfer [verify-legal]. */
    public static final String WAGE_PROTECTION = "WAGE_PROTECTION";

    private KernelCodes() {
    }

    public static boolean isKernel(String code) {
        return switch (code) {
            case BASE_SALARY, LEAVE_PAY, OT_PAY, NIGHT_PAY, UNPAID_DEDUCTION, SI_LEAVE_DAYS, SI_EE, HI_EE, UI_EE,
                    SI_ER, HI_ER, UI_ER, OA_OD_ER, TU_EE, TU_ER, PIT, PIT_EMPLOYER_BORNE, NET_PAY, LOAN_RECOVERY,
                    ADVANCE_RECOVERY, NET_ROUNDING, SUSPENSION_UNPAID, WAGE_PROTECTION -> true;
            default -> false;
        };
    }
}
