package vn.yourhrm.shared.common.onboarding;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * SPI of the go-live onboarding (BR-SAAS-072/088/089, US-SAAS-063/066), implemented by SaaS and called by Payroll
 * before a REGULAR run is submitted: a legal entity with a cut-over plan goes live only with a signed-off
 * reconciliation (which needs every pre-go-live month of the tax year, no unexplained difference and two signatures),
 * and its regular payroll starts in the go-live month. Without a plan nothing is blocked. Runs in the caller's
 * {@code TenantContext}.
 */
public interface GoLiveReadiness {

    /** Why the REGULAR run of {@code periodMonth} may not be submitted yet; empty = allowed. */
    Optional<String> regularRunBlocker(UUID legalEntityId, LocalDate periodMonth);
}
