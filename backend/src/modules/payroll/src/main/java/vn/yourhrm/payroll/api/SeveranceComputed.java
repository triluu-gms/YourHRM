package vn.yourhrm.payroll.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code pay.SeveranceComputed} (IF-PAY-P-10, US-PAY-088): Payroll computed the severance / job-loss service time of a
 * leaver from People's service periods, the periods already compensated and the unemployment-insurance months of its
 * SI history (opening balances included). No amounts (D7): the amount is on the final settlement.
 *
 * @param kind          SEVERANCE, JOB_LOSS or NONE
 * @param serviceMonths months of WORKED and RECOGNISED_PRIOR periods
 * @param paidMonths    months already compensated (PAID_SEVERANCE / PAID_JOB_LOSS)
 * @param uiMonths      months of unemployment-insurance contribution
 * @param countedYears  the years the allowance is paid for
 */
public record SeveranceComputed(UUID tenantId, UUID legalEntityId, UUID settlementId, UUID employmentId,
        UUID personId, LocalDate terminationDate, String kind, BigDecimal serviceMonths, BigDecimal paidMonths,
        BigDecimal uiMonths, BigDecimal countedYears) implements PayrollEvent {

    public static final String TYPE = "pay.SeveranceComputed";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "final_settlement";
    }

    @Override
    public UUID aggregateId() {
        return settlementId;
    }

    @Override
    public LocalDate effectiveDate() {
        return terminationDate;
    }
}
