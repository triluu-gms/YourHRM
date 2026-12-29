package vn.yourhrm.attendance.internal.application.roster;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.api.WorkSchedules.PlannedDay;
import vn.yourhrm.attendance.internal.application.AttendanceLegalParameters;
import vn.yourhrm.attendance.internal.application.schedule.WorkScheduleResolver;
import vn.yourhrm.attendance.internal.domain.roster.RosterChecks;
import vn.yourhrm.attendance.internal.domain.roster.RosterChecks.Day;
import vn.yourhrm.attendance.internal.domain.roster.RosterChecks.Finding;
import vn.yourhrm.attendance.internal.domain.roster.RosterChecks.Limits;
import vn.yourhrm.attendance.internal.domain.roster.RosterChecks.Severity;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.attendance.internal.infra.roster.RosterProtectedStore;
import vn.yourhrm.attendance.internal.infra.roster.RosterStore.LineRow;
import vn.yourhrm.attendance.internal.infra.roster.RosterStore.RosterRow;
import vn.yourhrm.attendance.internal.infra.schedule.ShiftPatternStore;
import vn.yourhrm.attendance.internal.infra.schedule.ShiftPatternStore.ShiftRow;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;
import vn.yourhrm.shared.common.legal.LegalParameters.Value;

/**
 * Roster validation (BR-ATT-018): for each employment with lines in the roster, the planned days of the roster (its own
 * lines, draft or published) are judged together with the 7 days before and after (pattern, other published rosters)
 * by {@link RosterChecks}, plus the checks that need data:
 * <ul>
 *   <li>{@code no-schedule-assignment}: no schedule assignment covers the day, so the line would never apply
 *       (blocking);</li>
 *   <li>{@code not-employed}: a WORK line outside the employment (blocking);</li>
 *   <li>{@code shift-inactive}: the shift is no longer active (blocking);</li>
 *   <li>{@code protected-night-shift} / {@code protected-night-consent}: a shift touching the night window for a
 *       protected worker as of the day ({@code att.protected_flags}), per {@code LABOUR.NIGHT.PROTECTED_RULES} (else the
 *       overtime rules): BLOCK is blocking, CONSENT a warning (no night-work consent store exists). The message never
 *       says which protection applies (managers without the sensitive-data permission see only the marker).</li>
 * </ul>
 * Missing legal parameters are reported once as the warning {@code legal-parameter-missing}; their check is skipped.
 */
@Component
class RosterValidator {

    private static final String[] PROTECTED_TYPES = {"PREGNANCY", "CHILD_UNDER_12M", "DISABILITY", "MINOR",
        "ELDERLY_WORKER", "HAZARDOUS_JOB"};

    private final WorkScheduleResolver schedules;
    private final ShiftPatternStore shifts;
    private final PunchStore employments;
    private final RosterProtectedStore protectedFlags;
    private final AttendanceLegalParameters legal;
    private final Settings settings;

    RosterValidator(WorkScheduleResolver schedules, ShiftPatternStore shifts, PunchStore employments,
            RosterProtectedStore protectedFlags, AttendanceLegalParameters legal, Settings settings) {
        this.schedules = schedules;
        this.shifts = shifts;
        this.employments = employments;
        this.protectedFlags = protectedFlags;
        this.legal = legal;
        this.settings = settings;
    }

