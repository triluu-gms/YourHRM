package vn.yourhrm.saas.internal.domain.ops;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

class NoticeRulesTest {

    private static java.time.Instant vn(String t) {
        return LocalDateTime.parse(t).atZone(NoticeRules.VN).toInstant();
    }

    @Test
    void workingDaysSkipWeekends() {
        // Friday 2026-12-11 -> Wednesday 2026-12-16: Mon, Tue, Wed
        assertThat(NoticeRules.workingDaysAhead(vn("2026-12-11T10:00"), vn("2026-12-16T23:00"))).isEqualTo(3);
        assertThat(NoticeRules.workingDaysAhead(vn("2026-12-11T10:00"), vn("2026-12-15T23:00"))).isEqualTo(2);
    }

    @Test
    void maintenanceWindowWarnings() {
        assertThat(NoticeRules.maintenanceWarnings(vn("2026-12-15T22:30"), vn("2026-12-16T02:00"))).isEmpty();
        assertThat(NoticeRules.maintenanceWarnings(vn("2026-12-16T01:00"), vn("2026-12-16T04:00"))).isEmpty();
        assertThat(NoticeRules.maintenanceWarnings(vn("2026-12-15T14:00"), vn("2026-12-15T15:00")))
                .containsExactly(NoticeRules.OUTSIDE_QUIET_HOURS);
        assertThat(NoticeRules.maintenanceWarnings(vn("2026-12-26T23:00"), vn("2026-12-27T01:00")))
                .containsExactly(NoticeRules.PAYROLL_PERIOD);
        assertThat(NoticeRules.maintenanceWarnings(vn("2026-12-04T20:00"), vn("2026-12-05T01:00")))
                .containsExactly(NoticeRules.OUTSIDE_QUIET_HOURS, NoticeRules.PAYROLL_PERIOD);
    }
}
