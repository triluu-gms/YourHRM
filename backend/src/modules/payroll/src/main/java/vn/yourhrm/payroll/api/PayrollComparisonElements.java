package vn.yourhrm.payroll.api;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Payroll's side of the pre-go-live comparison with the customer's last payroll (US-PAY-108, BR-SAAS-073): the
 * element codes of a COMPARISON run's results and the tenant's mapping of the customer's payroll-register columns to
 * them. SaaS builds the variance report. Evaluated in the current {@code TenantContext} without a user permission
 * check (system-to-system).
 */
public interface PayrollComparisonElements {

    /** Totals ({@code TOTAL.GROSS}, {@code TOTAL.NET} ...), kernel line codes and the tenant's active components. */
    List<String> elementCodes();

    /** Customer column code → Payroll element code for the legal entity (tenant default when not overridden). */
    Map<String, String> mapping(UUID legalEntityId);
}
