package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.internal.domain.schedule.ShiftLayout;
import vn.yourhrm.attendance.internal.domain.timesheet.DayCalculator;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.Code;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.CodeQty;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.DayInput;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.DayResult;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.Leave;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.Punch;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.Shift;
import vn.yourhrm.attendance.internal.domain.timesheet.PunchAttachment;

/** The daily calculation matrix (BR-ATT-030..035, 039; US-ATT-023..029). */
class DayCalculatorTest {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    static final LocalDate D = LocalDate.of(2026, 10, 12); // a Monday

    /** 08:00-17:00, unpaid lunch 12:00-13:00, grace 5 / 5, 8h, value 1. */
    static Shift office(String rounding) {
        return new Shift(UUID.randomUUID(), new ShiftLayout(LocalTime.of(8, 0), LocalTime.of(17, 0),
                List.of(new ShiftLayout.Break(LocalTime.of(12, 0), LocalTime.of(13, 0), 60, false, false))), 5, 5,
                rounding, 120, 240, null, null, new BigDecimal("8"), BigDecimal.ONE, null);
    }

    static Shift night() {
        return new Shift(UUID.randomUUID(), new ShiftLayout(LocalTime.of(22, 0), LocalTime.of(6, 0), List.of()), 0,
                0, null, 120, 240, null, null, new BigDecimal("8"), BigDecimal.ONE, "NIGHT");
    }

    static Punch at(LocalDate d, String hhmm, String dir) {
        return new Punch(UUID.randomUUID(), LocalDateTime.of(d, LocalTime.parse(hhmm)).atZone(VN).toInstant(), dir,
                "RAW");
    }

    static DayInput input(String dayType, Shift shift, List<Punch> punches, List<Leave> leaves, String mode,
            int protectedMin) {
        return new DayInput(D, VN, "EMPLOYED", dayType, true, shift, punches, leaves, null, false, mode,
                LocalTime.of(22, 0), LocalTime.of(6, 0), protectedMin);
    }

    static DayResult work(Punch... punches) {
        return DayCalculator.compute(input("WORKDAY", office(null), List.of(punches), List.of(), "FIRST_LAST", 0));
    }

    static List<String> codes(DayResult r) {
        return r.codes().stream().map(c -> c.code() + ":" + c.qty().stripTrailingZeros().toPlainString()).toList();
    }

    @Test
    void aFullDayWithinGraceIsPresentAndTheTimeOutsideTheShiftIsAnOtCandidate() {
        DayResult r = work(at(D, "07:55", "IN"), at(D, "17:02", "OUT"));
        assertThat(r.dayStatus()).isEqualTo("PRESENT");
        assertThat(codes(r)).containsExactly("X:1");
        assertThat(r.workedHours()).isEqualByComparingTo("8.00");
        assertThat(r.lateMin()).isZero();
        assertThat(r.earlyMin()).isZero();
        assertThat(r.otCandidateMin()).isEqualTo(7);
        assertThat(r.otSpans()).hasSize(2);
        assertThat(r.absentHours()).isEqualByComparingTo("0");
        assertThat(r.exceptions()).isEmpty();
    }

    @Test
    void lateArrivalBelowTheFullDayMinimumGivesHalfADayAndALateException() {
        DayResult r = work(at(D, "08:20", "IN"), at(D, "17:00", "OUT"));
        assertThat(r.lateMin()).isEqualTo(20);
        assertThat(r.workedHours()).isEqualByComparingTo("7.67");
        assertThat(codes(r)).containsExactly("X:0.5", "V:0.5");
        assertThat(r.dayStatus()).isEqualTo("PARTIAL");
        assertThat(r.exceptions()).containsExactly("LATE");
        assertThat(r.blocking()).isFalse();
    }

