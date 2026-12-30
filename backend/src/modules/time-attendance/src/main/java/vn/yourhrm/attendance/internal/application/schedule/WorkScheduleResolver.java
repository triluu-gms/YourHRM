package vn.yourhrm.attendance.internal.application.schedule;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.HolidayCalendars;
import vn.yourhrm.attendance.api.HolidayCalendars.Holiday;
import vn.yourhrm.attendance.api.WorkSchedules;
import vn.yourhrm.attendance.internal.domain.holiday.SubstituteHolidays;
import vn.yourhrm.attendance.internal.domain.schedule.StandardDays;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.schedule.DaySwapStore;
import vn.yourhrm.attendance.internal.infra.schedule.DaySwapStore.SwapRow;
import vn.yourhrm.attendance.internal.infra.schedule.PeopleStatusStore;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.AssignmentRow;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.EmploymentDates;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.LineVersion;
import vn.yourhrm.attendance.internal.infra.schedule.ShiftPatternStore;
import vn.yourhrm.attendance.internal.infra.schedule.ShiftPatternStore.PatternDay;
import vn.yourhrm.attendance.internal.infra.schedule.ShiftPatternStore.PatternRow;
import vn.yourhrm.attendance.internal.infra.schedule.ShiftPatternStore.ShiftRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * {@link WorkSchedules} (ATT-P-16 schedule part) and the per-day inputs of the standard days (BR-ATT-016).
 *
 * <p>For each day: the schedule assignment covering it (several lines: the one that started last wins), the pattern
 * day ({@code (date - anchor) mod cycle}), the shift, the holiday of the calendar resolved for the line's legal entity
 * and location on that day, and the substitute day derived against the employee's own weekly rest days (BR-ATT-003):
 * a public paid holiday on a REST day moves to the next scheduled WORK day that is not itself a holiday. Holidays up to
 * {@link #LOOKBACK_DAYS} days before the range are considered, so a substitute inside the range is found.
 *
 * <p>ATT-005 (Labour Code Art. 112(2), Q12): the holidays are resolved with the nationality of the employment's person
 * ({@code att.ext_hr_person}), so a foreign employee also gets the FOREIGNERS rows of the calendar for that
 * nationality (and their substitute days); without a known nationality only the days for everyone apply.
 *
 * <p>Phase 2 overlays on the pattern day (Dev1 ta-p2), in this order: a published roster line of the employment and
 * date (BR-ATT-017) sets the day kind and shift; else a day swap of the line's legal entity (BR-ATT-004, the most
 * specific one by location / employee category) turns a WORK day into OFF, and a non-working day into WORK with the
 * shift the pattern had on the swapped day, when the employee's own pattern has WORK on the day off and no WORK on the
 * make-up day. The standard days follow the same overlays.
 */
@Service
public class WorkScheduleResolver implements WorkSchedules {

    static final int LOOKBACK_DAYS = 31;

    private final ScheduleAssignmentStore assignments;
    private final ShiftPatternStore patterns;
    private final HolidayCalendars holidays;
    private final PeopleStatusStore people;
    private final DaySwapStore swaps;
    private final PlanOverlays overlays;

    WorkScheduleResolver(ScheduleAssignmentStore assignments, ShiftPatternStore patterns,
            HolidayCalendars holidays, PeopleStatusStore people, DaySwapStore swaps, PlanOverlays overlays) {
        this.assignments = assignments;
        this.patterns = patterns;
        this.holidays = holidays;
        this.people = people;
        this.swaps = swaps;
        this.overlays = overlays;
    }

    @Override
    @AttTransactional(readOnly = true)
    public List<PlannedDay> plan(UUID employmentId, LocalDate from, LocalDate to) {
        Objects.requireNonNull(employmentId, "employmentId");
        requireRange(from, to);
        Context ctx = load(employmentId, from.minusDays(LOOKBACK_DAYS), to);
        List<PlannedDay> window = new ArrayList<>();
        for (LocalDate d = ctx.from; !d.isAfter(to); d = d.plusDays(1)) {
            window.add(day(ctx, d));
        }
        // BR-ATT-003: per-employee substitute days
        Map<LocalDate, PlannedDay> byDate = new HashMap<>();
        window.forEach(p -> byDate.put(p.date(), p));
        List<LocalDate> publicHolidays = window.stream()
                .filter(p -> p.scheduled() && p.holiday() != null && "PUBLIC".equals(p.holiday().dayType())
                        && p.holiday().paid())
                .map(PlannedDay::date).toList();
        Map<LocalDate, LocalDate> substitutes = new HashMap<>();
        SubstituteHolidays.derive(publicHolidays,
                d -> byDate.containsKey(d) && "REST".equals(byDate.get(d).dayKind()),
                d -> {
                    PlannedDay p = byDate.get(d);
                    return p != null && "WORK".equals(p.dayKind()) && p.holiday() == null;
                })
                .forEach(s -> substitutes.put(s.date(), s.substituteFor()));
        return window.stream().filter(p -> !p.date().isBefore(from))
                .map(p -> substitutes.containsKey(p.date()) ? withSubstitute(p, substitutes.get(p.date())) : p)
                .toList();
    }

