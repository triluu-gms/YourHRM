package vn.yourhrm.attendance.internal.application.mss;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.time.ZoneId;
import java.util.HashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.internal.application.policy.PolicyResolver;
import vn.yourhrm.attendance.internal.domain.schedule.ShiftLayout;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.Punch;
import vn.yourhrm.attendance.internal.domain.timesheet.DayModel.Shift;
import vn.yourhrm.attendance.internal.domain.timesheet.PunchAttachment;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore.PunchRow;
import vn.yourhrm.attendance.internal.infra.schedule.ShiftPatternStore;
import vn.yourhrm.attendance.internal.infra.schedule.ShiftPatternStore.ShiftRow;
import vn.yourhrm.attendance.internal.infra.timesheet.TimesheetStore;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.api.WorkSchedules.PlannedDay;
import vn.yourhrm.attendance.internal.application.EmploymentLabels;
import vn.yourhrm.attendance.internal.application.leave.LeaveEntitlements;
import vn.yourhrm.attendance.internal.application.overtime.OvertimePolicy;
import vn.yourhrm.attendance.internal.application.overtime.OvertimeService;
import vn.yourhrm.attendance.internal.application.overtime.OvertimeService.CapView;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.mss.MssStore;
import vn.yourhrm.attendance.internal.infra.mss.MssStore.Pending;
import vn.yourhrm.attendance.internal.infra.mss.TeamCalendarStore;
import vn.yourhrm.attendance.internal.infra.mss.TeamCalendarStore.Absence;
import vn.yourhrm.attendance.internal.infra.mss.TeamCalendarStore.Member;
import vn.yourhrm.people.api.EmployeeDirectory.EmployeeLabel;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The manager dashboard (BR-ATT-081, MSS): for the employments in the caller's {@code att.mss.view} scope (optionally
 * one org unit) on a day (default today), who is present, late, absent, not in yet, on leave, on a business trip, working
 * from home or off; the team's requests pending approval; and each member's overtime against the month / year caps
 * (BR-ATT-046/047 ledger). The day status is live: an approved absence first, then the first valid punch attached to
 * the work date against the expected arrival plus the grace, else NOT_YET before that time and ABSENT after it. Late /
 * absent of past days are on the timesheet; this is a "today" view.
 * <p>Dev4 ta-p2-r2 (D-ta-int-03): the dashboard follows daily processing: punches are attached to work dates by
 * {@link PunchAttachment} (an overnight shift owns the next morning's punches, a night shift of yesterday no longer
 * makes the employee "present" today; BR-ATT-013), the expected arrival follows the shift kind (FLEX: the core start,
 * none without core hours; SPLIT: the first block) and the grace is the late grace of the tolerance policy in force
 * ({@link PolicyResolver}, BR-ATT-034 / 083), else the shift's.
 */
@Service
public class MssDashboardService {

    /** Status of a member on the day. */
    public enum DayStatus { PRESENT, LATE, ABSENT, NOT_YET, ON_LEAVE, ON_TRIP, WFH, OFF }

    public record MemberStatus(UUID employmentId, String employeeNo, String fullName, UUID orgUnitId, DayStatus status,
            LocalTime firstIn, LocalTime shiftStart, String absenceKind, String leaveTypeCode, Integer otMonthMin,
            Integer otMonthCapMin, Integer otYearMin, Integer otYearCapMin, String otLevel) {
    }

    public record PendingView(String kind, UUID id, UUID employmentId, LocalDate date, UUID workflowInstanceId) {
    }

    public record Dashboard(LocalDate date, Map<DayStatus, Integer> counts, List<MemberStatus> members,
            Map<String, Integer> pendingCounts, List<PendingView> pending, int otWarnings, int otExceeded) {
    }

    private final TeamCalendarStore team;
    private final MssStore store;
    private final LeaveEntitlements plans;
    private final OvertimeService overtime;
    private final OvertimePolicy policy;
    private final EmploymentLabels labels;
    private final AuthorizationService authz;
    private final BusinessClock clock;
    // Dev4 ta-p2-r2 (D-ta-int-03): the day as daily processing sees it
    private final ShiftPatternStore shiftStore;
    private final PunchStore punchStore;
    private final TimesheetStore timesheets;
    private final ObjectProvider<PolicyResolver> policies;