    @Test
    void aSinglePunchIsIncompleteAndNoPunchIsAnAbsence() {
        DayResult one = work(at(D, "08:00", "IN"));
        assertThat(one.dayStatus()).isEqualTo("INCOMPLETE");
        assertThat(one.exceptions()).containsExactly("MISSING_OUT");
        assertThat(one.blocking()).isTrue();
        DayResult none = work();
        assertThat(none.dayStatus()).isEqualTo("ABSENT");
        assertThat(codes(none)).containsExactly("V:1");
        assertThat(none.absentHours()).isEqualByComparingTo("8.00");
        assertThat(none.exceptions()).containsExactly("ABSENT_NO_CODE");
        assertThat(none.blocking()).isTrue();
    }

    @Test
    void pairingModesReadThePunchesDifferently() {
        List<Punch> four = List.of(at(D, "08:00", "IN"), at(D, "11:00", "OUT"), at(D, "13:00", "IN"),
                at(D, "17:00", "OUT"));
        DayResult firstLast = DayCalculator.compute(input("WORKDAY", office(null), four, List.of(), "FIRST_LAST", 0));
        DayResult allPairs = DayCalculator.compute(input("WORKDAY", office(null), four, List.of(), "ALL_PAIRS", 0));
        assertThat(firstLast.workedHours()).isEqualByComparingTo("8.00");
        assertThat(allPairs.workedHours()).isEqualByComparingTo("7.00"); // 11:00-12:00 not present
        List<Punch> twoIns = List.of(at(D, "08:00", "IN"), at(D, "08:05", "IN"), at(D, "17:00", "OUT"));
        DayResult byDirection = DayCalculator.compute(input("WORKDAY", office(null), twoIns, List.of(),
                "BY_DIRECTION", 0));
        assertThat(byDirection.exceptions()).contains("MISSING_OUT");
    }

    @Test
    void restDaysAndHolidaysCarryNoNormalWorkAndOnlyOtCandidates() {
        DayResult rest = DayCalculator.compute(input("REST_DAY", null, List.of(at(D, "09:00", "IN"),
                at(D, "11:00", "OUT")), List.of(), "FIRST_LAST", 0));
        assertThat(rest.dayStatus()).isEqualTo("REST");
        assertThat(rest.codes()).isEmpty();
        assertThat(rest.otCandidateMin()).isEqualTo(120);
        DayResult holiday = DayCalculator.compute(input("PUBLIC_HOLIDAY", office(null), List.of(), List.of(),
                "FIRST_LAST", 0));
        assertThat(holiday.dayStatus()).isEqualTo("HOLIDAY");
        assertThat(codes(holiday)).containsExactly("L:1");
        DayResult substitute = DayCalculator.compute(input("SUBSTITUTE_HOLIDAY", office(null), List.of(), List.of(),
                "FIRST_LAST", 0));
        assertThat(codes(substitute)).containsExactly("NB:1");
    }

    @Test
    void aHalfDayLeaveAndAHalfDayOfWorkMakeAFullDayOfTwoCodes() {
        Code p = new Code("P", "LEAVE", false);
        DayResult r = DayCalculator.compute(input("WORKDAY", office(null), List.of(at(D, "13:00", "IN"),
                at(D, "17:00", "OUT")), List.of(new Leave(p, "AM")), "FIRST_LAST", 0));
        assertThat(codes(r)).containsExactlyInAnyOrder("P:0.5", "X:0.5");
        assertThat(r.dayStatus()).isEqualTo("PRESENT");
        DayResult full = DayCalculator.compute(input("WORKDAY", office(null), List.of(), List.of(new Leave(p, "FULL")),
                "FIRST_LAST", 0));
        assertThat(full.dayStatus()).isEqualTo("ON_LEAVE");
        assertThat(codes(full)).containsExactly("P:1");
        assertThat(full.exceptions()).isEmpty();
    }

    static Leave hours(Code c, String from, String to) {
        return new Leave(c, "HOURS", LocalTime.parse(from), LocalTime.parse(to));
    }

    static DayResult hourly(List<Leave> leaves, Punch... punches) {
        return DayCalculator.compute(input("WORKDAY", office(null), List.of(punches), leaves, "FIRST_LAST", 0));
    }

