package vn.yourhrm.attendance.internal.application.mss;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.EmploymentLabels;
import vn.yourhrm.attendance.internal.application.ess.AttendanceEssService;
import vn.yourhrm.attendance.internal.application.leave.LeaveEntitlements;
import vn.yourhrm.attendance.internal.domain.leave.LeaveRules.PlanDay;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.mss.TeamCalendarStore;
import vn.yourhrm.attendance.internal.infra.mss.TeamCalendarStore.Absence;
import vn.yourhrm.attendance.internal.infra.mss.TeamCalendarStore.Member;
import vn.yourhrm.attendance.internal.infra.mss.TeamCalendarStore.MinStaffing;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.people.api.EmployeeDirectory.EmployeeLabel;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The team absence calendar (BR-ATT-069): for the employments in the caller's {@code att.team_calendar.view} scope
 * (or, in ESS, the colleagues of the employee's own org unit), the approved and pending leave, business trips and WFH
 * of a range, and per org unit and working day the staffing: scheduled, away on approved absences (trip counts as
 * away, WFH and hourly leave do not), away on pending ones, available, and whether it falls under the org unit's
 * minimum ({@code att.team_min_staffing}) now or would if the pending requests were approved.
 *
 * <p>The leave type of a colleague's absence (sick, maternity ...) is shown only to a caller who may view that
 * employment's leave requests ({@code att.leave_request.view}); everyone else sees "away". The ESS view never shows
 * the type.
 */
@Service
public class TeamCalendarService {

    static final int MAX_RANGE_DAYS = 62;

    public record MemberView(UUID employmentId, String employeeNo, String fullName, UUID orgUnitId) {
    }

    /** {@code typeCode} null when the caller may not see it; {@code kind} AWAY in ESS. */
    public record AbsenceView(UUID employmentId, String kind, String typeCode, String status, LocalDate startDate,
            LocalDate endDate, String startPart, String endPart, String unit) {
    }

    public record DayStaffing(LocalDate date, UUID orgUnitId, int scheduled, BigDecimal awayApproved,
            BigDecimal awayPending, BigDecimal available, Integer minAvailable, boolean underMinimum,
            boolean underMinimumIfPendingApproved) {
    }

    public record TeamCalendar(LocalDate from, LocalDate to, List<MemberView> members, List<AbsenceView> absences,
            List<DayStaffing> staffing) {
    }

    public record MinStaffingInput(UUID legalEntityId, UUID orgUnitId, Integer minAvailable, LocalDate validFrom,
            LocalDate validTo, String note) {
    }

    private final TeamCalendarStore store;
    private final LeaveEntitlements plans;
    private final EmploymentLabels labels;
    private final AuthorizationService authz;
    private final BusinessClock clock;
    private final PunchStore punches;
    private final ObjectProvider<AttendanceEssService> me;

    public TeamCalendarService(TeamCalendarStore store, LeaveEntitlements plans, EmploymentLabels labels,
            AuthorizationService authz, BusinessClock clock, PunchStore punches,
            ObjectProvider<AttendanceEssService> me) {
        this.store = store;
        this.plans = plans;
        this.labels = labels;
        this.authz = authz;
        this.clock = clock;
        this.punches = punches;
        this.me = me;
    }

    /** Manager / HR view, in the caller's scope; optionally one org unit. */
    @AttTransactional(readOnly = true)
    public TeamCalendar calendar(UUID orgUnitId, LocalDate from, LocalDate to) {
        range(from, to);
        ScopePredicate scope = authz.scopeFor(AttendancePermissions.TEAM_CALENDAR_VIEW, to);
        List<Member> members = store.members(from, to, orgUnitId, scope);
        ScopePredicate leaveScope = authz.scopeFor(AttendancePermissions.LEAVE_REQUEST_VIEW, to);
        Map<UUID, Member> lastLine = lastLine(members);
        Map<UUID, EmployeeLabel> names = labels.of(lastLine.keySet(), to);
        List<MemberView> views = lastLine.values().stream().map(m -> {
            EmployeeLabel l = names.get(m.employmentId());
            return new MemberView(m.employmentId(), l == null ? null : l.employeeNo(),
                    l == null ? null : l.fullName(), m.orgUnitId());
        }).toList();
        List<Absence> absences = store.absences(lastLine.keySet(), from, to);
        List<AbsenceView> out = absences.stream().map(a -> {
            Member m = lastLine.get(a.employmentId());
            boolean typeVisible = leaveScope.covers(m.legalEntityId(), m.orgUnitId(), m.locationId(),
                    m.employmentId());
            return new AbsenceView(a.employmentId(), a.kind(), typeVisible ? a.typeCode() : null, a.status(),
                    a.startDate(), a.endDate(), a.startPart(), a.endPart(), a.unit());
        }).toList();
        return new TeamCalendar(from, to, views, out, staffing(members, absences, from, to));
    }

    /**
     * ESS view: the colleagues of the employee's org unit (as of {@code to}), their approved and pending absences as
     * "away" (no type), and the staffing of that unit.
     */
    @AttTransactional(readOnly = true)
    public TeamCalendar myTeam(UUID requestedEmployment, LocalDate from, LocalDate to) {
        range(from, to);
        UUID own = me.getObject().employment(requestedEmployment);
        PunchStore.Placement p = punches.placement(own, to).orElseThrow(() -> ApiException.notFound("Employment", own));
        if (p.orgUnitId() == null) {
            return new TeamCalendar(from, to, List.of(), List.of(), List.of());
        }
        ScopePredicate unit = new ScopePredicate(false, Set.of(), Set.of(p.orgUnitId()), Set.of(), Set.of());
        List<Member> members = store.members(from, to, p.orgUnitId(), unit);
        Map<UUID, Member> lastLine = lastLine(members);
        List<MemberView> views = new ArrayList<>();
        for (Member m : lastLine.values()) {
            // TA-INTEGRATE: People (colleague directory for ESS) - labels.subject is People's unscoped approval label
            EmployeeLabel l = labels.subject(m.employmentId());
            views.add(new MemberView(m.employmentId(), l == null ? null : l.employeeNo(),
                    l == null ? null : l.fullName(), m.orgUnitId()));
        }
        List<Absence> absences = store.absences(lastLine.keySet(), from, to);
        List<AbsenceView> out = absences.stream().filter(a -> !"WFH".equals(a.kind()))
                .map(a -> new AbsenceView(a.employmentId(), a.employmentId().equals(own) ? a.kind() : "AWAY",
                        a.employmentId().equals(own) ? a.typeCode() : null, a.status(), a.startDate(), a.endDate(),
                        a.startPart(), a.endPart(), a.unit()))
                .toList();
        return new TeamCalendar(from, to, views, out, staffing(members, absences, from, to));
    }

    // ---------------------------------------------------------------------------------------- min staffing

    @AttTransactional(readOnly = true)
    public List<MinStaffing> minStaffing(UUID orgUnitId) {
        return store.minStaffingIn(authz.scopeFor(AttendancePermissions.TEAM_CALENDAR_CONFIG, clock.today()),
                orgUnitId);
    }

    /** Sets the minimum of an org unit from {@code validFrom}; an open earlier setting ends the day before. */
    @AttTransactional
    public MinStaffing setMinStaffing(MinStaffingInput in) {
        if (in.orgUnitId() == null || in.legalEntityId() == null || in.validFrom() == null
                || in.minAvailable() == null) {
            throw ApiException.unprocessable("fields-required",
                    "legalEntityId, orgUnitId, minAvailable and validFrom are required");
        }
        if (in.minAvailable() < 0 || in.minAvailable() > 100000) {
            throw ApiException.unprocessable("invalid-min", "minAvailable is between 0 and 100000");
        }
        if (in.validTo() != null && !in.validTo().isAfter(in.validFrom())) {
            throw ApiException.unprocessable("invalid-range", "validTo is after validFrom");
        }
        if (!authz.can(AttendancePermissions.TEAM_CALENDAR_CONFIG, new AuthorizationTarget.OrgUnit(in.orgUnitId()),
                in.validFrom())) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "org-unit-not-in-scope",
                    "The org unit is outside your data scope");
        }
        store.endOpenBefore(in.orgUnitId(), in.validFrom());
        String note = in.note() == null || in.note().isBlank() ? null : in.note().strip();
        UUID id;
        try {
            id = store.insertMin(in.legalEntityId(), in.orgUnitId(), in.minAvailable(), in.validFrom(), in.validTo(),
                    note);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            throw ApiException.conflict("min-staffing-overlap",
                    "A later minimum of this org unit overlaps the range; delete or end it first");
        }
        return store.findMin(id).orElseThrow();
    }

    @AttTransactional
    public void deleteMinStaffing(UUID id) {
        MinStaffing m = store.findMin(id).orElseThrow(() -> ApiException.notFound("Minimum staffing", id));
        if (!authz.can(AttendancePermissions.TEAM_CALENDAR_CONFIG, new AuthorizationTarget.OrgUnit(m.orgUnitId()),
                m.validFrom())) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "org-unit-not-in-scope",
                    "The org unit is outside your data scope");
        }
        store.deleteMin(id);
    }

    // ------------------------------------------------------------------------------------------- helpers

    /** Per org unit and day: scheduled members, away (approved / pending), available, minimum. */
    List<DayStaffing> staffing(List<Member> members, List<Absence> absences, LocalDate from, LocalDate to) {
        Map<UUID, List<Absence>> byEmployment = new HashMap<>();
        for (Absence a : absences) {
            if (!"WFH".equals(a.kind())) {
                byEmployment.computeIfAbsent(a.employmentId(), k -> new ArrayList<>()).add(a);
            }
        }
        record Key(UUID orgUnitId, LocalDate date) {
        }
        record Acc(int[] scheduled, double[] approved, double[] pending) {
        }
        Map<Key, Acc> acc = new TreeMap<>((a, b) -> {
            int c = a.date().compareTo(b.date());
            return c != 0 ? c : a.orgUnitId().compareTo(b.orgUnitId());
        });
        Map<UUID, List<PlanDay>> planCache = new HashMap<>();
        for (Member m : members) {
            List<PlanDay> plan = planCache.computeIfAbsent(m.employmentId(), e -> plans.plan(e, from, to));
            for (PlanDay d : plan) {
                if (!d.workingDay() || !m.validOn(d.date())) {
                    continue;
                }
                Acc a = acc.computeIfAbsent(new Key(m.orgUnitId(), d.date()),
                        k -> new Acc(new int[1], new double[1], new double[1]));
                a.scheduled()[0]++;
                double approved = 0;
                double pending = 0;
                for (Absence ab : byEmployment.getOrDefault(m.employmentId(), List.of())) {
                    double s = ab.share(d.date());
                    if ("APPROVED".equals(ab.status())) {
                        approved += s;
                    } else {
                        pending += s;
                    }
                }
                approved = Math.min(1, approved);
                pending = Math.min(1 - approved, pending);
                a.approved()[0] += approved;
                a.pending()[0] += pending;
            }
        }
        Set<UUID> units = new HashSet<>();
        acc.keySet().forEach(k -> units.add(k.orgUnitId()));
        List<MinStaffing> mins = store.minStaffing(units, from, to);
        List<DayStaffing> out = new ArrayList<>();
        acc.forEach((k, a) -> {
            Integer min = mins.stream().filter(x -> x.orgUnitId().equals(k.orgUnitId()) && x.validOn(k.date()))
                    .map(MinStaffing::minAvailable).findFirst().orElse(null);
            BigDecimal approved = BigDecimal.valueOf(a.approved()[0]);
            BigDecimal pending = BigDecimal.valueOf(a.pending()[0]);
            BigDecimal available = BigDecimal.valueOf(a.scheduled()[0]).subtract(approved);
            boolean under = min != null && available.compareTo(BigDecimal.valueOf(min)) < 0;
            boolean underIfPending = min != null
                    && available.subtract(pending).compareTo(BigDecimal.valueOf(min)) < 0;
            out.add(new DayStaffing(k.date(), k.orgUnitId(), a.scheduled()[0], approved.stripTrailingZeros(),
                    pending.stripTrailingZeros(), available.stripTrailingZeros(), min, under, underIfPending));
        });
        return out;
    }

    /** The latest line of each employment in the range (for its label and data scope). */
    private static Map<UUID, Member> lastLine(List<Member> members) {
        Map<UUID, Member> out = new LinkedHashMap<>();
        for (Member m : members) {
            Member prev = out.get(m.employmentId());
            if (prev == null || m.validFrom().isAfter(prev.validFrom())) {
                out.put(m.employmentId(), m);
            }
        }
        return out;
    }

    private static void range(LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            throw ApiException.unprocessable("invalid-range", "Give from and to (to on or after from)");
        }
        if (ChronoUnit.DAYS.between(from, to) >= MAX_RANGE_DAYS) {
            throw ApiException.unprocessable("range-too-long", "The range is at most " + MAX_RANGE_DAYS + " days");
        }
    }
}