    public MssDashboardService(TeamCalendarStore team, MssStore store, LeaveEntitlements plans,
            OvertimeService overtime, OvertimePolicy policy, EmploymentLabels labels, AuthorizationService authz,
            BusinessClock clock, ShiftPatternStore shiftStore, PunchStore punchStore, TimesheetStore timesheets,
            ObjectProvider<PolicyResolver> policies) {
        this.shiftStore = shiftStore;
        this.punchStore = punchStore;
        this.timesheets = timesheets;
        this.policies = policies;
        this.policy = policy;
        this.team = team;
        this.store = store;
        this.plans = plans;
        this.overtime = overtime;
        this.labels = labels;
        this.authz = authz;
        this.clock = clock;
    }

    @AttTransactional(readOnly = true)
    public Dashboard dashboard(UUID orgUnitId, LocalDate day) {
        LocalDate today = clock.today();
        LocalDate d = day == null ? today : day;
        var scope = authz.scopeFor(AttendancePermissions.MSS_VIEW, d);
        var leaveScope = authz.scopeFor(AttendancePermissions.LEAVE_REQUEST_VIEW, d);
        Map<UUID, Member> members = new LinkedHashMap<>();
        for (Member m : team.members(d, d, orgUnitId, scope)) {
            if (m.validOn(d)) {
                members.putIfAbsent(m.employmentId(), m);
            }
        }
        Set<UUID> ids = members.keySet();
        Map<UUID, EmployeeLabel> names = labels.of(ids, d);
        Map<UUID, List<Absence>> absences = new LinkedHashMap<>();
        for (Absence a : team.absences(ids, d, d)) {
            if ("APPROVED".equals(a.status()) && a.covers(d)) {
                absences.computeIfAbsent(a.employmentId(), k -> new ArrayList<>()).add(a);
            }
        }
        // Dev4 ta-p2-r2 (D-ta-int-03): punches attached to the work date as daily processing does (BR-ATT-030 /
        // BR-ATT-013: an overnight shift owns the punches of the next morning, a split shift's gap is not work), the
        // expected arrival of the shift kind (FLEX: the core start) and the grace of the tolerance policy in force
        // (BR-ATT-034 / 083; the shift's grace without one)
        Map<UUID, DayView> views = new LinkedHashMap<>();
        for (UUID e : ids) {
            views.put(e, dayView(e, d));
        }

        Map<DayStatus, Integer> counts = new LinkedHashMap<>();
        for (DayStatus s : DayStatus.values()) {
            counts.put(s, 0);
        }
        List<MemberStatus> out = new ArrayList<>();
        int warn = 0;
        int exceeded = 0;
        Map<UUID, Boolean> capsKnown = new java.util.HashMap<>();
        for (Member m : members.values()) {
            UUID e = m.employmentId();
            DayView v = views.get(e);
            PlannedDay p = v.planned();
            LocalDateTime first = v.firstIn();
            LocalDateTime due = v.dueBy();
            LocalDateTime nowThere = LocalDateTime.ofInstant(clock.now(), v.zone());
            Absence absence = absences.getOrDefault(e, List.of()).stream()
                    .filter(a -> !"HOUR".equals(a.unit())).findFirst().orElse(null);
            DayStatus status;
            if (absence != null && absence.share(d) >= 1) {
                status = switch (absence.kind()) {
                    case "TRIP" -> DayStatus.ON_TRIP;
                    case "WFH" -> DayStatus.WFH;
                    default -> DayStatus.ON_LEAVE;
                };
            } else if (p == null || !p.isWorkingDay()) {
                status = first != null ? DayStatus.PRESENT : DayStatus.OFF;
            } else if (first != null) {
                boolean late = due != null && absence == null && first.isAfter(due);
                status = late ? DayStatus.LATE : DayStatus.PRESENT;
            } else if (absence != null) {
                // a half-day absence and no punch yet
                status = switch (absence.kind()) {
                    case "TRIP" -> DayStatus.ON_TRIP;
                    case "WFH" -> DayStatus.WFH;
                    default -> DayStatus.ON_LEAVE;
                };
            } else if (d.isAfter(today)) {
                status = DayStatus.NOT_YET;
            } else {
                // a past day without punches is absent; today (or the night shift that started yesterday) once the
                // expected arrival plus grace has passed; a FLEX shift without core hours only once its band ended
                LocalDateTime limit = due != null ? due : v.bandEnd();
                boolean started = limit == null ? d.isBefore(today) : nowThere.isAfter(limit);
                status = started ? DayStatus.ABSENT : DayStatus.NOT_YET;
            }
            LocalTime shiftStartTime = v.shift() == null ? null : v.shift().layout().start();
            counts.merge(status, 1, Integer::sum);
            boolean typeVisible = leaveScope.covers(m.legalEntityId(), m.orgUnitId(), m.locationId(), e);
            // the legal OT caps checked first outside the transactional OT service: when they are not defined the
            // dashboard shows no cap column rather than failing
            boolean known = capsKnown.computeIfAbsent(m.legalEntityId(), le -> {
                try {
                    policy.limits(le, null, d);
                    return true;
                } catch (ApiException ex) {
                    return false;
                }
            });
            List<CapView> caps = known ? overtime.capsOf(e, d) : List.of();
            CapView month = caps.stream().filter(c -> "MONTH".equals(c.kind())).findFirst().orElse(null);
            CapView year = caps.stream().filter(c -> "YEAR".equals(c.kind())).findFirst().orElse(null);
            String level = worst(month, year);
            if ("WARN".equals(level)) {
                warn++;
            } else if ("EXCEEDED".equals(level)) {
                exceeded++;
            }
            EmployeeLabel l = names.get(e);
            out.add(new MemberStatus(e, l == null ? null : l.employeeNo(), l == null ? null : l.fullName(),
                    m.orgUnitId(), status, first == null ? null : first.toLocalTime(),
                    shiftStartTime, absence == null ? null : absence.kind(),
                    absence != null && typeVisible ? absence.typeCode() : null,
                    month == null ? null : month.usedMin(), month == null ? null : month.capMin(),
                    year == null ? null : year.usedMin(), year == null ? null : year.capMin(), level));
        }
        List<Pending> pending = store.pending(ids);
        Map<String, Integer> pendingCounts = new LinkedHashMap<>();
        for (String k : List.of("LEAVE", "OVERTIME", "CORRECTION", "TRIP", "WFH")) {
            pendingCounts.put(k, 0);
        }
        pending.forEach(x -> pendingCounts.merge(x.kind(), 1, Integer::sum));
        return new Dashboard(d, counts, out, pendingCounts, pending.stream()
                .map(x -> new PendingView(x.kind(), x.id(), x.employmentId(), x.date(), x.workflowInstanceId()))
                .toList(), warn, exceeded);
    }

