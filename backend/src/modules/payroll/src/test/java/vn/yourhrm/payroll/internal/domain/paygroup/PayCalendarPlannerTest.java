package vn.yourhrm.payroll.internal.domain.paygroup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.paygroup.PayCalendarPlanner.PlannedPeriod;
import vn.yourhrm.payroll.internal.domain.paygroup.PayCalendarPlanner.WorkingDays;
import vn.yourhrm.shared.common.error.ApiException;

/** US-PAY-018/019/020: pay group rules and the periods of a calendar year. */
class PayCalendarPlannerTest {

    static final UUID LE = UUID.fromString("018f0000-0000-7000-8000-000000000001");

    /** Monday-Friday, with 2027-01-01 (New Year) and 2027-02-08..10 as holidays. */
    static final Set<LocalDate> HOLIDAYS = Set.of(LocalDate.of(2027, 1, 1), LocalDate.of(2027, 2, 8),
            LocalDate.of(2027, 2, 9), LocalDate.of(2027, 2, 10));
    static final WorkingDays WD = d -> d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY
            && !HOLIDAYS.contains(d);

    static PayGroupSpec.Input input(Integer startDay, Integer attCut, Integer otCut, int payDay, int offset) {
        return new PayGroupSpec.Input("VP_HN", "Văn phòng Hà Nội", null, LE, null, startDay, attCut, otCut, payDay,
                offset, null, null, "FIXED_DAYS", new BigDecimal("26"), null, null, null, null);
    }

    @Nested
    class Periods {

        @Test
        void calendarMonthPeriodsAreContiguousAndPaidNextMonth() {
            PayGroupSpec g = PayGroupSpec.of(input(1, null, null, 5, 1));
            List<PlannedPeriod> year = PayCalendarPlanner.year(g, 2027, WD);
            assertThat(year).hasSize(12);
            PlannedPeriod jan = year.getFirst();
            assertThat(jan.periodMonth()).isEqualTo("2027-01-01");
            assertThat(jan.periodStart()).isEqualTo("2027-01-01");
            assertThat(jan.periodEnd()).isEqualTo("2027-01-31");
            assertThat(jan.attendanceCutoffDate()).isEqualTo(jan.periodEnd());
            assertThat(jan.otPeriodStart()).isEqualTo(jan.periodStart());
            assertThat(jan.otPeriodEnd()).isEqualTo(jan.periodEnd());
            // Sun 31/01 + 2 working days = Tue 02/02; + 5 = Fri 05/02
            assertThat(jan.attCloseDeadline()).isEqualTo("2027-02-02");
            assertThat(jan.approvalDeadline()).isEqualTo("2027-02-05");
            assertThat(jan.payDate()).isEqualTo("2027-02-05");
            assertThat(jan.warnings()).isEmpty();
            for (int i = 1; i < 12; i++) {
                assertThat(year.get(i).periodStart()).isEqualTo(year.get(i - 1).periodEnd().plusDays(1));
            }
            assertThat(year.get(1).periodEnd()).isEqualTo("2027-02-28");
        }

        @Test
        void nonCalendarCutOff26To25IsLabelledByTheMonthItEndsIn() {
            PayGroupSpec g = PayGroupSpec.of(input(26, null, null, 5, 1));
            PlannedPeriod jan = PayCalendarPlanner.period(g, YearMonth.of(2027, 1), WD);
            assertThat(jan.periodStart()).isEqualTo("2026-12-26");
            assertThat(jan.periodEnd()).isEqualTo("2027-01-25");
            PlannedPeriod mar = PayCalendarPlanner.period(g, YearMonth.of(2027, 3), WD);
            assertThat(mar.periodStart()).isEqualTo("2027-02-26");
            assertThat(mar.periodEnd()).isEqualTo("2027-03-25");
        }

        @Test
        void deadlinesSkipWeekendsAndHolidays() {
            PayGroupSpec g = PayGroupSpec.of(input(1, null, null, 15, 1));
            // January 2027 ends Sunday 31/01; February: ends Sun 28/02. Holidays 08-10/02 delay a period ending 05/02
            PayGroupSpec g5 = PayGroupSpec.of(input(6, null, null, 20, 1));
            PlannedPeriod feb = PayCalendarPlanner.period(g5, YearMonth.of(2027, 2), WD);
            assertThat(feb.periodEnd()).isEqualTo("2027-02-05");
            // Fri 05/02 + 2 working days: Mon 08..Wed 10 are holidays -> Thu 11, Fri 12
            assertThat(feb.attCloseDeadline()).isEqualTo("2027-02-12");
            assertThat(PayCalendarPlanner.period(g, YearMonth.of(2027, 1), WD).attCloseDeadline())
                    .isEqualTo("2027-02-02");
        }