    @Test
    void hourlyLeaveCarriesItsCodeAndHoursAndTheRestOfTheShiftIsWorkedOrAbsent() {
        Code p = new Code("P", "LEAVE", false);
        // 2h at the start of the shift, then worked: P 0.25 (2h) + X 0.75, not late
        DayResult r = hourly(List.of(hours(p, "08:00", "10:00")), at(D, "10:00", "IN"), at(D, "17:00", "OUT"));
        assertThat(codes(r)).containsExactly("X:0.75", "P:0.25");
        assertThat(r.codes().stream().filter(c -> c.code().equals("P")).findFirst().orElseThrow().hours())
                .isEqualByComparingTo("2");
        assertThat(r.codes().stream().filter(c -> c.code().equals("X")).findFirst().orElseThrow().hours()).isNull();
        assertThat(r.dayStatus()).isEqualTo("PRESENT");
        assertThat(r.lateMin()).isZero();
        assertThat(r.workedHours()).isEqualByComparingTo("6.00");
        assertThat(r.absentHours()).isEqualByComparingTo("0");
        assertThat(r.dayValue()).isEqualByComparingTo("0.75");
        assertThat(r.exceptions()).isEmpty();
        // no punches: the rest is absent, as on a half day of leave (no blocking "absent without code")
        DayResult none = hourly(List.of(hours(p, "08:00", "10:00")));
        assertThat(codes(none)).containsExactly("V:0.75", "P:0.25");
        assertThat(none.dayStatus()).isEqualTo("PARTIAL");
        assertThat(none.absentHours()).isEqualByComparingTo("6.00");
        assertThat(none.exceptions()).isEmpty();
        assertThat(none.blocking()).isFalse();
        // 2h at the end: leaving at 15:00 is not early
        DayResult end = hourly(List.of(hours(p, "15:00", "17:00")), at(D, "07:58", "IN"), at(D, "15:00", "OUT"));
        assertThat(codes(end)).containsExactly("X:0.75", "P:0.25");
        assertThat(end.earlyMin()).isZero();
        // in the middle: presence during the leave hours is not work
        DayResult mid = hourly(List.of(hours(p, "10:00", "11:00")), at(D, "08:00", "IN"), at(D, "17:00", "OUT"));
        assertThat(codes(mid)).containsExactly("X:0.875", "P:0.125");
        assertThat(mid.workedHours()).isEqualByComparingTo("7.00");
    }

    @Test
    void hourlyLeaveSkipsUnpaidBreaksAndMovesTheExpectedArrivalPastThem() {
        Code p = new Code("P", "LEAVE", false);
        // 11:00-14:00 holds the 12:00-13:00 unpaid lunch: 2h of leave
        DayResult lunch = hourly(List.of(hours(p, "11:00", "14:00")), at(D, "08:00", "IN"), at(D, "17:00", "OUT"));
        assertThat(codes(lunch)).containsExactly("X:0.75", "P:0.25");
        assertThat(lunch.codes().get(1).hours()).isEqualByComparingTo("2");
        // the whole morning on leave: arriving after lunch is on time
        DayResult morning = hourly(List.of(hours(p, "08:00", "12:00")), at(D, "13:00", "IN"), at(D, "17:00", "OUT"));
        assertThat(codes(morning)).containsExactlyInAnyOrder("X:0.5", "P:0.5");
        assertThat(morning.lateMin()).isZero();
        assertThat(morning.dayStatus()).isEqualTo("PRESENT");
        // the leave hours cover the whole shift: a day on leave
        DayResult all = hourly(List.of(hours(p, "08:00", "17:00")));
        assertThat(all.dayStatus()).isEqualTo("ON_LEAVE");
        assertThat(codes(all)).containsExactly("P:1");
        assertThat(all.codes().getFirst().hours()).isEqualByComparingTo("8");
    }

