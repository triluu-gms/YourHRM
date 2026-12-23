package vn.yourhrm.attendance.api;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * Years of SI (BHXH) contribution of a person, for the SI sick-leave entitlement of BR-ATT-064 (ATT-C-20, IF-PAY-P-08).
 * Payroll owns the contribution history (gap §5 #20) and implements this SPI on top of its own published API, since
 * T&amp;A cannot depend on Payroll (Payroll consumes T&amp;A). Evaluated in the current {@code TenantContext} without a
 * user permission check (system-to-system). No implementation = the entitlement is unknown and only the days used are
 * shown.
 */
public interface SiContributionYearsSource {

    /** Years of BHXH contribution up to {@code asOf} (inclusive month), empty when unknown. */
    Optional<BigDecimal> siYears(UUID personId, LocalDate asOf);
}
