package vn.yourhrm.recruitment.internal.offer;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Port to Payroll's gross&harr;net simulation for an offer (C17, IF-PAY-P-15, BR-REC-042). Payroll is the only
 * calculator: Recruitment never computes PIT or insurance. The bean is {@link PayrollOfferSimulator} (Payroll's
 * stateless {@code PayCostEstimates}, P2C); {@code yhrm.recruitment.offer-simulator=stub} selects the placeholder
 * {@link StubOfferSimulator} (D-rec-dev3-09).
 */
public interface OfferSimulator {

    record Request(UUID legalEntityId, UUID workLocationId, LocalDate effectiveDate, String salaryBasis,
            BigDecimal baseSalaryAmount, BigDecimal agreedNetAmount) {
    }

    /**
     * The estimates (null when the engine cannot give one) and the stamp of the parameters used: the legal pack, the
     * override version (0 = none), the date they were resolved for and the engine release. {@code available = false}
     * means the estimates are placeholders and the offer carries a warning.
     */
    record Result(BigDecimal grossEstimate, BigDecimal netEstimate, BigDecimal employeeInsuranceEstimate,
            BigDecimal pitEstimate, BigDecimal employerCostEstimate, UUID legalPackId, int overrideVersion,
            LocalDate effectiveDate, String engineVersion, boolean available) {
    }

    Result simulate(Request request);
}