        @Test
        void separateOtCutOffRunsFromThePreviousCutOff() {
            PayGroupSpec g = PayGroupSpec.of(input(1, 25, 20, 10, 1));
            PlannedPeriod mar = PayCalendarPlanner.period(g, YearMonth.of(2027, 3), WD);
            assertThat(mar.attendanceCutoffDate()).isEqualTo("2027-03-25");
            assertThat(mar.otPeriodStart()).isEqualTo("2027-02-21");
            assertThat(mar.otPeriodEnd()).isEqualTo("2027-03-20");
        }

        @Test
        void payDayIsClampedToTheMonthAndSameMonthPayWarnsBeforeApproval() {
            PayGroupSpec g = PayGroupSpec.of(input(1, null, null, 31, 0));
            PlannedPeriod feb = PayCalendarPlanner.period(g, YearMonth.of(2027, 2), WD);
            assertThat(feb.payDate()).isEqualTo("2027-02-28");
            assertThat(feb.warnings()).containsExactlyInAnyOrder(PayCalendarPlanner.PAY_DATE_BEFORE_APPROVAL,
                    PayCalendarPlanner.PAY_DATE_NOT_WORKING_DAY);
        }

        @Test
        void methodIsCopiedOntoEveryPeriod() {
            PayGroupSpec g = PayGroupSpec.of(new PayGroupSpec.Input("NM", "Nhà máy", null, LE, null, null, null,
                    null, 10, null, null, null, "SCHEDULE_DAYS", null, null, null, null, null));
            assertThat(PayCalendarPlanner.year(g, 2027, WD)).allSatisfy(p -> {
                assertThat(p.stdDayMethod()).isEqualTo(StdDayMethod.SCHEDULE_DAYS);
                assertThat(p.stdDayValue()).isNull();
            });
        }

        @Test
        void zeroWorkingDayOffsetIsThePeriodEnd() {
            assertThat(PayCalendarPlanner.plusWorkingDays(LocalDate.of(2027, 1, 31), 0, WD)).isEqualTo("2027-01-31");
        }
    }

    @Nested
    class Rules {

        @Test
        void defaultsAreMonthlyStartDay1Offsets2And5() {
            PayGroupSpec g = PayGroupSpec.of(input(null, null, null, 5, 1));
            assertThat(g.frequency()).isEqualTo("MONTHLY");
            assertThat(g.periodStartDay()).isEqualTo(1);
            assertThat(g.attCloseOffsetWd()).isEqualTo(2);
            assertThat(g.approvalOffsetWd()).isEqualTo(5);
            assertThat(g.stdDayValue()).isEqualByComparingTo("26");
        }

        @Test
        void semiMonthlyIsPhase2() {
            assertThatThrownBy(() -> PayGroupSpec.of(new PayGroupSpec.Input("A1", "A", null, LE, "SEMI_MONTHLY",
                    null, null, null, 5, null, null, null, null, null, null, null, null, null)))
                    .isInstanceOf(ApiException.class).extracting("code").isEqualTo("frequency-not-supported");
        }

        @Test
        void startDayAbove28IsRefused() {
            assertThatThrownBy(() -> PayGroupSpec.of(input(29, null, null, 5, 1)))
                    .extracting("code").isEqualTo("invalid-period-start-day");
        }

        @Test
        void approvalMustComeAfterTheAttendanceClose() {
            assertThatThrownBy(() -> PayGroupSpec.of(new PayGroupSpec.Input("A1", "A", null, LE, null, null, null,
                    null, 5, null, 3, 3, null, null, null, null, null, null)))
                    .extracting("code").isEqualTo("approval-before-attendance-close");
        }

        @Test
        void fixedMethodsNeedAValueOthersRefuseOne() {
            assertThatThrownBy(() -> StdDayMethod.FIXED_HOURS.value(null)).extracting("code")
                    .isEqualTo("std-day-value-required");
            assertThatThrownBy(() -> StdDayMethod.CALENDAR_DAYS.value(BigDecimal.TEN)).extracting("code")
                    .isEqualTo("std-day-value-not-allowed");
            assertThatThrownBy(() -> StdDayMethod.FIXED_DAYS.value(new BigDecimal("32"))).extracting("code")
                    .isEqualTo("std-day-value-out-of-range");
            assertThat(StdDayMethod.FIXED_HOURS.value(new BigDecimal("208"))).isEqualByComparingTo("208.00");
            assertThatThrownBy(() -> StdDayMethod.parse("WORK_DAYS")).extracting("code")
                    .isEqualTo("invalid-std-day-method");
        }

        @Test
        void structureIsLegalEntityFrequencyAndStartDay() {
            PayGroupSpec a = PayGroupSpec.of(input(26, null, null, 5, 1));
            assertThat(a.sameStructure(PayGroupSpec.of(input(26, 20, 20, 10, 0)))).isTrue();
            assertThat(a.sameStructure(PayGroupSpec.of(input(1, null, null, 5, 1)))).isFalse();
        }
    }
}
