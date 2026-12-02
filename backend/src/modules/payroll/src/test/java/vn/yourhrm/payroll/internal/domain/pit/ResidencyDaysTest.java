package vn.yourhrm.payroll.internal.domain.pit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.pit.ResidencyDays.Result;
import vn.yourhrm.payroll.internal.domain.pit.ResidencyDays.Stay;

class ResidencyDaysTest {

    private static LocalDate d(String s) {
        return LocalDate.parse(s);
    }

    @Test
    void arrivalAndDepartureDayCountAsOneDay() {
        // 1 Jan .. 2 Jul: 183 calendar days, 182 counted -> not resident
        Result r = ResidencyDays.check(List.of(new Stay(d("2027-01-01"), d("2027-07-02"))), 2027, d("2027-12-31"), 183);
        assertThat(r.daysInCalendarYear()).isEqualTo(182);
        assertThat(r.residency()).isEqualTo("NON_RESIDENT");
        assertThat(r.basis()).isEqualTo("NOT_MET");
        // one more day makes 183
        r = ResidencyDays.check(List.of(new Stay(d("2027-01-01"), d("2027-07-03"))), 2027, d("2027-12-31"), 183);
        assertThat(r.daysInCalendarYear()).isEqualTo(183);
        assertThat(r.residency()).isEqualTo("RESIDENT");
        assertThat(r.basis()).isEqualTo("DAYS_183");
        // a same-day visit is one day
        assertThat(ResidencyDays.days(List.of(new Stay(d("2027-03-05"), d("2027-03-05"))), d("2027-01-01"),
                d("2027-12-31"), d("2027-12-31"))).isEqualTo(1);
    }

    @Test
    void severalStaysAddUp() {
        List<Stay> stays = List.of(new Stay(d("2027-01-10"), d("2027-03-10")), // 59
                new Stay(d("2027-04-01"), d("2027-06-30")), // 90
                new Stay(d("2027-09-01"), null)); // open: Sep 1 .. Oct 4 = 34
        Result r = ResidencyDays.check(stays, 2027, d("2027-10-04"), 183);
        assertThat(r.daysInCalendarYear()).isEqualTo(59 + 90 + 34);
        assertThat(r.residency()).isEqualTo("RESIDENT");
    }

    @Test
    void theFirstYearAlsoUsesTwelveMonthsFromTheFirstArrival() {
        List<Stay> stays = List.of(new Stay(d("2027-09-01"), null));
        Result first = ResidencyDays.check(stays, 2027, d("2028-03-15"), 183);
        assertThat(first.daysInCalendarYear()).isEqualTo(122); // Sep 1 .. Dec 31
        assertThat(first.windowStart()).isEqualTo(d("2027-09-01"));
        assertThat(first.daysInWindow()).isEqualTo(197); // Sep 1 2027 .. Mar 15 2028
        assertThat(first.residency()).isEqualTo("RESIDENT");
        assertThat(first.basis()).isEqualTo("MONTHS_12");
        // from the second year, the calendar year only
        Result second = ResidencyDays.check(stays, 2028, d("2028-03-15"), 183);
        assertThat(second.windowStart()).isNull();
        assertThat(second.daysInWindow()).isNull();
        assertThat(second.daysInCalendarYear()).isEqualTo(75);
        assertThat(second.residency()).isEqualTo("NON_RESIDENT");
    }

    @Test
    void aStayAcrossTheYearEndCountsOnlyItsDaysInTheYear() {
        List<Stay> stays = List.of(new Stay(d("2026-12-01"), d("2027-01-10")));
        assertThat(ResidencyDays.check(stays, 2027, d("2027-12-31"), 183).daysInCalendarYear()).isEqualTo(10);
        assertThat(ResidencyDays.check(stays, 2026, d("2027-12-31"), 183).daysInCalendarYear()).isEqualTo(31);
        // nothing before as-of
        assertThat(ResidencyDays.check(List.of(), 2027, d("2027-12-31"), 183).residency()).isEqualTo("NON_RESIDENT");
    }
}