    // Dev4 ta-p2-r2 (D-ta-int-03) --------------------------------------------------------------------------------

    /**
     * The member's day: planned day and shift, the location zone, the first valid punch attached to the work date,
     * the latest arrival that is not late (expected arrival + grace; null when the shift never makes anyone late) and
     * the end of the shift band.
     */
    record DayView(PlannedDay planned, Shift shift, ZoneId zone, LocalDateTime firstIn, LocalDateTime dueBy,
            LocalDateTime bandEnd) {
    }

    private DayView dayView(UUID employmentId, LocalDate d) {
        ZoneId zone = punchStore.placement(employmentId, d)
                .flatMap(pl -> pl.locationId() == null ? java.util.Optional.empty()
                        : timesheets.locationZone(pl.locationId(), d))
                .map(z -> {
                    try {
                        return ZoneId.of(z);
                    } catch (RuntimeException ex) {
                        return null;
                    }
                }).orElse(BusinessClock.VIETNAM);
        List<PlannedDay> plan = plans.planned(employmentId, d.minusDays(1), d.plusDays(1));
        Map<UUID, ShiftRow> rows = shiftStore.shifts(plan.stream().map(PlannedDay::shiftId)
                .filter(Objects::nonNull).distinct().toList());
        Map<LocalDate, Shift> shiftByDate = new HashMap<>();
        PlannedDay planned = null;
        for (PlannedDay x : plan) {
            if (x.date().equals(d)) {
                planned = x;
            }
            if (x.scheduled() && x.shiftId() != null && rows.containsKey(x.shiftId())) {
                shiftByDate.put(x.date(), shift(rows.get(x.shiftId())));
            }
        }
        Shift shift = planned != null && planned.scheduled() ? shiftByDate.get(d) : null;
        List<Punch> raw = new ArrayList<>();
        for (PunchRow r : punchStore.punchesOfEmployment(employmentId, d.minusDays(1), d.plusDays(1))) {
            if ("VALID".equals(r.validationStatus())) {
                raw.add(new Punch(r.id(), r.punchAt(), r.direction(), "RAW"));
            }
        }
        List<Punch> mine = PunchAttachment.attach(raw, shiftByDate, zone).byDate().getOrDefault(d, List.of());
        LocalDateTime first = mine.stream().map(Punch::at).min(java.util.Comparator.naturalOrder())
                .map(at -> LocalDateTime.ofInstant(at, zone)).orElse(null);
        if (shift == null) {
            return new DayView(planned, null, zone, first, null, null);
        }
        LocalDateTime start = d.atTime(shift.layout().start());
        LocalDateTime bandEnd = start.plusMinutes(shift.layout().spanMinutes());
        LocalDateTime expected;
        if (shift.flex()) {
            // as ShiftKindRules.anchors: a FLEX shift is late only against its core start; without core hours never
            expected = shift.coreStart() == null || shift.coreEnd() == null ? null
                    : start.plusMinutes(shift.layout().offset(shift.coreStart()));
        } else {
            expected = start; // FIXED, and the first block of a SPLIT shift
        }
        int grace = shift.graceInMin();
        PolicyResolver resolver = policies.getIfAvailable();
        if (resolver != null) {
            var tol = resolver.tolerance(employmentId, d).orElse(null);
            if (tol != null && tol.rules() != null && tol.rules().late() != null) {
                grace = tol.rules().late().graceMin();
            }
        }
        return new DayView(planned, shift, zone, first, expected == null ? null : expected.plusMinutes(grace),
                bandEnd);
    }

