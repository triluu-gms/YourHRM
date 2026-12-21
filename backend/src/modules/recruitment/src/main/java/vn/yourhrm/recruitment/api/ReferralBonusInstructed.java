package vn.yourhrm.recruitment.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code rec.ReferralBonusInstructed} v1 (REC-P9, BR-REC-056/057): a referral met its programme's qualifying
 * condition; Payroll pays {@code amount} to the referrer's employment as a variable input under {@code componentCode}
 * (GAP-051: no Payroll consumer yet; the contract is defined here). No candidate data. Payroll answers with
 * {@code pay.ReferralBonusPaid} {referralId, paidOn, payrollRunId}.
 */
public record ReferralBonusInstructed(UUID tenantId, UUID legalEntityId, UUID referralId, UUID referrerEmploymentId,
        String programCode, String componentCode, BigDecimal amount, String currencyCode, LocalDate qualifiedOn)
        implements HireEvent {

    public static final String TYPE = "rec.ReferralBonusInstructed";

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public String aggregateType() {
        return "referral";
    }

    @Override
    public UUID aggregateId() {
        return referralId;
    }

    @Override
    public LocalDate effectiveDate() {
        return qualifiedOn;
    }
}
