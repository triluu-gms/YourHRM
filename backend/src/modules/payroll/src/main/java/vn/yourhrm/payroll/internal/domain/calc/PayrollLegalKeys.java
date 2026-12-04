package vn.yourhrm.payroll.internal.domain.calc;

import java.util.List;

/**
 * Legal Parameter Service keys the calculation kernel reads (ADR-0010/0025; BRD 04 §5; every value is
 * {@code [verify-legal]} and comes from the published pack, never from code, NFR-PAY-007). Percentages are percent
 * values (8 = 8%). Proposed names, to be confirmed with the pack authoring team like the other module keys.
 */
public final class PayrollLegalKeys {

    /** Employee contribution rates by insurance type: {@code {"SI": 8, "HI": 1.5, "UI": 1}}. */
    public static final String INSURANCE_EE_RATE = "INSURANCE.EE_RATE";
    /** Employer contribution rates by type: {@code {"SI": 17, "HI": 3, "UI": 1, "OA_OD": 0.5}} (information lines). */
    public static final String INSURANCE_ER_RATE = "INSURANCE.ER_RATE";
    /** The reference level (mức tham chiếu / lương cơ sở) the SI and HI caps multiply. */
    public static final String INSURANCE_REFERENCE_LEVEL = "INSURANCE.REFERENCE_LEVEL";
    /**
     * Cap multipliers by type: {@code {"SI": 20, "HI": 20, "UI": 20}}; SI / HI x the reference level, UI x the
     * regional minimum wage of the workplace.
     */
    public static final String INSURANCE_CAP_MULTIPLIER = "INSURANCE.CAP_MULTIPLIER";
    /** Working days without work and without pay in a month from which no SI / HI / UI is due (VN-18): 14. */
    public static final String INSURANCE_EXEMPT_NONWORK_DAYS = "INSURANCE.EXEMPT_NONWORK_DAYS";

    /** TNLĐ-BNN employer rates a legal entity may be granted, percent: {@code [0.5, 0.3]} (BR-PAY-045). */
    public static final String INSURANCE_OA_OD_ALLOWED_PCT = "INSURANCE.OA_OD_ALLOWED_PCT";
    /** KPCĐ, employer, percent of the SI salary fund: 2 (BR-PAY-046). */
    public static final String TRADE_UNION_ER_RATE = "TRADE_UNION.ER_RATE";
    /** Union dues of members, percent of the SI salary: 1. */
    public static final String TRADE_UNION_EE_RATE = "TRADE_UNION.EE_RATE";
    /** Cap of the dues, percent of the reference level: 10. */
    public static final String TRADE_UNION_EE_CAP_REFERENCE_PCT = "TRADE_UNION.EE_CAP_REFERENCE_PCT";

    /** Monthly progressive schedule of residents: {@code [{"upTo": 10000000, "rate": 5}, ..., {"upTo": null, ...}]}. */
    public static final String PIT_BRACKETS = "PIT.BRACKETS";
    /** Monthly self deduction (giảm trừ bản thân). */
    public static final String PIT_DEDUCTION_SELF = "PIT.DEDUCTION.SELF";
    /** Monthly deduction per registered dependant. */
    public static final String PIT_DEDUCTION_DEPENDANT = "PIT.DEDUCTION.DEPENDANT";
    /** Flat rate of non-residents (BR-PAY-053): 20. */
    public static final String PIT_NON_RESIDENT_RATE = "PIT.NON_RESIDENT_RATE";
    /** Withholding rate on casual income and labour contracts under 3 months (BR-PAY-054): 10. */
    public static final String PIT_CASUAL_RATE = "PIT.CASUAL.RATE";
    /** Payment from which casual income is withheld (BR-PAY-054): 2,000,000 VND. */
    public static final String PIT_CASUAL_THRESHOLD = "PIT.CASUAL.THRESHOLD";
    /** Minimum labour-contract term, months, below which pay is withheld as casual income (BR-PAY-054): 3. */
    public static final String PIT_CASUAL_MIN_CONTRACT_MONTHS = "PIT.CASUAL.MIN_CONTRACT_MONTHS";
    /** Days of presence in Vietnam that make a person resident (BR-PAY-065, 183-day check): 183. */
    public static final String PIT_RESIDENCY_MIN_DAYS = "PIT.RESIDENCY.MIN_DAYS";
    /**
     * Minimum labour-contract term, months, of an employee who may authorise the employer to finalise their PIT
     * (BR-PAY-058): 3. Falls back to {@link #PIT_CASUAL_MIN_CONTRACT_MONTHS} when the pack does not define it.
     */
    public static final String PIT_FINALISATION_MIN_CONTRACT_MONTHS = "PIT.FINALISATION.MIN_CONTRACT_MONTHS";