    @Test
    void lateAfterHourlyLeaveIsWorkedProRataAndTheShortfallIsAbsent() {
        Code p = new Code("P", "LEAVE", false);
        DayResult r = hourly(List.of(hours(p, "08:00", "10:00")), at(D, "10:30", "IN"), at(D, "17:00", "OUT"));
        assertThat(r.lateMin()).isEqualTo(30);
        assertThat(r.exceptions()).containsExactly("LATE");
        assertThat(r.workedHours()).isEqualByComparingTo("5.50");
        // 330 of 480 minutes worked = 0.6875 day; 0.0625 day not covered
        assertThat(codes(r)).containsExactly("X:0.6875", "P:0.25", "V:0.0625");
        assertThat(r.dayStatus()).isEqualTo("PARTIAL");
        assertThat(r.absentHours()).isEqualByComparingTo("0.50");
    }

    @Test
    void hourlyLeaveOnASuspendedDayARestDayOrAHolidayHasNoEffect() {
        Code p = new Code("P", "LEAVE", false);
        List<Leave> leave = List.of(hours(p, "08:00", "10:00"));
        DayResult suspended = DayCalculator.compute(new DayInput(D, VN, "SUSPENDED", "WORKDAY", false, office(null),
                List.of(), leave, null, false, "FIRST_LAST", null, null, 0));
        assertThat(codes(suspended)).containsExactly("TH:1");
        DayResult holiday = DayCalculator.compute(input("PUBLIC_HOLIDAY", office(null), List.of(), leave,
                "FIRST_LAST", 0));
        assertThat(codes(holiday)).containsExactly("L:1");
        DayResult rest = DayCalculator.compute(input("REST_DAY", null, List.of(), leave, "FIRST_LAST", 0));
        assertThat(rest.codes()).isEmpty();
    }

    @Test
    void dayLeaveKeepsItsCanonicalFormInTheInputsHash() {
        Code p = new Code("P", "LEAVE", false);
        assertThat(new Leave(p, "AM").toString()).isEqualTo("Leave[code=" + p + ", part=AM]");
        assertThat(hours(p, "08:00", "10:00").toString()).contains("from=08:00", "to=10:00");
    }

    @Test
    void aNightShiftBelongsToItsStartDateAndItsNormalWorkIsNightWork() {
        Shift n = night();
        Punch in = at(D, "21:55", "IN");
        Punch out = at(D.plusDays(1), "06:03", "OUT");
        var attached = PunchAttachment.attach(List.of(in, out), Map.of(D, n, D.plusDays(1), n), VN);
        assertThat(attached.byDate().get(D)).containsExactly(in, out);
        DayResult r = DayCalculator.compute(input("WORKDAY", n, attached.byDate().get(D), List.of(), "FIRST_LAST", 0));
        assertThat(r.workedHours()).isEqualByComparingTo("8.00");
        assertThat(r.nightHours()).isEqualByComparingTo("8.00");
        assertThat(r.otCandidateMin()).isEqualTo(8);
        // a punch on a rest day belongs to its own date
        Punch sat = at(D.plusDays(5), "10:00", "IN");
        assertThat(PunchAttachment.attach(List.of(sat), Map.of(D, n), VN).byDate()).containsKey(D.plusDays(5));
    }

    @Test
    void statutoryShortBreaksAreCreditedAsWorkingTime() {
        DayResult r = DayCalculator.compute(input("WORKDAY", office(null), List.of(at(D, "08:00", "IN"),
                at(D, "16:00", "OUT")), List.of(), "FIRST_LAST", 60));
        assertThat(r.protectedBreakMin()).isEqualTo(60);
        assertThat(r.earlyMin()).isZero();
        assertThat(r.workedHours()).isEqualByComparingTo("8.00");
        assertThat(codes(r)).containsExactly("X:1");
        assertThat(r.exceptions()).isEmpty();
    }

