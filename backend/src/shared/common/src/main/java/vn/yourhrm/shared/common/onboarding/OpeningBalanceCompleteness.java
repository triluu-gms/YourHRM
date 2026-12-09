package vn.yourhrm.shared.common.onboarding;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * SPI of the go-live onboarding (BR-SAAS-089, US-SAAS-063), implemented by Payroll: per employee of the legal entity,
 * the months of the tax year before the go-live month (from the hire month, until the end of the employment) that have
 * no year-to-date opening balance ({@code OB_YTD_PAYROLL}). Any month listed blocks the legal entity's go-live; a
 * January go-live has none. Runs in the caller's {@code TenantContext} without a user permission check.
 */
public interface OpeningBalanceCompleteness {

    /** @param months {@code yyyy-MM} */
    record MissingMonths(String employeeNo, List<String> months) {

        public MissingMonths {
            months = List.copyOf(months);
        }
    }

    List<MissingMonths> missingMonths(UUID legalEntityId, LocalDate goLiveMonth);
}