    /** Legal OT floors by base category: {@code {"OT-WD": 150, "OT-RD": 200, "OT-PH": 300}} (BR-PAY-025). */
    public static final String OT_MIN_MULTIPLIER_PCT = "OT.MIN_MULTIPLIER_PCT";
    /** Night work premium on the normal hourly rate: 30. */
    public static final String OT_NIGHT_PREMIUM_PCT = "OT.NIGHT_PREMIUM_PCT";
    /**
     * Extra premium of night OT on the day pay of the same day (ND 145/2020 art. 57): on the OT pay of a rest day or
     * holiday, or of a working day after day OT; on the normal pay of a working day without day OT: 20.
     */
    public static final String OT_NIGHT_OT_DAY_PREMIUM_PCT = "OT.NIGHT_OT_DAY_PREMIUM_PCT";

    /**
     * Cap of the monthly deduction for damage compensation, percent of the monthly net pay after compulsory insurance
     * and PIT (BR-PAY-092, Labour Code art. 102 / 129): 30. {@code [verify-legal]}. Read only when an employee has a
     * damage-compensation deduction order.
     */
    public static final String DEDUCTION_DAMAGE_CAP_PCT = "DEDUCTION.DAMAGE_COMPENSATION.CAP_PCT";

    /**
     * Working days after the termination date within which the final settlement is paid (US-PAY-087, Labour Code
     * art. 48): 14. {@code [verify-legal]}. Read when a final settlement is opened.
     */
    public static final String FINAL_SETTLEMENT_DEADLINE_WORKING_DAYS = "LABOUR.FINAL_SETTLEMENT.DEADLINE_WORKING_DAYS";

    /** Severance allowance: months of salary per year of counted service (Labour Code art. 46): 0.5. [verify-legal] */
    public static final String SEVERANCE_MONTHS_PER_YEAR = "LABOUR.SEVERANCE.MONTHS_PER_YEAR";

    /** Remaining months of service up to this count as half a year, more as a year (Decree 145 art. 8): 6. [verify-legal] */
    public static final String SEVERANCE_HALF_YEAR_MONTHS = "LABOUR.SEVERANCE.HALF_YEAR_MONTHS";

    /** Calendar months before the termination averaged for the severance salary (art. 46): 6. [verify-legal] */
    public static final String SEVERANCE_BASIS_MONTHS = "LABOUR.SEVERANCE.BASIS_MONTHS";

    /** Job-loss allowance: months of salary per year of counted service (Labour Code art. 47): 1. [verify-legal] */
    public static final String JOB_LOSS_MONTHS_PER_YEAR = "LABOUR.JOB_LOSS.MONTHS_PER_YEAR";

    /** Job-loss allowance: at least this many months of salary (art. 47): 2. [verify-legal] */
    public static final String JOB_LOSS_MIN_MONTHS = "LABOUR.JOB_LOSS.MIN_MONTHS";

    /** Existing People / Core keys: monthly and hourly minimum wage by region. */
    public static final String MIN_WAGE_MONTHLY = "salary.min_wage.monthly_by_region";
    public static final String MIN_WAGE_HOURLY = "salary.min_wage.hourly_by_region";

    /**
     * Whether probation pay (BLLĐ 2019 art. 26: at least 85% of the job's salary) must itself reach the regional
     * minimum wage (BR-PAY-027, decision P20-02). Optional; absent = {@code true} (the conservative reading: a
     * shortfall is only an exception, never a correction). {@code false} checks the job's full salary instead.
     * [verify-legal]
     */
    public static final String MIN_WAGE_APPLIES_TO_PROBATION = "salary.min_wage.applies_to_probation";

    /** Keys the kernel needs in every run snapshot (US-PAY-024 seals them with the formula keys). */
    public static final List<String> REQUIRED = List.of(INSURANCE_EE_RATE, INSURANCE_ER_RATE,
            INSURANCE_REFERENCE_LEVEL, INSURANCE_CAP_MULTIPLIER, INSURANCE_EXEMPT_NONWORK_DAYS, PIT_BRACKETS,
            PIT_DEDUCTION_SELF, PIT_DEDUCTION_DEPENDANT, PIT_NON_RESIDENT_RATE, PIT_CASUAL_RATE, PIT_CASUAL_THRESHOLD,
            OT_MIN_MULTIPLIER_PCT, OT_NIGHT_PREMIUM_PCT, OT_NIGHT_OT_DAY_PREMIUM_PCT, MIN_WAGE_MONTHLY,
            MIN_WAGE_HOURLY);

    private PayrollLegalKeys() {
    }
}