    /** The day model of a shift row (as daily processing builds it). */
    private static Shift shift(ShiftRow r) {
        var x = r.data();
        List<ShiftLayout.Break> breaks = r.breaks().stream()
                .map(b -> new ShiftLayout.Break(b.start(), b.end(), b.durationMin(), b.paid(), b.flexible(),
                        b.splitGap())).toList();
        return new Shift(r.id(), new ShiftLayout(x.startTime(), x.endTime(), breaks), x.graceInMin(), x.graceOutMin(),
                x.roundingRuleCode(), x.punchWindowBeforeMin(), x.punchWindowAfterMin(), x.minMinutesHalfDay(),
                x.minMinutesFullDay(), x.stdHours(), x.dayValue(), x.shiftGroupCode(), x.shiftKind(),
                x.coreStartTime(), x.coreEndTime());
    }
    // end Dev4 ta-p2-r2

    private static String worst(CapView month, CapView year) {
        List<String> levels = new ArrayList<>();
        if (month != null) {
            levels.add(month.level());
        }
        if (year != null) {
            levels.add(year.level());
        }
        if (levels.stream().anyMatch(s -> Objects.equals(s, "EXCEEDED"))) {
            return "EXCEEDED";
        }
        if (levels.stream().anyMatch(s -> Objects.equals(s, "WARN"))) {
            return "WARN";
        }
        return levels.isEmpty() ? null : "OK";
    }
}
