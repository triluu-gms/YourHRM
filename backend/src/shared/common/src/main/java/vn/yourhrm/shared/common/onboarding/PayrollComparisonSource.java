package vn.yourhrm.shared.common.onboarding;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * SPI of the pre-go-live payroll comparison (BR-SAAS-073, US-SAAS-069/070), implemented by Payroll: the customer's
 * legacy final payroll as imported ({@code PAY_LEGACY_PAYROLL}, mapped to Payroll element codes) and the results of a
 * COMPARISON run (calculated, never approvable). SaaS builds the variance report. Runs in the caller's
 * {@code TenantContext} without a user permission check.
 */
public interface PayrollComparisonSource {

    record ComparisonRun(UUID runId, String runNo, UUID legalEntityId, LocalDate periodMonth, String runType,
            String status) {
    }

    /** One amount per employee and element ({@code elementCode} null when a legacy item is not mapped). */
    record Amount(String employeeNo, String fullName, String elementCode, String sourceCode, BigDecimal amount) {
    }

    Optional<ComparisonRun> run(UUID runId);

    /** The run's results summed per employee and element (component codes and {@code TOTAL.*}). */
    List<Amount> results(UUID runId);

    /** The legacy payroll lines of the legal entity and month (the latest committed import of each employee). */
    List<Amount> legacy(UUID legalEntityId, LocalDate periodMonth);
}
