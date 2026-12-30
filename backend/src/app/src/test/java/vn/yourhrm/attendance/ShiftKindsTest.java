package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.internal.domain.schedule.ShiftLayout;
import vn.yourhrm.attendance.internal.domain.timesheet.DayCalculator;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.DayInput;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.DayResult;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.Punch;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.Shift;
import vn.yourhrm.attendance.internal.domain.timesheet.PunchAttachment;

/** Flexible shifts with core hours (BR-ATT-012), split shifts and night shifts on the work date (BR-ATT-013). */
class ShiftKindsTest {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    static final LocalDate D = LocalDate.of(2027, 1, 4); // a Monday

    /** Band 07:00-19:00, 8h required, flexible unpaid lunch of 60 min, core hours as given (or none). */
    static Shift flex(LocalTime coreStart, LocalTime coreEnd) {
        return new Shift(UUID.randomUUID(), new ShiftLayout(LocalTime.of(7, 0), LocalTime.of(19, 0),
                List.of(new ShiftLayout.Break(null, null, 60, false, true))), 0, 0, null, 120, 240, null, null,
                new BigDecimal("8"), BigDecimal.ONE, null, "FLEX", coreStart, coreEnd);
    }

    /** 07:00-21:00 with the gap 11:00-17:00: blocks 07-11 and 17-21, grace 5 / 5. */
    static Shift split() {
        return new Shift(UUID.randomUUID(), new ShiftLayout(LocalTime.of(7, 0), LocalTime.of(21, 0),
                List.of(new ShiftLayout.Break(LocalTime.of(11, 0), LocalTime.of(17, 0), 360, false, false, true))), 5,
                5, null, 120, 240, null, null, new BigDecimal("8"), BigDecimal.ONE, "SPLIT", "SPLIT", null, null);
    }

    static Punch at(LocalDate d, String hhmm) {
        return new Punch(UUID.randomUUID(), LocalDateTime.of(d, LocalTime.parse(hhmm)).atZone(VN).toInstant(),
                "UNKNOWN", "RAW");
    }

    static DayResult day(Shift shift, Punch... punches) {
        return DayCalculator.compute(new DayInput(D, VN, "EMPLOYED", "WORKDAY", true, shift, List.of(punches),
                List.of(), null, false, "FIRST_LAST", LocalTime.of(22, 0), LocalTime.of(6, 0), 0));
    }

    static List<String> codes(DayResult r) {
        return r.codes().stream().map(c -> c.code() + ":" + c.qty().stripTrailingZeros().toPlainString()).toList();
    }

    @Test
    void aFlexDayNeedsTheRequiredHoursInsideTheBandAndIsLateOnlyAgainstTheCoreHours() {
        Shift shift = flex(LocalTime.of(10, 0), LocalTime.of(15, 0));
        DayResult full = day(shift, at(D, "09:30"), at(D, "18:30"));
        assertThat(codes(full)).containsExactly("X:1");
        assertThat(full.workedHours()).isEqualByComparingTo("8.00");
        assertThat(full.lateMin()).isZero();
        assertThat(full.earlyMin()).isZero();
        assertThat(full.scheduledHours()).isEqualByComparingTo("8");
        assertThat(full.otCandidateMin()).isZero();

        // arrives after the core start: late 20, 7h40 worked < 8h required -> half a day
        DayResult late = day(shift, at(D, "10:20"), at(D, "19:00"));
        assertThat(late.lateMin()).isEqualTo(20);
        assertThat(late.exceptions()).contains("LATE");
        assertThat(codes(late)).containsExactlyInAnyOrder("V:0.5", "X:0.5");

        // leaves before the core end
        DayResult early = day(shift, at(D, "07:00"), at(D, "14:30"));
        assertThat(early.earlyMin()).isEqualTo(30);

        // presence after the band is an overtime candidate
        DayResult after = day(shift, at(D, "09:00"), at(D, "20:00"));
        assertThat(after.otCandidateMin()).isEqualTo(60);
        assertThat(after.workedHours()).isEqualByComparingTo("9.00");
    }