    /** Findings of the roster's lines for {@code employmentIds} (all employments with lines when null). */
    List<Finding> validate(RosterRow roster, List<LineRow> lines, Collection<UUID> employmentIds) {
        Scope scope = new Scope(roster.legalEntityId(), roster.locationId());
        LocalDate asOf = roster.periodStart();
        List<Finding> out = new ArrayList<>();
        Set<String> missing = new LinkedHashSet<>();
        Limits limits = new Limits(decimal(AttendanceLegalParameters.REST_MIN_BETWEEN_SHIFTS_HOURS, scope, asOf, missing),
                decimal(AttendanceLegalParameters.REST_WEEKLY_MIN_HOURS, scope, asOf, missing),
                decimal(AttendanceLegalParameters.REST_MONTHLY_AVG_MIN_DAYS, scope, asOf, missing),
                decimal(AttendanceLegalParameters.MAX_NORMAL_HOURS_DAY, scope, asOf, missing),
                decimal(AttendanceLegalParameters.MAX_NORMAL_HOURS_DAY_WEEKLY, scope, asOf, missing),
                decimal(AttendanceLegalParameters.MAX_NORMAL_HOURS_WEEK, scope, asOf, missing),
                // Dev1 ta-p2-r2 (D-ta-dev1-08): the legal entity's weekly hours regime on the roster's first day
                RosterSettings.weeklyHoursRegime(settings, roster.legalEntityId(), asOf));
        LocalTime nightStart = time(AttendanceLegalParameters.NIGHT_START, scope, asOf, missing);
        LocalTime nightEnd = time(AttendanceLegalParameters.NIGHT_END, scope, asOf, missing);
        Map<String, String> rules = protectedRules(scope, asOf, missing);

        Map<UUID, List<LineRow>> byEmp = lines.stream()
                .filter(l -> employmentIds == null || employmentIds.contains(l.employmentId()))
                .collect(Collectors.groupingBy(LineRow::employmentId));
        LocalDate from = roster.periodStart().minusDays(7);
        LocalDate to = roster.periodEnd().plusDays(7);
        for (var entry : byEmp.entrySet()) {
            UUID emp = entry.getKey();
            Map<LocalDate, LineRow> own = new HashMap<>();
            entry.getValue().forEach(l -> own.put(l.workDate(), l));
            List<PlannedDay> plan = schedules.plan(emp, from, to);
            Set<UUID> shiftIds = new HashSet<>();
            plan.stream().map(PlannedDay::shiftId).filter(Objects::nonNull).forEach(shiftIds::add);
            own.values().stream().map(LineRow::shiftId).filter(Objects::nonNull).forEach(shiftIds::add);
            Map<UUID, ShiftRow> shiftRows = shifts.shifts(shiftIds);
            var facts = employments.employment(emp);
            List<Day> days = new ArrayList<>();
            for (PlannedDay p : plan) {
                LocalDate d = p.date();
                boolean inRoster = !d.isBefore(roster.periodStart()) && !d.isAfter(roster.periodEnd());
                LineRow line = inRoster ? own.get(d) : null;
                if (line != null) {
                    ShiftRow s = line.shiftId() == null ? null : shiftRows.get(line.shiftId());
                    if (!p.scheduled()) {
                        out.add(new Finding(emp, d, "no-schedule-assignment", Severity.BLOCKING,
                                "No schedule assignment covers the day; the roster line would not apply"));
                    }
                    if ("WORK".equals(line.dayKind()) && facts.isPresent() && !facts.get().employedOn(d)) {
                        out.add(new Finding(emp, d, "not-employed", Severity.BLOCKING,
                                "A shift is planned outside the employment"));
                    }
                    if (s != null && !"ACTIVE".equals(s.status())) {
                        out.add(new Finding(emp, d, "shift-inactive", Severity.BLOCKING,
                                "Shift " + s.data().code() + " is not active"));
                    }
                    days.add(s == null || !"WORK".equals(line.dayKind()) ? Day.rest(d, true) : day(d, s, true));
                    if (s != null && "WORK".equals(line.dayKind())) {
                        night(emp, d, s, nightStart, nightEnd, rules, out);
                    }
                    continue;
                }
                ShiftRow s = p.shiftId() == null ? null : shiftRows.get(p.shiftId());
                boolean work = p.scheduled() && "WORK".equals(p.dayKind()) && s != null
                        && (PlannedDay.SOURCE_ROSTER.equals(p.planSource())
                                || (p.holiday() == null && p.substituteForDate() == null));
                days.add(work ? day(d, s, inRoster) : Day.rest(d, inRoster));
            }
            out.addAll(RosterChecks.check(emp, days, roster.periodStart(), roster.periodEnd(), limits));
        }
        missing.forEach(k -> out.add(0, new Finding(null, null, "legal-parameter-missing", Severity.WARNING,
                "The legal parameter " + k + " is not defined on " + asOf + "; its check is skipped")));
        return out;
    }

