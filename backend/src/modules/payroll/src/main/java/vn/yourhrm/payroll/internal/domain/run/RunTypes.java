package vn.yourhrm.payroll.internal.domain.run;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What each run type calculates (BR-PAY-070, US-PAY-027; decision P11-01). The DDL types are REGULAR, OFFCYCLE,
 * BONUS, FINAL_SETTLEMENT, CORRECTION and COMPARISON; the other BRD types are subtypes ({@code run_subtype_code}).
 *
 * <ul>
 * <li><b>REGULAR</b>: the whole pay group of the period (BR-PAY-073 subsets are P2), the full gross-to-net with
 * salary, attendance, insurance and the REGULAR variable inputs; PIT progressive and month-cumulative; must reference
 * an attendance version; consumes the PENDING PIT finalisation adjustments (US-PAY-080).</li>
 * <li><b>OFFCYCLE / BONUS / CORRECTION</b> ("inputs only"): the employments of the pay group with an ACTIVE variable
 * input of that run type in the period; only those components are paid, no salary, no attendance pay, no compulsory
 * insurance (the SI basis is the declared monthly salary, contributed by the regular run, BR-PAY-042); PIT is
 * month-cumulative with the earlier frozen runs of the tax month (BR-PAY-052). BONUS subtypes THIRTEENTH_MONTH and
 * TET_BONUS are configurable bonus runs without eligibility rules (R2-14); OFFCYCLE subtype ADVANCE pays an advance
 * (BR-PAY-090 flow is P2); subtype PIT_FINALISATION_ADJ (OFFCYCLE / CORRECTION) pays refunds and withholds extra tax
 * of the year-end finalisation and nothing else.</li>
 * <li><b>FINAL_SETTLEMENT</b>: the employment of a {@code pay.final_settlement}, full gross-to-net up to the end
 * date with its EMPLOYMENT-scope (early close) attendance result when T&amp;A published one.</li>
 * <li><b>COMPARISON</b> (BR-SAAS-073): like REGULAR, always PROVISIONAL, never approvable.</li>
 * </ul>
 * The casual-income type of the BRD is not a run of employees: casual payments are calculated, approved and paid by
 * the casual-income service (US-PAY-075).
 */
public final class RunTypes {

    public static final String REGULAR = "REGULAR";
    public static final String OFFCYCLE = "OFFCYCLE";
    public static final String BONUS = "BONUS";
    public static final String FINAL_SETTLEMENT = "FINAL_SETTLEMENT";
    public static final String CORRECTION = "CORRECTION";
    public static final String COMPARISON = "COMPARISON";

    public static final String PIT_FINALISATION_ADJ = "PIT_FINALISATION_ADJ";

    public static final List<String> TYPES = List.of(REGULAR, OFFCYCLE, BONUS, FINAL_SETTLEMENT, CORRECTION,
            COMPARISON);

    private static final Map<String, Set<String>> SUBTYPES = Map.of(
            REGULAR, Set.of(),
            OFFCYCLE, Set.of("ADVANCE", PIT_FINALISATION_ADJ),
            BONUS, Set.of("THIRTEENTH_MONTH", "TET_BONUS"),
            FINAL_SETTLEMENT, Set.of(),
            CORRECTION, Set.of(PIT_FINALISATION_ADJ),
            COMPARISON, Set.of());

    private RunTypes() {
    }

    public static boolean known(String type) {
        return TYPES.contains(type);
    }

    public static boolean subtypeAllowed(String type, String subtype) {
        return subtype == null || SUBTYPES.getOrDefault(type, Set.of()).contains(subtype);
    }

    public static Set<String> subtypes(String type) {
        return SUBTYPES.getOrDefault(type, Set.of());
    }

    /** Only variable inputs of the run type are paid: no salary, attendance or insurance. */
    public static boolean inputsOnly(String type) {
        return OFFCYCLE.equals(type) || BONUS.equals(type) || CORRECTION.equals(type);
    }

    /** The run pays only the PENDING PIT finalisation adjustments of its population. */
    public static boolean finalisationOnly(String type, String subtype) {
        return inputsOnly(type) && PIT_FINALISATION_ADJ.equals(subtype);
    }

    /** The run includes the PENDING PIT finalisation adjustments of its employees (US-PAY-080). */
    public static boolean consumesPitFinalisation(String type, String subtype) {
        return REGULAR.equals(type) || finalisationOnly(type, subtype);
    }

    /** The run reads the T&amp;A Attendance Result (and holds it on submit). */
    public static boolean usesAttendance(String type) {
        return REGULAR.equals(type) || COMPARISON.equals(type) || FINAL_SETTLEMENT.equals(type);
    }

    /** At least one attendance version must be referenced to submit (DDL gate for REGULAR). */
    public static boolean requiresAttendance(String type) {
        return REGULAR.equals(type);
    }

    /** The variable-input run type ({@code variable_input.target_run_type}) a run of this type pays. */
    public static String inputRunType(String type) {
        return COMPARISON.equals(type) ? REGULAR : type;
    }

    public static boolean approvable(String type) {
        return !COMPARISON.equals(type);
    }
}
