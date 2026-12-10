package vn.yourhrm.shared.common.onboarding;

import java.time.LocalDate;
import java.util.UUID;

/**
 * SPI of the go-live onboarding (BR-SAAS-070/071/088, US-SAAS-061/067), implemented by SaaS and called by Core's import
 * engine before an OPENING_BALANCE job is created and before it is committed. When the legal entity has a cut-over
 * plan, the gate refuses (throws {@code ApiException}, 409/422) a load that is out of the P9 order (org →
 * OB_EMPLOYEE_MASTER → salary history → OB_SI_HISTORY → OB_YTD_PAYROLL → OB_LEAVE_BALANCE → OB_LOAN), whose
 * {@code as_of_date} is not the plan's go-live date, or that comes after the plan's lock. Without a plan nothing is
 * checked here (the owner modules' own checks still apply). Runs in the caller's {@code TenantContext}.
 */
public interface OpeningBalanceLoadGate {

    /** @param stage {@code CREATE} or {@code COMMIT} */
    void check(String stage, UUID legalEntityId, String importType, LocalDate asOfDate);
}
