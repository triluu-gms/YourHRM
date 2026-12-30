package vn.yourhrm.payroll.internal.application.si;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.api.SiContributionYearsSource;
import vn.yourhrm.payroll.api.SiContributionHistory;

/**
 * Feeds T&amp;A's SI sick-leave entitlement (BR-ATT-064, ATT-C-20) with the years of BHXH contribution from Payroll's
 * history (IF-PAY-P-08). A person without any contribution month is "unknown" rather than 0 years, so T&amp;A does not
 * show the lowest tier for someone whose history was never loaded.
 */
@Component
class AttendanceSiYears implements SiContributionYearsSource {

    private final SiContributionHistory history;

    AttendanceSiYears(SiContributionHistory history) {
        this.history = history;
    }

    @Override
    public Optional<BigDecimal> siYears(UUID personId, LocalDate asOf) {
        SiContributionHistory.Years y = history.years(personId, asOf);
        return y == null || y.siMonths() <= 0 ? Optional.empty() : Optional.of(y.siYears());
    }
}
