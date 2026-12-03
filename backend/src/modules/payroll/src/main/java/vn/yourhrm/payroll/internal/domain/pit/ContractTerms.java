package vn.yourhrm.payroll.internal.domain.pit;

import java.time.LocalDate;

/** Labour-contract term rules shared by PIT withholding (BR-PAY-054) and finalisation eligibility (BR-PAY-058). */
public final class ContractTerms {

    private ContractTerms() {
    }

    /**
     * No labour contract of at least {@code minMonths}: a service contract, a separate probation contract, or a
     * contract whose term (end inclusive) is shorter. An indefinite contract, or one without both dates, is not short.
     * {@code [verify-legal]}
     */
    public static boolean shortContract(String contractTypeCode, LocalDate startDate, LocalDate endDate,
            int minMonths) {
        if ("SERVICE".equals(contractTypeCode) || "PROBATION".equals(contractTypeCode)) {
            return true;
        }
        if ("INDEFINITE".equals(contractTypeCode) || startDate == null || endDate == null) {
            return false;
        }
        return startDate.plusMonths(minMonths).isAfter(endDate.plusDays(1));
    }
}
