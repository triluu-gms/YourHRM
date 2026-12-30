package vn.yourhrm.payroll.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Pay cost estimate (IF-PAY-P-15, BR-PAY-124, Phase 2): the gross, net, employee insurance, PIT and employer cost of a
 * hypothetical monthly salary, from the payroll kernel and the legal parameters in force. Stateless: no employee,
 * no storage. Consumers: Recruitment (offer, {@code OfferSimulator}), People (what-if of a pay change). Always on
 * (R2-18): it does not need a payroll subscription. Runs for the tenant of the current {@code TenantContext}; the
 * caller authorised its own action (no user permission check here; the REST endpoint checks
 * {@code pay.estimate.run}).
 */
public interface PayCostEstimates {

    /**
     * @param basis          GROSS (amount = monthly gross base) or NET (amount = agreed monthly net)
     * @param amount         VND per month, positive
     * @param allowances     fixed monthly allowances on top of the base (taxable, in the SI salary when
     *                       {@code inSiSalary}); for NET, guaranteed net like the base (fixed Phase 1 net scope)
     * @param siSalary       declared SI salary, null = base + SI allowances
     * @param legalEntityId  legal parameters / overrides and KPCĐ of this legal entity; null = tenant level
     * @param locationId     workplace, for the minimum-wage region; ignored when {@code region} is given
     * @param region         minimum-wage region I..IV; null = from the location, else the legal entity
     * @param taxResidency   RESIDENT (default) or NON_RESIDENT
     * @param dependants     registered PIT dependants
     * @param insured        participates in compulsory SI/HI/UI (default true)
     * @param tradeUnion     the legal entity pays KPCĐ (null = true)
     * @param asOf           the month the estimate is for (legal values in force then); null = today
     */
    record Request(String basis, BigDecimal amount, List<Allowance> allowances, BigDecimal siSalary,
            UUID legalEntityId, UUID locationId, String region, String taxResidency, Integer dependants,
            Boolean insured, Boolean tradeUnion, LocalDate asOf) {
    }

    record Allowance(String code, BigDecimal amount, boolean inSiSalary) {
    }

    /**
     * @param employerCost     gross + employer insurance (SI/HI/UI/TNLĐ-BNN) + KPCĐ
     * @param employerPit      for NET: the PIT the employer bears through the gross-up
     * @param legalPackId      the pack of the PIT schedule used (null when unknown)
     * @param legalPackVersion its version (0 when unknown)
     * @param engineVersion    the kernel release
     */
    record Estimate(String basis, BigDecimal gross, BigDecimal net, BigDecimal employeeInsurance, BigDecimal pit,
            BigDecimal employerInsurance, BigDecimal tradeUnionFee, BigDecimal employerCost, BigDecimal employerPit,
            String region, LocalDate asOf, UUID legalPackId, long legalPackVersion, String engineVersion,
            List<Line> lines, List<String> warnings) {
    }

    /** A line of the estimate: kernel code, kind (EARNING, EMPLOYEE_CONTRIBUTION ...), amount in VND. */
    record Line(String code, String name, String kind, BigDecimal amount) {
    }

    /**
     * @throws IllegalArgumentException never; invalid input is an {@code ApiException} 422 (code
     *                                  {@code invalid-estimate-request}, {@code region-unknown}, or a legal
     *                                  parameter missing {@code legal-parameter-missing})
     */
    Estimate estimate(Request request);
}