    @Test
    void aFlexDayWithoutCoreHoursIsNeverLateOrEarly() {
        DayResult r = day(flex(null, null), at(D, "11:00"), at(D, "19:00"));
        assertThat(r.lateMin()).isZero();
        assertThat(r.earlyMin()).isZero();
        assertThat(r.workedHours()).isEqualByComparingTo("7.00");
        assertThat(r.absentHours()).isEqualByComparingTo("1.00");
    }

    @Test
    void aSplitShiftPairsEachBlockAndSeesTheLateReturnAfterTheGap() {
        DayResult r = day(split(), at(D, "06:58"), at(D, "11:01"), at(D, "17:15"), at(D, "21:00"));
        assertThat(r.workedHours()).isEqualByComparingTo("7.75");
        assertThat(r.lateMin()).isEqualTo(15);
        assertThat(r.earlyMin()).isZero();
        // presence in the gap is neither work nor overtime; 2 min before the shift are
        assertThat(r.otCandidateMin()).isEqualTo(2);

        // back within grace, both blocks worked: a full day
        DayResult ok = day(split(), at(D, "07:00"), at(D, "11:00"), at(D, "17:03"), at(D, "21:00"));
        assertThat(ok.lateMin()).isZero();
        assertThat(codes(ok)).containsExactly("X:1");

        // leaves the morning block 30 min early
        DayResult early = day(split(), at(D, "07:00"), at(D, "10:30"), at(D, "17:00"), at(D, "21:00"));
        assertThat(early.earlyMin()).isEqualTo(30);
        assertThat(early.workedHours()).isEqualByComparingTo("7.50");

        // only the morning block: the evening block is absent time, the departure at 11:00 is early
        DayResult half = day(split(), at(D, "07:00"), at(D, "11:00"));
        assertThat(half.workedHours()).isEqualByComparingTo("4.00");
        assertThat(codes(half)).containsExactlyInAnyOrder("V:0.5", "X:0.5");
    }

    @Test
    void punchesOfASplitShiftAndOfANightShiftBelongToTheShiftsWorkDate() {
        Shift night = new Shift(UUID.randomUUID(), new ShiftLayout(LocalTime.of(22, 0), LocalTime.of(6, 0),
                List.of()), 0, 0, null, 120, 240, null, null, new BigDecimal("8"), BigDecimal.ONE, "NIGHT");
        LocalDate tue = D.plusDays(1);
        Punch gap = at(D, "13:00");
        Punch nightIn = at(tue, "21:50");
        Punch nightOut = at(tue.plusDays(1), "06:05");
        var r = PunchAttachment.attach(List.of(at(D, "07:00"), gap, at(D, "21:00"), nightIn, nightOut),
                Map.of(D, split(), tue, night), VN);
        assertThat(r.byDate().get(D)).hasSize(3).contains(gap);
        assertThat(r.byDate().get(tue)).containsExactly(nightIn, nightOut);
        assertThat(r.unattached()).isEmpty();
    }

    @Test
    void aFixedShiftKeepsItsCanonicalFormSoExistingDaysAreNotRecomputed() {
        Shift fixed = new Shift(UUID.fromString("00000000-0000-0000-0000-000000000001"),
                new ShiftLayout(LocalTime.of(8, 0), LocalTime.of(17, 0),
                        List.of(new ShiftLayout.Break(LocalTime.of(12, 0), LocalTime.of(13, 0), 60, false, false))),
                5, 5, null, 120, 240, null, null, new BigDecimal("8"), BigDecimal.ONE, null);
        assertThat(fixed.toString()).isEqualTo("Shift[id=00000000-0000-0000-0000-000000000001, layout=ShiftLayout["
                + "start=08:00, end=17:00, breaks=[Break[start=12:00, end=13:00, durationMin=60, paid=false,"
                + " flexible=false]]], graceInMin=5, graceOutMin=5, roundingRule=null, windowBeforeMin=120,"
                + " windowAfterMin=240, minMinutesHalfDay=null, minMinutesFullDay=null, stdHours=8, dayValue=1,"
                + " shiftGroupCode=null]");
        assertThat(split().toString()).contains("kind=SPLIT").contains("splitGap=true");
    }

