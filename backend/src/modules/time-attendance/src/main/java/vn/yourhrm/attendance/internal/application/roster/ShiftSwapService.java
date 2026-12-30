package vn.yourhrm.attendance.internal.application.roster;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.api.PlannedDaysChanged;
import vn.yourhrm.attendance.internal.application.EmploymentLabels;
import vn.yourhrm.attendance.internal.domain.roster.RosterChecks.Finding;
import vn.yourhrm.attendance.internal.infra.AttOutbox;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.attendance.internal.infra.roster.RosterStore;
import vn.yourhrm.attendance.internal.infra.roster.RosterStore.LineRow;
import vn.yourhrm.attendance.internal.infra.roster.RosterStore.Member;
import vn.yourhrm.attendance.internal.infra.roster.RosterStore.RosterRow;
import vn.yourhrm.attendance.internal.infra.roster.ShiftSwapStore;
import vn.yourhrm.attendance.internal.infra.roster.ShiftSwapStore.NewSwap;
import vn.yourhrm.attendance.internal.infra.roster.ShiftSwapStore.SwapRow;
import vn.yourhrm.attendance.internal.infra.schedule.DaySwapStore;
import vn.yourhrm.attendance.internal.infra.schedule.ShiftPatternStore;
import vn.yourhrm.attendance.internal.infra.schedule.ShiftPatternStore.ShiftRow;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.people.api.EmployeeDirectory.EmployeeLabel;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * Shift swaps between colleagues of a published roster (BR-ATT-019, đổi ca). The requester gives away the planned day
 * {@code requesterDate} and takes the colleague's planned day {@code partnerDate} (the same date to swap the shifts of
 * one day): on each of these dates the two employees' roster lines exchange their day kind and shift.
 *
 * <ol>
 *   <li>The requester (ESS, {@code att.shift_swap.request} with SELF scope) asks; both need lines on both dates in the
 *       same published roster, the requester's day must be a WORK day, the dates must be today or later and outside
 *       CLOSED / LOCKED periods, neither employee may have another pending swap on these dates, the two must be in the
 *       same skill group (same job title as of the requester's date) and the swapped plan must pass the blocking
 *       roster rules (BR-ATT-018). The colleague is notified.</li>
 *   <li>The colleague accepts (the request goes to the shift lead through Core's workflow {@code att.SHIFT_SWAP},
 *       default the line manager of the requester's unit) or declines (the requester is notified).</li>
 *   <li>On approval the lines are swapped ({@code line_version} + 1) when they did not change meanwhile and the
 *       roster rules still pass; else the request is FAILED with the reason. {@code att.PlannedDaysChanged} recomputes
 *       the open days and tells both employees.</li>
 * </ol>
 * The requester may cancel while the request is pending.
 */
@Service
public class ShiftSwapService {

    public record SwapInput(UUID employmentId, LocalDate requesterDate, UUID partnerEmploymentId,
            LocalDate partnerDate, String reason) {
    }

    public record SwapView(UUID id, UUID rosterId, UUID requesterEmploymentId, String requesterLabel,
            LocalDate requesterDate, UUID partnerEmploymentId, String partnerLabel, LocalDate partnerDate,
            String reasonText, String status, String partnerNote, String failureReason, Instant createdAt,
            int version, String myRole) {
    }

    /**
     * A colleague to pick for a swap: display name only, no employee code or contact (D-ta-dev1-09 b, Decree 13 data
     * minimisation; Dev1 ta-p2-r2).
     */
    public record Candidate(UUID employmentId, String displayName, LocalDate workDate, String dayKind,
            String shiftCode) {
    }

    /** A notification to send after commit (see {@link RosterNotifier}). */
    record SwapNotice(UUID tenantId, String template, UUID employmentId, LocalDate workDate, UUID swapId) {
    }

    private final ShiftSwapStore store;
    private final RosterStore rosters;
    private final RosterValidator validator;
    private final ShiftPatternStore shifts;
    private final DaySwapStore periods;
    private final PunchStore employments;
    private final EmploymentLabels labels;
    private final WorkflowService workflow;
    private final AttOutbox outbox;
    private final ApplicationEventPublisher events;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final BusinessClock clock;

    ShiftSwapService(ShiftSwapStore store, RosterStore rosters, RosterValidator validator, ShiftPatternStore shifts,
            DaySwapStore periods, PunchStore employments, EmploymentLabels labels, WorkflowService workflow,
            AttOutbox outbox, ApplicationEventPublisher events, AuthorizationService authz, AuditLog audit,
            BusinessClock clock) {
        this.store = store;
        this.rosters = rosters;
        this.validator = validator;
        this.shifts = shifts;
        this.periods = periods;
        this.employments = employments;
        this.labels = labels;
        this.workflow = workflow;
        this.outbox = outbox;
        this.events = events;
        this.authz = authz;
        this.audit = audit;
        this.clock = clock;
    }

    // ============================================================================================ self-service

    /** The caller's swap requests, as requester or as colleague. */
    @AttTransactional(readOnly = true)
    public List<SwapView> mine() {
        Set<UUID> own = own();
        return views(store.ofEmployments(own), own);
    }

    /**
     * Colleagues of the caller's published roster on {@code date} and their planned day (to pick a swap), by display
     * name only. Only colleagues who may take part (Dev1 ta-p2-r2, D-ta-dev1-09 b): the same skill group as the caller
     * on {@code date} (job title for now) and no pending swap on {@code date}.
     */
    @AttTransactional(readOnly = true)
    public List<Candidate> candidates(UUID employmentId, LocalDate date) {
        UUID me = pick(employmentId);
        if (date == null) {
            throw invalid("date-required", "Give the date");
        }
        LineRow mine = rosters.publishedLines(List.of(me), date, date).stream().findFirst()
                .orElseThrow(() -> invalid("shift-swap-no-roster", "You have no published roster day on " + date));
        UUID myJob = jobTitle(me, date);
        Set<UUID> busy = new HashSet<>();
        List<LineRow> all = rosters.linesOn(mine.rosterId(), date);
        if (!all.isEmpty()) {
            // a pending swap exchanges the lines of both employees on both of its dates
            store.pendingTouching(all.stream().map(LineRow::employmentId).toList(), List.of(date)).forEach(p -> {
                busy.add(p.requesterEmploymentId());
                busy.add(p.partnerEmploymentId());
            });
        }
        List<LineRow> others = all.stream().filter(l -> !l.employmentId().equals(me))
                .filter(l -> !busy.contains(l.employmentId()))
                .filter(l -> {
                    UUID job = myJob == null ? null : jobTitle(l.employmentId(), date);
                    return myJob == null || job == null || job.equals(myJob);
                }).toList();
        Map<UUID, ShiftRow> shiftRows = shifts.shifts(others.stream().map(LineRow::shiftId)
                .filter(Objects::nonNull).distinct().toList());
        List<Candidate> out = new ArrayList<>();
        for (LineRow l : others) {
            out.add(new Candidate(l.employmentId(), displayName(l.employmentId()), date,
                    l.dayKind(), l.shiftId() == null || !shiftRows.containsKey(l.shiftId()) ? null
                            : shiftRows.get(l.shiftId()).data().code()));
        }
        return out;
    }

    @AttTransactional
    public SwapView request(SwapInput in) {
        UUID me = pick(in.employmentId());
        if (in.requesterDate() == null || in.partnerDate() == null || in.partnerEmploymentId() == null) {
            throw invalid("shift-swap-incomplete", "Give your date, the colleague and the colleague's date");
        }
        if (in.reason() == null || in.reason().isBlank()) {
            throw invalid("reason-required", "Give the reason of the swap");
        }
        if (in.partnerEmploymentId().equals(me)) {
            throw invalid("shift-swap-self", "Choose a colleague, not yourself");
        }
        Plan plan = plan(me, in.requesterDate(), in.partnerEmploymentId(), in.partnerDate(), null);
        LineRow give = plan.line(me, in.requesterDate());
        if (!"WORK".equals(give.dayKind())) {
            throw invalid("shift-swap-not-working", "Your day " + in.requesterDate() + " is not a working day");
        }
        if (!store.pendingTouching(List.of(me, in.partnerEmploymentId()), plan.dates()).isEmpty()) {
            throw ApiException.conflict("shift-swap-pending", "A pending shift swap already involves one of these "
                    + "employees on these dates");
        }
        requireValid(plan);
        UUID id = store.insert(new NewSwap(plan.roster().id(), plan.roster().legalEntityId(),
                plan.roster().orgUnitId(), me, in.requesterDate(), in.partnerEmploymentId(), in.partnerDate(),
                plan.versions(), in.reason().strip()));
        events.publishEvent(new SwapNotice(tenant(), RosterNotifications.SHIFT_SWAP_REQUESTED,
                in.partnerEmploymentId(), in.partnerDate(), id));
        auditAction("SHIFT_SWAP_REQUESTED", store.find(id).orElseThrow());
        return view(store.find(id).orElseThrow(), Set.of(me));
    }

    /** The colleague accepts: the request goes to the shift lead (Core workflow). */
    @AttTransactional
    public SwapView accept(UUID id, String note) {
        SwapRow s = locked(id);
        Set<UUID> own = own();
        if (!own.contains(s.partnerEmploymentId())) {
            throw ApiException.notFound("Shift swap request", id);
        }
        if (!"PENDING_PARTNER".equals(s.status())) {
            throw ApiException.conflict("shift-swap-not-pending", "The request is no longer waiting for you");
        }
        Plan plan = plan(s.requesterEmploymentId(), s.requesterDate(), s.partnerEmploymentId(), s.partnerDate(),
                s.lineVersions());
        requireValid(plan);
        store.partnerAnswer(id, "PENDING_APPROVAL", text(note));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("requesterDate", s.requesterDate().toString());
        summary.put("partnerDate", s.partnerDate().toString());
        summary.put("requesterShift", shiftCode(plan.line(s.requesterEmploymentId(), s.requesterDate())));
        summary.put("partnerShift", shiftCode(plan.line(s.partnerEmploymentId(), s.partnerDate())));
        summary.put("reason", s.reasonText());
        EmployeeLabel requester = labels.subject(s.requesterEmploymentId());
        EmployeeLabel partner = labels.subject(s.partnerEmploymentId());
        if (requester != null) {
            summary.put("requester", EmploymentLabels.text(requester));
        }
        if (partner != null) {
            summary.put("partner", EmploymentLabels.text(partner));
        }
        List<Member> where = rosters.assignmentsOn(s.requesterEmploymentId(), s.requesterDate());
        UUID orgUnit = where.isEmpty() ? s.orgUnitId() : where.getFirst().orgUnitId();
        UUID location = where.isEmpty() ? null : where.getFirst().locationId();
        var started = workflow.start(new StartRequest(ShiftSwapCatalogue.PROCESS_SHIFT_SWAP,
                ShiftSwapCatalogue.SUBJECT, id, s.version() + 1, "att-shift-swap-" + id, s.createdBy(),
                employments.personOf(s.requesterEmploymentId()).orElse(null), s.legalEntityId(), orgUnit, location,
                null, summary, Map.of(), Map.of()));
        store.setWorkflow(id, started.instanceId());
        auditAction("SHIFT_SWAP_ACCEPTED", s);
        if ("APPROVED".equals(started.status())) {
            applyOutcome(id, "APPROVED", null);
        }
        return view(store.find(id).orElseThrow(), own);
    }

    @AttTransactional
    public SwapView decline(UUID id, String note) {
        SwapRow s = locked(id);
        Set<UUID> own = own();
        if (!own.contains(s.partnerEmploymentId())) {
            throw ApiException.notFound("Shift swap request", id);
        }
        if (!"PENDING_PARTNER".equals(s.status())) {
            throw ApiException.conflict("shift-swap-not-pending", "The request is no longer waiting for you");
        }
        store.partnerAnswer(id, "DECLINED", text(note));
        events.publishEvent(new SwapNotice(tenant(), RosterNotifications.SHIFT_SWAP_DECLINED,
                s.requesterEmploymentId(), s.requesterDate(), id));
        auditAction("SHIFT_SWAP_DECLINED", s);
        return view(store.find(id).orElseThrow(), own);
    }

    @AttTransactional
    public SwapView cancel(UUID id) {
        SwapRow s = locked(id);
        Set<UUID> own = own();
        if (!own.contains(s.requesterEmploymentId())) {
            throw ApiException.notFound("Shift swap request", id);
        }
        if (!s.pending()) {
            throw ApiException.conflict("shift-swap-not-pending", "Only a pending request can be cancelled");
        }
        store.transition(id, s.status(), "CANCELLED");
        if (s.workflowInstanceId() != null) {
            workflow.cancelByOwner(s.workflowInstanceId(), "Cancelled by the requester");
        }
        auditAction("SHIFT_SWAP_CANCELLED", s);
        return view(store.find(id).orElseThrow(), own);
    }

    // ============================================================================================ shift lead / HR

    @AttTransactional(readOnly = true)
    public List<SwapView> list(UUID orgUnitId, String status, LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            throw invalid("range-required", "Give a date range from <= to");
        }
        List<SwapRow> rows = store.list(orgUnitId, status == null ? null : status.toUpperCase(Locale.ROOT), from, to)
                .stream().filter(s -> authz.can(AttendancePermissions.SHIFT_SWAP_VIEW,
                        new AuthorizationTarget.OrgUnit(s.orgUnitId()))).toList();
        return views(rows, Set.of());
    }

    /** Applies the final workflow outcome (listener); idempotent. */
    @AttTransactional
    public Map<String, Object> applyOutcome(UUID id, String outcome, UUID decidedBy) {
        SwapRow s = locked(id);
        if (!"PENDING_APPROVAL".equals(s.status())) {
            return Map.of("status", s.status());
        }
        if ("REJECTED".equals(outcome)) {
            store.decide(id, "REJECTED", decidedBy, null);
            return Map.of("status", "REJECTED");
        }
        if (!"APPROVED".equals(outcome)) {
            store.decide(id, "CANCELLED", decidedBy, null);
            return Map.of("status", "CANCELLED");
        }
        Plan plan;
        try {
            rosters.lock(s.rosterId());
            plan = plan(s.requesterEmploymentId(), s.requesterDate(), s.partnerEmploymentId(), s.partnerDate(),
                    s.lineVersions());
            requireValid(plan);
        } catch (ApiException e) {
            store.decide(id, "FAILED", decidedBy, e.getMessage() == null ? e.toString() : e.getMessage());
            auditAction("SHIFT_SWAP_FAILED", s);
            return Map.of("status", "FAILED");
        }
        for (Map.Entry<UUID, LineRow> e : plan.swapped().entrySet()) {
            LineRow to = e.getValue();
            rosters.setShift(e.getKey(), to.dayKind(), to.shiftId());
        }
        store.decide(id, "APPROVED", decidedBy, null);
        LocalDate from = plan.dates().first();
        LocalDate to = plan.dates().last();
        for (UUID emp : List.of(s.requesterEmploymentId(), s.partnerEmploymentId())) {
            outbox.publish(new PlannedDaysChanged(tenant(), s.legalEntityId(), emp, "SHIFT_SWAP", id, from, to));
        }
        auditAction("SHIFT_SWAP_APPLIED", s);
        return Map.of("status", "APPROVED");
    }

    // ============================================================================================ planning

    /**
     * The lines of both employees on the dates and the lines after the swap.
     *
     * @param swapped line id → the line with the day kind and shift it takes
     */
    private record Plan(RosterRow roster, Map<String, LineRow> lines, Map<UUID, LineRow> swapped,
            TreeSet<LocalDate> dates) {

        LineRow line(UUID emp, LocalDate d) {
            return lines.get(emp + "@" + d);
        }

        Map<UUID, Integer> versions() {
            Map<UUID, Integer> out = new LinkedHashMap<>();
            lines.values().forEach(l -> out.put(l.id(), l.lineVersion()));
            return out;
        }
    }

    private Plan plan(UUID a, LocalDate da, UUID b, LocalDate db, Map<UUID, Integer> expectedVersions) {
        TreeSet<LocalDate> dates = new TreeSet<>(List.of(da, db));
        if (dates.first().isBefore(clock.today())) {
            throw invalid("shift-swap-past", "Only days from today on can be swapped");
        }
        if (dates.last().toEpochDay() - dates.first().toEpochDay() > 62) {
            throw invalid("shift-swap-too-far", "The two days lie at most 62 days apart");
        }
        List<LineRow> found = rosters.publishedLines(List.of(a, b), dates.first(), dates.last()).stream()
                .filter(l -> dates.contains(l.workDate())).toList();
        Map<String, LineRow> lines = new HashMap<>();
        found.forEach(l -> lines.put(l.employmentId() + "@" + l.workDate(), l));
        LineRow first = lines.get(a + "@" + da);
        if (first == null) {
            throw invalid("shift-swap-no-roster", "You have no published roster day on " + da);
        }
        UUID rosterId = first.rosterId();
        for (UUID emp : List.of(a, b)) {
            for (LocalDate d : dates) {
                LineRow l = lines.get(emp + "@" + d);
                if (l == null || !l.rosterId().equals(rosterId)) {
                    throw invalid("shift-swap-line-missing", "Both employees need a day of the same published roster"
                            + " on " + d);
                }
            }
        }
        RosterRow roster = rosters.find(rosterId).orElseThrow();
        if (!"PUBLISHED".equals(roster.status())) {
            throw ApiException.conflict("roster-not-published", "The roster is no longer published");
        }
        if (expectedVersions != null) {
            for (LineRow l : lines.values()) {
                if (!Objects.equals(expectedVersions.get(l.id()), l.lineVersion())) {
                    throw ApiException.conflict("shift-swap-roster-changed", "The roster changed on " + l.workDate()
                            + " since the request");
                }
            }
        }
        if (periods.inFrozenPeriod(roster.legalEntityId(), dates)) {
            throw ApiException.conflict("period-closed", "A day of the swap lies in a CLOSED or LOCKED attendance "
                    + "period");
        }
        // TA-INTEGRATE: People P2 skill groups (nhóm năng lực); until then the job title as of the requester's date
        UUID jobA = jobTitle(a, da);
        UUID jobB = jobTitle(b, da);
        if (jobA != null && jobB != null && !jobA.equals(jobB)) {
            throw invalid("shift-swap-skill-group", "The colleague is not in the same skill group (job title)");
        }
        Map<UUID, LineRow> swapped = new LinkedHashMap<>();
        boolean differs = false;
        for (LocalDate d : dates) {
            LineRow la = lines.get(a + "@" + d);
            LineRow lb = lines.get(b + "@" + d);
            differs |= !la.dayKind().equals(lb.dayKind()) || !Objects.equals(la.shiftId(), lb.shiftId());
            swapped.put(la.id(), new LineRow(la.id(), la.rosterId(), la.employmentId(), d, lb.shiftId(), lb.dayKind(),
                    la.lineVersion(), la.note()));
            swapped.put(lb.id(), new LineRow(lb.id(), lb.rosterId(), lb.employmentId(), d, la.shiftId(), la.dayKind(),
                    lb.lineVersion(), lb.note()));
        }
        if (!differs) {
            throw invalid("shift-swap-nothing", "The two employees have the same plan on these days");
        }
        return new Plan(roster, lines, swapped, dates);
    }

    /** The swapped plan must pass the blocking roster rules for both employees (BR-ATT-018). */
    private void requireValid(Plan plan) {
        List<LineRow> all = new ArrayList<>();
        for (LineRow l : rosters.lines(plan.roster().id())) {
            all.add(plan.swapped().getOrDefault(l.id(), l));
        }
        Set<UUID> emps = new LinkedHashSet<>();
        plan.swapped().values().forEach(l -> emps.add(l.employmentId()));
        List<Finding> blocking = validator.validate(plan.roster(), all, emps).stream().filter(Finding::blocking)
                .toList();
        if (!blocking.isEmpty()) {
            List<Map<String, Object>> f = new ArrayList<>();
            for (Finding x : blocking) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("workDate", x.workDate() == null ? null : x.workDate().toString());
                m.put("code", x.code());
                m.put("message", x.message());
                f.add(m);
            }
            throw ApiException.unprocessable("shift-swap-invalid", "The swap breaks a roster rule: "
                    + blocking.getFirst().message(), Map.of("findings", f));
        }
    }

    private UUID jobTitle(UUID emp, LocalDate d) {
        return rosters.assignmentsOn(emp, d).stream().map(Member::jobTitleId).filter(Objects::nonNull).findFirst()
                .orElse(null);
    }

    private String shiftCode(LineRow l) {
        if (l == null || l.shiftId() == null) {
            return l == null ? "" : l.dayKind();
        }
        return shifts.shift(l.shiftId()).map(s -> s.data().code()).orElse("");
    }

    // ============================================================================================ helpers

    private Set<UUID> own() {
        Set<UUID> ids = authz.scopeFor(AttendancePermissions.SHIFT_SWAP_REQUEST, clock.today()).employmentIds();
        if (ids.isEmpty()) {
            throw ApiException.notFound("Employee record of the current user", "me");
        }
        return ids;
    }

    private UUID pick(UUID requested) {
        Set<UUID> own = own();
        if (requested != null) {
            if (!own.contains(requested)) {
                throw ApiException.notFound("Employment", requested);
            }
            return requested;
        }
        if (own.size() != 1) {
            throw invalid("employment-required", "You have several employments; choose one");
        }
        return own.iterator().next();
    }

    private SwapRow locked(UUID id) {
        return store.lock(id).orElseThrow(() -> ApiException.notFound("Shift swap request", id));
    }

    private List<SwapView> views(List<SwapRow> rows, Set<UUID> own) {
        return rows.stream().map(s -> view(s, own)).toList();
    }

    private SwapView view(SwapRow s, Set<UUID> own) {
        String role = own.contains(s.requesterEmploymentId()) ? "REQUESTER"
                : own.contains(s.partnerEmploymentId()) ? "PARTNER" : null;
        // Dev1 ta-p2-r2 (D-ta-dev1-09 b): the employee's own list shows names only; the shift lead's keeps the code
        String rl = role != null ? displayName(s.requesterEmploymentId()) : label(s.requesterEmploymentId());
        String pl = role != null ? displayName(s.partnerEmploymentId()) : label(s.partnerEmploymentId());
        return new SwapView(s.id(), s.rosterId(), s.requesterEmploymentId(), rl,
                s.requesterDate(), s.partnerEmploymentId(), pl,
                s.partnerDate(), s.reasonText(), s.status(), s.partnerNote(), s.failureReason(), s.createdAt(),
                s.version(), role);
    }

    // Dev1 ta-p2-r2 (D-ta-dev1-09 b)
    private String displayName(UUID employmentId) {
        EmployeeLabel l = labels.subject(employmentId);
        return l == null ? null : l.fullName();
    }

    private String label(UUID employmentId) {
        EmployeeLabel l = labels.subject(employmentId);
        return l == null ? null : EmploymentLabels.text(l);
    }
    // end Dev1 ta-p2-r2

    private void auditAction(String action, SwapRow s) {
        audit.record(new BusinessAction(action, "att", "shift_swap_request", s.id(), s.legalEntityId(),
                Map.of("requesterDate", s.requesterDate().toString(), "partnerDate", s.partnerDate().toString())));
    }

    private static String text(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        if (s.length() > 1000) {
            throw invalid("note-too-long", "A note has at most 1000 characters");
        }
        return s.strip();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static ApiException invalid(String code, String message) {
        return ApiException.unprocessable(code, message);
    }
}