    @Test
    void roundingNotEmployedAndOverridesFollowTheirRules() {
        DayResult rounded = DayCalculator.compute(input("WORKDAY", office("ROUND_DOWN_15"),
                List.of(at(D, "08:00", "IN"), at(D, "16:50", "OUT")), List.of(), "FIRST_LAST", 0));
        assertThat(rounded.workedHours()).isEqualByComparingTo("7.75");
        DayResult ne = DayCalculator.compute(new DayInput(D, VN, "NOT_EMPLOYED", "WORKDAY", false, office(null),
                List.of(at(D, "08:00", "IN")), List.of(), null, false, "FIRST_LAST", null, null, 0));
        assertThat(ne.dayStatus()).isEqualTo("NOT_EMPLOYED");
        assertThat(ne.codes()).containsExactly(new CodeQty("NE", BigDecimal.ONE));
        // ATT-039: a suspended day is never absent; only a scheduled workday counts as a suspended day
        DayResult suspended = DayCalculator.compute(new DayInput(D, VN, "SUSPENDED", "WORKDAY", false, office(null),
                List.of(), List.of(), null, false, "FIRST_LAST", null, null, 0));
        assertThat(suspended.dayStatus()).isEqualTo("SUSPENDED");
        assertThat(suspended.exceptions()).isEmpty();
        assertThat(codes(suspended)).containsExactly("TH:1");
        DayResult suspendedRest = DayCalculator.compute(new DayInput(D, VN, "SUSPENDED", "REST_DAY", false, null,
                List.of(), List.of(), null, false, "FIRST_LAST", null, null, 0));
        assertThat(suspendedRest.dayStatus()).isEqualTo("SUSPENDED");
        assertThat(suspendedRest.codes()).containsExactly(new CodeQty("TH", BigDecimal.ZERO));
        DayResult trip = DayCalculator.compute(new DayInput(D, VN, "EMPLOYED", "WORKDAY", false, office(null),
                List.of(), List.of(), new Code("CT", "TRIP", true), true, "FIRST_LAST", null, null, 0));
        assertThat(trip.dayStatus()).isEqualTo("PRESENT");
        assertThat(codes(trip)).containsExactly("CT:1");
        assertThat(trip.dayValue()).isEqualByComparingTo("1");
        assertThat(trip.manualOverride()).isTrue();
        // a trip keeps its presence as worked hours: the tenant meal rule decides trip days by code
        assertThat(trip.workedHours()).isEqualByComparingTo("0");
    }

    @Test
    void anAdminSetWorkedCodeCountsTheShiftsStandardHoursAsWorked() {
        // BA-04: X set by a (bulk) adjustment without punches = the shift was worked (meal eligibility, shift count)
        Code x = new Code("X", "WORK", true);
        DayResult noPunch = DayCalculator.compute(new DayInput(D, VN, "EMPLOYED", "WORKDAY", false, office(null),
                List.of(), List.of(), x, true, "FIRST_LAST", null, null, 0));
        assertThat(codes(noPunch)).containsExactly("X:1");
        assertThat(noPunch.workedHours()).isEqualByComparingTo("8");
        assertThat(noPunch.dayValue()).isEqualByComparingTo("1");
        // punches showing more than the shift keep their own worked time
        Shift shift = office(null);
        DayResult more = DayCalculator.compute(new DayInput(D, VN, "EMPLOYED", "WORKDAY", false, shift,
                List.of(at(D, "07:00", "IN"), at(D, "18:00", "OUT")), List.of(), x, true, "FIRST_LAST", null, null,
                0));
        assertThat(more.workedHours()).isEqualByComparingTo("8");
        // on a rest day X is not applied and credits nothing
        DayResult rest = DayCalculator.compute(new DayInput(D, VN, "EMPLOYED", "REST_DAY", false, null, List.of(),
                List.of(), x, true, "FIRST_LAST", null, null, 0));
        assertThat(rest.workedHours()).isEqualByComparingTo("0");
    }