    private static Day day(LocalDate d, ShiftRow s, boolean inRoster) {
        LocalDateTime start = d.atTime(s.data().startTime());
        LocalDateTime end = (s.crossesMidnight() ? d.plusDays(1) : d).atTime(s.data().endTime());
        BigDecimal hours = s.data().stdHours() == null ? BigDecimal.ZERO : s.data().stdHours();
        return new Day(d, true, start, end, hours, inRoster);
    }

    private void night(UUID emp, LocalDate d, ShiftRow s, LocalTime legalStart, LocalTime legalEnd,
            Map<String, String> rules, List<Finding> out) {
        LocalTime ns = s.data().nightWindowStart() != null ? s.data().nightWindowStart() : legalStart;
        LocalTime ne = s.data().nightWindowEnd() != null ? s.data().nightWindowEnd() : legalEnd;
        if (ns == null || ne == null || !touchesNight(day(d, s, true), ns, ne)) {
            return;
        }
        Set<String> types = protectedFlags.protectedTypes(emp, d);
        if (types.isEmpty()) {
            return;
        }
        String worst = "ALLOW";
        for (String t : types) {
            String r = rules == null ? "BLOCK" : rules.getOrDefault(t, "BLOCK");
            if ("BLOCK".equals(r) || ("CONSENT".equals(r) && "ALLOW".equals(worst))) {
                worst = r;
            }
        }
        if ("BLOCK".equals(worst)) {
            out.add(new Finding(emp, d, "protected-night-shift", Severity.BLOCKING,
                    "Night shift " + s.data().code() + " planned for a protected worker [verify-legal]"));
        } else if ("CONSENT".equals(worst)) {
            out.add(new Finding(emp, d, "protected-night-consent", Severity.WARNING, "Night shift " + s.data().code()
                    + " planned for a protected worker: allowed only with the employee's consent [verify-legal]"));
        }
    }

    /** Does the shift span overlap the night window of the day before, the day itself or the next day? */
    static boolean touchesNight(Day shift, LocalTime ns, LocalTime ne) {
        for (int k = -1; k <= 1; k++) {
            LocalDate base = shift.date().plusDays(k);
            LocalDateTime ws = base.atTime(ns);
            LocalDateTime we = (ne.isAfter(ns) ? base : base.plusDays(1)).atTime(ne);
            if (shift.start().isBefore(we) && shift.end().isAfter(ws)) {
                return true;
            }
        }
        return false;
    }

    private BigDecimal decimal(String key, Scope scope, LocalDate asOf, Set<String> missing) {
        Optional<Value> v = legal.find(key, scope, asOf);
        if (v.isEmpty()) {
            missing.add(key);
            return null;
        }
        return v.get().asDecimal();
    }

    private LocalTime time(String key, Scope scope, LocalDate asOf, Set<String> missing) {
        Optional<Value> v = legal.find(key, scope, asOf);
        if (v.isEmpty()) {
            missing.add(key);
            return null;
        }
        return LocalTime.parse(v.get().asString().strip());
    }

    /** Night rules, else the overtime rules; null when neither is defined (every protected type is then BLOCK). */
    private Map<String, String> protectedRules(Scope scope, LocalDate asOf, Set<String> missing) {
        Optional<Value> v = legal.find(AttendanceLegalParameters.NIGHT_PROTECTED_RULES, scope, asOf)
                .or(() -> legal.find(AttendanceLegalParameters.OT_PROTECTED_RULES, scope, asOf));
        if (v.isEmpty() || !(v.get().value() instanceof Map<?, ?> m)) {
            missing.add(AttendanceLegalParameters.NIGHT_PROTECTED_RULES);
            return null;
        }
        Map<String, String> out = new HashMap<>();
        m.forEach((k, r) -> out.put(String.valueOf(k).toUpperCase(Locale.ROOT),
                String.valueOf(r).toUpperCase(Locale.ROOT)));
        for (String t : PROTECTED_TYPES) {
            out.putIfAbsent(t, "BLOCK");
        }
        return out;
    }
}
