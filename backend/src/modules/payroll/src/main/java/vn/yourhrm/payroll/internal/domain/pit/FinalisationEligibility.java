package vn.yourhrm.payroll.internal.domain.pit;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Whether an employee may authorise the employer to finalise their PIT of a tax year (BR-PAY-058, US-PAY-079;
 * {@code [verify-legal]}, Circular 111/2013 art. 21 as amended, Decree 126/2020): a resident with a labour contract of
 * at least the minimum term (3 months), still employed by this legal entity when the finalisation is made, whose only
 * other income of the year is casual income already withheld at 10% and within the legal monthly average. Pure: the
 * caller gathers the facts.
 */
public final class FinalisationEligibility {

    public static final String NON_RESIDENT = "NON_RESIDENT";
    public static final String CONTRACT_LT_3M = "CONTRACT_LT_3M";
    public static final String CONTRACT_UNKNOWN = "CONTRACT_UNKNOWN";
    public static final String NOT_EMPLOYED_AT_FINALISATION = "NOT_EMPLOYED_AT_FINALISATION";
    public static final String OTHER_EMPLOYER_IN_YEAR = "OTHER_EMPLOYER_IN_YEAR";
    public static final String OTHER_INCOME = "OTHER_INCOME";

    /** Reasons C&amp;B may accept after checking (the system cannot decide them): an unknown contract, a group transfer. */
    public static final Set<String> OVERRIDABLE = Set.of(CONTRACT_UNKNOWN, OTHER_EMPLOYER_IN_YEAR);

    /** Other-income declarations of the employee. */
    public static final Set<String> DECLARATIONS = Set.of("NONE", "CASUAL_WITHHELD_WITHIN_LIMIT", "OTHER");

    /**
     * @param employmentStatus      PRE_HIRE | ACTIVE | SUSPENDED | TERMINATED | CANCELLED
     * @param endDate               termination date, inclusive
     * @param otherEmployerInYear   the person had an employment with another legal entity of the tenant in the year
     * @param otherIncomeDeclaration null until the employee declares it
     */
    public record Facts(String taxResidency, String contractTypeCode, LocalDate contractStart, LocalDate contractEnd,
            int minContractMonths, String employmentStatus, LocalDate hireDate, LocalDate endDate, LocalDate asOf,
            boolean otherEmployerInYear, String otherIncomeDeclaration, boolean override) {
    }

    public record Result(boolean eligible, List<String> reasons) {

        public String reasonText() {
            return reasons.isEmpty() ? null : String.join(",", reasons);
        }
    }

    private FinalisationEligibility() {
    }

    public static Result evaluate(Facts f) {
        List<String> reasons = new ArrayList<>();
        if (NON_RESIDENT.equals(f.taxResidency())) {
            reasons.add(NON_RESIDENT);
        }
        String type = f.contractTypeCode();
        if (type == null || (!"INDEFINITE".equals(type) && !"SERVICE".equals(type) && !"PROBATION".equals(type)
                && (f.contractStart() == null || f.contractEnd() == null))) {
            reasons.add(CONTRACT_UNKNOWN);
        } else if (ContractTerms.shortContract(type, f.contractStart(), f.contractEnd(), f.minContractMonths())) {
            reasons.add(CONTRACT_LT_3M);
        }
        String st = f.employmentStatus();
        if ("TERMINATED".equals(st) || "CANCELLED".equals(st) || "PRE_HIRE".equals(st)
                || f.hireDate() == null || f.hireDate().isAfter(f.asOf())
                || (f.endDate() != null && f.endDate().isBefore(f.asOf()))) {
            reasons.add(NOT_EMPLOYED_AT_FINALISATION);
        }
        if (f.otherEmployerInYear()) {
            reasons.add(OTHER_EMPLOYER_IN_YEAR);
        }
        if ("OTHER".equals(f.otherIncomeDeclaration())) {
            reasons.add(OTHER_INCOME);
        }
        if (f.override()) {
            reasons.removeAll(OVERRIDABLE);
        }
        return new Result(reasons.isEmpty(), List.copyOf(reasons));
    }
}
