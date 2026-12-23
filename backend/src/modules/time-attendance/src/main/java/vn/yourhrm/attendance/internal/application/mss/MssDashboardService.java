package vn.yourhrm.attendance.internal.application.mss;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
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
import vn.yourhrm.attendance.internal.infra.mss.MssStore.ShiftStart;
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
 * (BR-ATT-046/047 ledger). The day status is live: an approved absence first, then today's first valid punch against
 * the planned shift start plus its grace, else NOT_YET before that time and ABSENT after it. Late / absent of past
 * days are on the timesheet; this is a "today" view.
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

    public MssDashboardService(TeamCalendarStore team, MssStore store, LeaveEntitlements plans,
            OvertimeService overtime, OvertimePolicy policy, EmploymentLabels labels, AuthorizationService authz,
            BusinessClock clock) {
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
        LocalDateTime now = LocalDateTime.ofInstant(clock.now(), BusinessClock.VIETNAM);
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
        Map<UUID, LocalDateTime> punches = store.firstPunches(ids, d);
        Map<UUID, PlannedDay> planned = new LinkedHashMap<>();
        Set<UUID> shiftIds = new HashSet<>();
        for (UUID e : ids) {
            List<PlannedDay> p = plans.planned(e, d, d);
            if (!p.isEmpty()) {
                planned.put(e, p.getFirst());
                if (p.getFirst().shiftId() != null) {
                    shiftIds.add(p.getFirst().shiftId());
                }
            }
        }
        Map<UUID, ShiftStart> shifts = store.shiftStarts(shiftIds);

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
            PlannedDay p = planned.get(e);
            ShiftStart shift = p == null || p.shiftId() == null ? null : shifts.get(p.shiftId());
            LocalDateTime first = punches.get(e);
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
                boolean late = shift != null && absence == null
                        && first.toLocalTime().isAfter(shift.start().plusMinutes(shift.graceInMin()));
                status = late ? DayStatus.LATE : DayStatus.PRESENT;
            } else if (absence != null) {
                // a half-day absence and no punch yet
                status = switch (absence.kind()) {
                    case "TRIP" -> DayStatus.ON_TRIP;
                    case "WFH" -> DayStatus.WFH;
                    default -> DayStatus.ON_LEAVE;
                };
            } else {
                boolean started = d.isBefore(today) || (d.equals(today) && (shift == null
                        || now.toLocalTime().isAfter(shift.start().plusMinutes(shift.graceInMin()))));
                status = d.isAfter(today) ? DayStatus.NOT_YET : started ? DayStatus.ABSENT : DayStatus.NOT_YET;
            }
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
                    shift == null ? null : shift.start(), absence == null ? null : absence.kind(),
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