    @Test
    void aTripOrWfhCodeOnARestDayOrHolidayIsNotApplied() {
        Code ct = new Code("CT", "TRIP", true);
        DayResult holiday = DayCalculator.compute(new DayInput(D, VN, "EMPLOYED", "PUBLIC_HOLIDAY", true,
                office(null), List.of(), List.of(), ct, true, "FIRST_LAST", null, null, 0));
        assertThat(holiday.dayStatus()).isEqualTo("HOLIDAY");
        assertThat(codes(holiday)).containsExactly("L:1");
        assertThat(holiday.exceptions()).containsExactly(DayCalculator.CODE_NOT_APPLIED);
        assertThat(holiday.blocking()).isFalse();

        DayResult rest = DayCalculator.compute(new DayInput(D, VN, "EMPLOYED", "REST_DAY", false, null,
                List.of(at(D, "08:00", "IN"), at(D, "12:00", "OUT")), List.of(), new Code("WFH", "WFH", true), true,
                "FIRST_LAST", null, null, 0));
        assertThat(rest.dayStatus()).isEqualTo("REST");
        assertThat(rest.codes()).isEmpty();
        assertThat(rest.dayValue()).isEqualByComparingTo("0");
        assertThat(rest.otCandidateMin()).isEqualTo(240);
        assertThat(rest.exceptions()).containsExactly(DayCalculator.CODE_NOT_APPLIED);
    }

    @Test
    void theSameInputGivesTheSameResult() {
        List<Punch> p = new ArrayList<>(List.of(at(D, "08:03", "IN"), at(D, "17:00", "OUT")));
        DayInput a = input("WORKDAY", office(null), p, List.of(), "FIRST_LAST", 0);
        DayInput b = input("WORKDAY", office(null), List.of(p.get(1), p.get(0)), List.of(), "FIRST_LAST", 0);
        assertThat(DayCalculator.compute(a)).isEqualTo(DayCalculator.compute(b));
        assertThat(Instant.EPOCH).isNotNull();
    }

    // Dev2 ta-p2-r2 (D-ta-int-04)
    @Test
    void aWfhDayWithoutOnlineCheckInIsABlockingExceptionOnlyWhenTheLegalEntityRequiresIt() {
        Code wfh = new Code("WFH", "WFH", true);
        DayInput full = input("WORKDAY", office(null), List.of(), List.of(new Leave(wfh, "FULL")), "FIRST_LAST", 0);
        DayResult plain = DayCalculator.compute(full);
        // option off (default): worked without punches, as in phase 2
        assertThat(DayCalculator.compute(full, DayCalculator.RemoteWorkCheck.NONE)).isEqualTo(plain);
        assertThat(plain.blocking()).isFalse();
        // option on, no check-in: exception, blocking; codes and quantities unchanged
        DayResult missing = DayCalculator.compute(full, new DayCalculator.RemoteWorkCheck(true, false));
        assertThat(missing.exceptions()).contains(DayCalculator.WFH_MISSING_CHECKIN);
        assertThat(missing.blocking()).isTrue();
        assertThat(missing.codes()).isEqualTo(plain.codes());
        assertThat(missing.dayValue()).isEqualByComparingTo(plain.dayValue());
        // option on, checked in on the web: nothing to flag
        assertThat(DayCalculator.compute(full, new DayCalculator.RemoteWorkCheck(true, true)).exceptions())
                .doesNotContain(DayCalculator.WFH_MISSING_CHECKIN);
        // a WFH request over a rest day does not apply there, so it is not flagged either
        DayInput rest = input("REST_DAY", null, List.of(), List.of(new Leave(wfh, "FULL")), "FIRST_LAST", 0);
        assertThat(DayCalculator.compute(rest, new DayCalculator.RemoteWorkCheck(true, false)).exceptions())
                .doesNotContain(DayCalculator.WFH_MISSING_CHECKIN);
        // a business trip (kind TRIP) is not concerned by the WFH option
        DayInput trip = input("WORKDAY", office(null), List.of(), List.of(new Leave(new Code("CT", "TRIP", true),
                "FULL")), "FIRST_LAST", 0);
        assertThat(DayCalculator.compute(trip, new DayCalculator.RemoteWorkCheck(true, false)).exceptions())
                .doesNotContain(DayCalculator.WFH_MISSING_CHECKIN);
    }
}