    /**
     * The days of {@code [from, to]} for {@link StandardDays}: the segment is the schedule assignment when the
     * employment covers the day and a schedule exists, else null; days without a schedule (before the first or after
     * the last schedule, or between two) take the pattern of the nearest earlier schedule, else the nearest later one,
     * so the full-period value is complete.
     */
    @AttTransactional(readOnly = true)
    public List<StandardDays.Day> standardDayInputs(UUID employmentId, LocalDate from, LocalDate to) {
        requireRange(from, to);
        Context ctx = load(employmentId, from, to);
        Optional<EmploymentDates> employment = assignments.employment(employmentId);
        List<StandardDays.Day> out = new ArrayList<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            LocalDate day = d;
            AssignmentRow covering = covering(ctx, d);
            AssignmentRow source = covering != null ? covering : nearest(ctx, d);
            boolean employed = covering != null && employment
                    .map(e -> !day.isBefore(e.hireDate()) && (e.terminationDate() == null
                            || !day.isAfter(e.terminationDate())) && !"CANCELLED".equals(e.status()))
                    .orElse(true);
            if (source == null) {
                out.add(new StandardDays.Day(d, null, false, BigDecimal.ZERO, BigDecimal.ZERO));
                continue;
            }
            Effective eff = effective(ctx, source, d);
            ShiftRow shift = eff.shiftId() == null ? null : ctx.shifts.get(eff.shiftId());
            boolean work = shift != null && "WORK".equals(eff.dayKind());
            out.add(new StandardDays.Day(d, employed ? covering.id() : null, work,
                    work ? shift.data().dayValue() : BigDecimal.ZERO,
                    work ? shift.data().stdHours() : BigDecimal.ZERO));
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------ internals

    private record Context(LocalDate from, List<AssignmentRow> rows, List<LineVersion> lines,
            Map<UUID, PatternRow> patterns, Map<UUID, ShiftRow> shifts, Map<String, List<Holiday>> holidayCache,
            LocalDate holidayFrom, LocalDate holidayTo, String nationalityCode, List<SwapRow> swaps,
            Map<LocalDate, PlanOverlays.RosterDay> roster) {
    }

    /** The day kind and shift of a day after the Phase-2 overlays, and where they come from. */
    private record Effective(String dayKind, UUID shiftId, String source) {
    }

    private Context load(UUID employmentId, LocalDate from, LocalDate to) {
        List<AssignmentRow> rows = assignments.assignmentsOfEmployment(employmentId, false);
        List<LineVersion> lines = assignments.lineVersionsOfEmployment(employmentId);
        Map<UUID, PatternRow> pats = patterns.patterns(rows.stream().map(AssignmentRow::patternId).distinct().toList());
        Map<LocalDate, PlanOverlays.RosterDay> roster = overlays.publishedRoster(employmentId, from, to);
        Map<UUID, ShiftRow> shifts = patterns.shifts(java.util.stream.Stream.concat(
                pats.values().stream().flatMap(p -> p.days().stream()).map(PatternDay::shiftId),
                roster.values().stream().map(PlanOverlays.RosterDay::shiftId))
                .filter(Objects::nonNull).distinct().toList());
        List<SwapRow> daySwaps = swaps.active(lines.stream().map(LineVersion::legalEntityId).distinct().toList(),
                from, to);
        return new Context(from, rows, lines, pats, shifts, new HashMap<>(), from, to,
                people.nationalityOfEmployment(employmentId), daySwaps, roster);
    }

    /** The pattern day of {@code a} on {@code d}, then the published roster line, then a day swap (see class doc). */
    private Effective effective(Context ctx, AssignmentRow a, LocalDate d) {
        PlanOverlays.RosterDay rosterDay = ctx.roster.get(d);
        if (rosterDay != null) {
            return new Effective(rosterDay.dayKind(), rosterDay.shiftId(), PlannedDay.SOURCE_ROSTER);
        }
        PatternRow pattern = ctx.patterns.get(a.patternId());
        PatternDay pd = patternDay(pattern, d);
        Effective plain = new Effective(pd == null ? null : pd.dayKind(), pd == null ? null : pd.shiftId(),
                PlannedDay.SOURCE_PATTERN);
        if (ctx.swaps.isEmpty()) {
            return plain;
        }
        LineVersion line = ctx.lines.stream()
                .filter(l -> l.assignmentKey().equals(a.assignmentKey()) && l.covers(d)).findFirst().orElse(null);
        if (line == null) {
            return plain;
        }
        SwapRow off = bestSwap(ctx, line, s -> s.data().offDate().equals(d));
        if (off != null && isWork(pd) && !isWork(patternDay(pattern, off.data().workDate()))) {
            return new Effective("OFF", null, PlannedDay.SOURCE_SWAP_OFF);
        }
        SwapRow work = bestSwap(ctx, line, s -> s.data().workDate().equals(d));
        if (work != null && !isWork(pd)) {
            PatternDay source = patternDay(pattern, work.data().offDate());
            if (isWork(source)) {
                return new Effective("WORK", source.shiftId(), PlannedDay.SOURCE_SWAP_WORK);
            }
        }
        return plain;
    }

    private static SwapRow bestSwap(Context ctx, LineVersion line, java.util.function.Predicate<SwapRow> side) {
        return ctx.swaps.stream().filter(side)
                .filter(s -> s.appliesTo(line.legalEntityId(), line.locationId(), line.employeeCategoryCode()))
                .max(Comparator.comparingInt(SwapRow::specificity).thenComparing(SwapRow::id)).orElse(null);
    }

    private static boolean isWork(PatternDay pd) {
        return pd != null && "WORK".equals(pd.dayKind()) && pd.shiftId() != null;
    }

    private PlannedDay day(Context ctx, LocalDate d) {
        AssignmentRow a = covering(ctx, d);
        if (a == null) {
            return new PlannedDay(d, false, null, null, null, null, null, null, null, null, null, null, null, null,
                    null);
        }
        PatternRow pattern = ctx.patterns.get(a.patternId());
        Effective eff = effective(ctx, a, d);
        ShiftRow shift = eff.shiftId() == null ? null : ctx.shifts.get(eff.shiftId());
        LineVersion line = ctx.lines.stream()
                .filter(l -> l.assignmentKey().equals(a.assignmentKey()) && l.covers(d)).findFirst().orElse(null);
        Holiday holiday = null;
        if (line != null) {
            holiday = holidaysOf(ctx, line.legalEntityId(), line.locationId()).stream()
                    // the resolver returns only the days this employee is entitled to (foreigners' days included)
                    .filter(h -> h.date().equals(d) && !"SUBSTITUTE".equals(h.dayType()))
                    .min(Comparator.comparing(h -> "PUBLIC".equals(h.dayType()) ? 0 : 1)).orElse(null);
        }
        return new PlannedDay(d, true, a.id(), a.assignmentKey(), a.patternId(),
                pattern == null ? null : pattern.data().code(), eff.dayKind(),
                shift == null ? null : shift.id(), shift == null ? null : shift.data().code(),
                shift == null ? BigDecimal.ZERO : shift.data().stdHours(),
                shift == null ? BigDecimal.ZERO : shift.data().dayValue(),
                line == null ? null : line.legalEntityId(), line == null ? null : line.locationId(), holiday, null,
                eff.source());
    }

    private List<Holiday> holidaysOf(Context ctx, UUID legalEntityId, UUID locationId) {
        return ctx.holidayCache.computeIfAbsent(legalEntityId + "|" + locationId,
                k -> holidays.holidays(legalEntityId, locationId, ctx.holidayFrom, ctx.holidayTo,
                        ctx.nationalityCode));
    }

    /** The covering row; several lines: the one that started last (then the higher id, deterministic). */
    private static AssignmentRow covering(Context ctx, LocalDate d) {
        return ctx.rows.stream().filter(a -> a.covers(d))
                .max(Comparator.comparing(AssignmentRow::validFrom).thenComparing(AssignmentRow::id)).orElse(null);
    }

    private static AssignmentRow nearest(Context ctx, LocalDate d) {
        AssignmentRow before = ctx.rows.stream().filter(a -> a.validTo() != null && !a.validTo().isAfter(d))
                .max(Comparator.comparing(AssignmentRow::validTo)).orElse(null);
        if (before != null) {
            return before;
        }
        return ctx.rows.stream().filter(a -> a.validFrom().isAfter(d))
                .min(Comparator.comparing(AssignmentRow::validFrom)).orElse(null);
    }

    static PatternDay patternDay(PatternRow pattern, LocalDate d) {
        if (pattern == null || pattern.days().isEmpty()) {
            return null;
        }
        int len = pattern.data().cycleLengthDays();
        int idx = (int) Math.floorMod(ChronoUnit.DAYS.between(pattern.data().anchorDate(), d), (long) len);
        return pattern.days().stream().filter(x -> x.dayIndex() == idx).findFirst().orElse(null);
    }

    private static PlannedDay withSubstitute(PlannedDay p, LocalDate holiday) {
        return new PlannedDay(p.date(), p.scheduled(), p.scheduleAssignmentId(), p.assignmentKey(), p.patternId(),
                p.patternCode(), p.dayKind(), p.shiftId(), p.shiftCode(), p.stdHours(), p.dayValue(),
                p.legalEntityId(), p.locationId(), p.holiday(), holiday, p.planSource());
    }

    private static void requireRange(LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            throw ApiException.unprocessable("invalid-range", "Give a date range with from <= to");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_RANGE_DAYS) {
            throw ApiException.unprocessable("range-too-long", "A schedule lookup spans at most " + MAX_RANGE_DAYS
                    + " days");
        }
    }
}
