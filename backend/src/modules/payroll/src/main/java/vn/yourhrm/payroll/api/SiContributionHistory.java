package vn.yourhrm.payroll.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Read API of Payroll's SI contribution history (IF-PAY-P-08, US-PAY-064; gap §5 #20: Payroll is its single owner,
 * pre-go-live months included): People shows the SI book, T&amp;A reads the years of contribution (ATT-C-20).
 * Evaluated in the current {@code TenantContext} without a user permission check (system-to-system); amounts are
 * returned only by {@link #months}, which callers expose under their own compensation permission.
 */
public interface SiContributionHistory {

    /**
     * Contribution time of a person up to {@code asOf} (inclusive month), every employer of the tenant and the
     * pre-go-live months loaded as opening balances. A month counts once per type, whatever the number of
     * employments.
     *
     * @param siMonths     months of BHXH contributed or exempt (maternity months count)
     * @param uiMonths     months of BHTN contributed
     * @param siYears      {@code siMonths / 12}, two decimals
     */
    record Years(UUID personId, LocalDate asOf, int siMonths, int uiMonths, BigDecimal siYears) {
    }

    /**
     * The current row of one month and type.
     *
     * @param source  RUN, OPENING or ADJUSTMENT
     * @param status  CONTRIBUTE, EXEMPT, NO_CONTRIBUTION or NOT_PARTICIPATING
     */
    record Month(UUID id, int version, UUID employmentId, UUID legalEntityId, String siUnitCode,
            LocalDate contributionMonth, String insuranceType, String source, String status, String exemptionReasonCode, BigDecimal basisAmount,
            BigDecimal eeRate, BigDecimal erRate, BigDecimal eeAmount, BigDecimal erAmount) {
    }

    Years years(UUID personId, LocalDate asOf);

    /** The current rows of an employment, by month then type. */
    List<Month> months(UUID employmentId);
}