    // D-ta-r2-dev3-fix-01 (Dev3 ta-p2-r2): a tolerance policy keeps the kind, core hours and blocks of the shift

    static vn.yourhrm.attendance.internal.domain.policy.PolicyRules.Tolerance tolerance(int lateGrace, int earlyGrace) {
        return vn.yourhrm.attendance.internal.domain.policy.PolicyRules.tolerance(Map.of(
                "late", Map.of("graceMin", lateGrace, "mode", "MINUTES", "deductGrace", false),
                "early", Map.of("graceMin", earlyGrace, "mode", "MINUTES", "deductGrace", false)));
    }

    static DayResult dayWith(Shift shift, vn.yourhrm.attendance.internal.domain.policy.PolicyRules.Tolerance t,
            Punch... punches) {
        Shift s = vn.yourhrm.attendance.internal.domain.policy.ToleranceRules.shift(shift, t);
        return vn.yourhrm.attendance.internal.domain.policy.ToleranceRules.apply(day(s, punches), s, t);
    }

    @Test
    void aTolerancePolicyKeepsTheFlexShiftAndItsCoreHours() {
        Shift shift = flex(LocalTime.of(10, 0), LocalTime.of(15, 0));
        var t = tolerance(10, 10);
        Shift s = vn.yourhrm.attendance.internal.domain.policy.ToleranceRules.shift(shift, t);
        assertThat(s.kind()).isEqualTo("FLEX");
        assertThat(s.coreStart()).isEqualTo(LocalTime.of(10, 0));
        assertThat(s.coreEnd()).isEqualTo(LocalTime.of(15, 0));
        assertThat(s.layout()).isEqualTo(shift.layout());
        assertThat(s.graceInMin()).isEqualTo(10);

        // 8h inside the band, arriving before the core start: a full day, not late against the band's 07:00
        DayResult full = dayWith(shift, t, at(D, "09:30"), at(D, "18:30"));
        assertThat(codes(full)).containsExactly("X:1");
        assertThat(full.lateMin()).isZero();
        assertThat(full.otCandidateMin()).isZero();
        // 20 min after the core start: late measured against the core hours, the excess over the 10 min grace counted
        DayResult late = dayWith(shift, t, at(D, "10:20"), at(D, "19:00"));
        assertThat(late.lateMin()).isEqualTo(10);
        // presence after the band is still an overtime candidate
        assertThat(dayWith(shift, t, at(D, "09:00"), at(D, "20:00")).otCandidateMin()).isEqualTo(60);
    }

    @Test
    void aTolerancePolicyKeepsTheBlocksOfASplitShift() {
        var t = tolerance(15, 0);
        Shift s = vn.yourhrm.attendance.internal.domain.policy.ToleranceRules.shift(split(), t);
        assertThat(s.kind()).isEqualTo("SPLIT");
        assertThat(s.layout()).isEqualTo(split().layout());

        // back 15 min late after the gap: within the policy's 15 min grace, both blocks worked, the gap is no work
        DayResult r = dayWith(split(), t, at(D, "07:00"), at(D, "11:00"), at(D, "17:15"), at(D, "21:00"));
        assertThat(r.lateMin()).isZero();
        assertThat(r.workedHours()).isEqualByComparingTo("7.75");
        assertThat(r.otCandidateMin()).isZero();
        // only the morning block: the evening block stays absent, as without a policy
        DayResult half = dayWith(split(), t, at(D, "07:00"), at(D, "11:00"));
        assertThat(half.workedHours()).isEqualByComparingTo("4.00");
        assertThat(codes(half)).containsExactlyInAnyOrder("V:0.5", "X:0.5");
    }
}
