package vn.yourhrm.attendance.internal.application.roster;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.api.PlannedDaysChanged;
import vn.yourhrm.attendance.api.WorkSchedules.PlannedDay;
import vn.yourhrm.attendance.internal.application.EmploymentLabels;
import vn.yourhrm.attendance.internal.application.schedule.WorkScheduleResolver;
import vn.yourhrm.attendance.internal.domain.roster.RosterChecks.Finding;
import vn.yourhrm.attendance.internal.infra.AttOutbox;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.attendance.internal.infra.roster.RosterStore;
import vn.yourhrm.attendance.internal.infra.roster.RosterStore.LineData;
import vn.yourhrm.attendance.internal.infra.roster.RosterStore.LineRow;
import vn.yourhrm.attendance.internal.infra.roster.RosterStore.Member;
import vn.yourhrm.attendance.internal.infra.roster.RosterStore.RosterRow;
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

/**
 * Rosters (phân ca, BR-ATT-017) of an org unit, optionally narrowed to a location, for a period of at most 63 days:
 * create, copy from an earlier roster, fill from the employees' schedule patterns, edit lines, validate (BR-ATT-018)
 * and publish. Only PUBLISHED lines reach the plan ({@link vn.yourhrm.attendance.internal.application.schedule
 * .PlanOverlays}); they replace the pattern's day kind and shift of that day.
 *
 * <ul>
 *   <li>Publishing validates the roster; blocking findings need {@code att.roster.override} and a reason (kept on the
 *       roster and in the audit). A line of another published roster for the same employment and date, or a date in a
 *       CLOSED / LOCKED period of the legal entity, refuses the publication.</li>
 *   <li>Lines of a published roster may still change on open days: the changed employments are validated again (same
 *       override rule), {@code line_version} goes up and the employees are told.</li>
 *   <li>Each publication, change or cancellation of a published roster publishes {@code att.PlannedDaysChanged} per
 *       employment; daily processing recomputes the open days, and the employee is notified.</li>
 * </ul>
 * Data scope: the roster's org unit.
 */
@Service
public class RosterService {

    public record RosterInput(UUID legalEntityId, UUID orgUnitId, UUID locationId, LocalDate periodStart,
            LocalDate periodEnd, String name) {
    }

    public record LineInput(UUID employmentId, LocalDate workDate, String dayKind, UUID shiftId, String shiftCode,
            String note) {
    }

    public record LineKey(UUID employmentId, LocalDate workDate) {
    }

    public record LinesInput(int version, List<LineInput> lines, List<LineKey> remove, String overrideReason) {
    }

    public record FindingView(UUID employmentId, String employeeLabel, LocalDate workDate, String code,
            String severity, String message) {
    }

    public record LineView(UUID id, UUID employmentId, String employeeLabel, LocalDate workDate, String dayKind,
            UUID shiftId, String shiftCode, int lineVersion, String note) {
    }

    public record RosterSummary(UUID id, UUID legalEntityId, UUID orgUnitId, UUID locationId, LocalDate periodStart,
            LocalDate periodEnd, String name, String status, UUID copiedFromId, Instant validatedAt,
            Integer findingCount, Integer blockingCount, String overrideReason, String cancelReason,
            Instant publishedAt, int version) {
    }

    public record RosterView(RosterSummary roster, List<LineView> lines) {
    }

    public record ValidationView(UUID rosterId, int findingCount, int blockingCount, List<FindingView> findings) {
    }

    public record CopyResult(RosterView roster, int copiedLines, int skippedLines) {
    }

    private static final Set<String> DAY_KINDS = Set.of("WORK", "REST", "OFF");
    static final int MAX_SPAN_DAYS = 62;

    private final RosterStore store;
    private final RosterValidator validator;
    private final WorkScheduleResolver schedules;
    private final ShiftPatternStore shifts;
    private final DaySwapStore periods;
    private final PunchStore employments;
    private final EmploymentLabels labels;
    private final AttOutbox outbox;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final BusinessClock clock;

    RosterService(RosterStore store, RosterValidator validator, WorkScheduleResolver schedules,
            ShiftPatternStore shifts, DaySwapStore periods, PunchStore employments, EmploymentLabels labels,
            AttOutbox outbox, AuthorizationService authz, AuditLog audit, BusinessClock clock) {
        this.store = store;
        this.validator = validator;
        this.schedules = schedules;
        this.shifts = shifts;
        this.periods = periods;
        this.employments = employments;
        this.labels = labels;
        this.outbox = outbox;
        this.authz = authz;
        this.audit = audit;
        this.clock = clock;
    }

    // ============================================================================================ reads

    @AttTransactional(readOnly = true)
    public List<RosterSummary> list(UUID legalEntityId, UUID orgUnitId, String status, LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            throw invalid("range-required", "Give a date range from <= to");
        }
        return store.list(legalEntityId, orgUnitId, status == null ? null : status.toUpperCase(Locale.ROOT), from, to)
                .stream().filter(r -> can(AttendancePermissions.ROSTER_VIEW, r)).map(RosterService::summary).toList();
    }

    @AttTransactional(readOnly = true)
    public RosterView get(UUID id) {
        RosterRow r = roster(id, false);
        require(AttendancePermissions.ROSTER_VIEW, r);
        return view(r);
    }

    // ============================================================================================ writes

    @AttTransactional
    public RosterView create(RosterInput in) {
        if (in.legalEntityId() == null || in.orgUnitId() == null || in.periodStart() == null
                || in.periodEnd() == null) {
            throw invalid("roster-incomplete", "The legal entity, the org unit and the period are required");
        }
        span(in.periodStart(), in.periodEnd());
        require(AttendancePermissions.ROSTER_UPDATE, in.orgUnitId());
        UUID id = store.insert(in.legalEntityId(), in.orgUnitId(), in.locationId(), in.periodStart(), in.periodEnd(),
                name(in.name()), null);
        RosterRow r = store.find(id).orElseThrow();
        auditAction("ROSTER_CREATED", r, Map.of("periodStart", r.periodStart().toString()));
        return view(r);
    }

    /**
     * Copies the lines of roster {@code sourceId} into a new DRAFT roster starting on {@code periodStart} (same length,
     * org unit and location); every line moves by the same number of days. Lines of employees not employed on the new
     * date are left out.
     */
    @AttTransactional
    public CopyResult copy(UUID sourceId, LocalDate periodStart, String name) {
        RosterRow src = roster(sourceId, false);
        require(AttendancePermissions.ROSTER_VIEW, src);
        require(AttendancePermissions.ROSTER_UPDATE, src.orgUnitId());
        if (periodStart == null) {
            throw invalid("period-start-required", "Give the first day of the new roster");
        }
        long shift = periodStart.toEpochDay() - src.periodStart().toEpochDay();
        LocalDate end = src.periodEnd().plusDays(shift);
        UUID id = store.insert(src.legalEntityId(), src.orgUnitId(), src.locationId(), periodStart, end,
                name == null || name.isBlank() ? src.name() : name.strip(), src.id());
        int copied = 0;
        int skipped = 0;
        for (LineRow l : store.lines(src.id())) {
            LocalDate d = l.workDate().plusDays(shift);
            var facts = employments.employment(l.employmentId());
            if (facts.isPresent() && !facts.get().employedOn(d)) {
                skipped++;
                continue;
            }
            store.upsert(id, new LineData(l.employmentId(), d, l.dayKind(), l.shiftId(), l.note()), false);
            copied++;
        }
        RosterRow r = store.find(id).orElseThrow();
        auditAction("ROSTER_COPIED", r, Map.of("copiedFrom", src.id().toString(), "lines", copied));
        return new CopyResult(view(r), copied, skipped);
    }

    /**
     * Fills a DRAFT roster from the schedule patterns of its employees (those of the org unit / location in the period,
     * or {@code employmentIds}): one line per scheduled day that has none yet. Holidays and substitute days get no
     * line (the pattern and the holiday rules keep applying).
     */
    @AttTransactional
    public RosterView fill(UUID id, Collection<UUID> employmentIds, int version) {
        RosterRow r = roster(id, true);
        require(AttendancePermissions.ROSTER_UPDATE, r);
        if (!"DRAFT".equals(r.status())) {
            throw ApiException.conflict("roster-not-draft", "Only a DRAFT roster can be filled from the patterns");
        }
        if (!store.touch(id, version)) {
            throw stale();
        }
        Set<UUID> emps = new LinkedHashSet<>();
        if (employmentIds == null || employmentIds.isEmpty()) {
            store.members(r.orgUnitId(), r.locationId(), r.periodStart(), r.periodEnd()).stream()
                    .filter(m -> m.legalEntityId().equals(r.legalEntityId())).map(Member::employmentId)
                    .forEach(emps::add);
        } else {
            emps.addAll(employmentIds);
        }
        int added = 0;
        for (UUID emp : emps) {
            for (PlannedDay p : schedules.plan(emp, r.periodStart(), r.periodEnd())) {
                if (!p.scheduled() || p.holiday() != null || p.substituteForDate() != null
                        || !r.legalEntityId().equals(p.legalEntityId())
                        || store.line(id, emp, p.date()).isPresent()) {
                    continue;
                }
                boolean work = "WORK".equals(p.dayKind()) && p.shiftId() != null;
                String kind = work ? "WORK" : ("REST".equals(p.dayKind()) ? "REST" : "OFF");
                store.upsert(id, new LineData(emp, p.date(), kind, work ? p.shiftId() : null, null), false);
                added++;
            }
        }
        auditAction("ROSTER_FILLED", r, Map.of("lines", added));
        return view(store.find(id).orElseThrow());
    }

    /**
     * Writes and removes lines. On a PUBLISHED roster the days must be open, the changed employments are validated
     * again (blocking findings need the override permission and a reason) and the employees are told.
     */
    @AttTransactional
    public RosterView putLines(UUID id, LinesInput in) {
        RosterRow r = roster(id, true);
        require(AttendancePermissions.ROSTER_UPDATE, r);
        if ("CANCELLED".equals(r.status())) {
            throw ApiException.conflict("roster-cancelled", "The roster is cancelled");
        }
        boolean published = "PUBLISHED".equals(r.status());
        if (!store.touch(id, in.version())) {
            throw stale();
        }
        Map<UUID, ShiftRow> byId = new java.util.HashMap<>();
        Map<String, ShiftRow> byCode = new java.util.HashMap<>();
        for (ShiftRow s : shifts.shifts()) {
            byId.put(s.id(), s);
            byCode.put(s.data().code(), s);
        }
        Map<UUID, TreeMap<LocalDate, Boolean>> changed = new LinkedHashMap<>();
        for (LineInput l : in.lines() == null ? List.<LineInput>of() : in.lines()) {
            LineData d = lineData(r, l, byId, byCode);
            if (store.upsert(id, d, published)) {
                changed.computeIfAbsent(d.employmentId(), k -> new TreeMap<>()).put(d.workDate(), true);
            }
        }
        for (LineKey k : in.remove() == null ? List.<LineKey>of() : in.remove()) {
            if (k.employmentId() != null && k.workDate() != null && store.delete(id, k.employmentId(), k.workDate())) {
                changed.computeIfAbsent(k.employmentId(), x -> new TreeMap<>()).put(k.workDate(), true);
            }
        }
        if (published && !changed.isEmpty()) {
            List<LocalDate> dates = changed.values().stream().flatMap(m -> m.keySet().stream()).distinct().toList();
            requireOpen(r, dates);
            requireNoClash(r);
            List<Finding> findings = validator.validate(r, store.lines(id), changed.keySet());
            String reason = overrideIfBlocking(r, findings, in.overrideReason());
            if (reason != null) {
                store.setOverrideReason(id, reason);
            }
            changed.forEach((emp, ds) -> outbox.publish(new PlannedDaysChanged(tenant(), r.legalEntityId(), emp,
                    "ROSTER_LINE_CHANGED", id, ds.firstKey(), ds.lastKey())));
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("employments", changed.size());
            if (reason != null) {
                details.put("overrideReason", reason);
                details.put("overriddenCodes", blockingCodes(findings)); // Dev1 ta-p2-r2 (D-ta-dev1-02)
            }
            auditAction("ROSTER_LINES_CHANGED", r, details);
        }
        return view(store.find(id).orElseThrow());
    }

    /** Runs the validation and keeps its counts on the roster (BR-ATT-018). */
    @AttTransactional
    public ValidationView validate(UUID id) {
        RosterRow r = roster(id, false);
        require(AttendancePermissions.ROSTER_UPDATE, r);
        List<Finding> findings = validator.validate(r, store.lines(id), null);
        int blocking = (int) findings.stream().filter(Finding::blocking).count();
        store.setValidation(id, findings.size(), blocking);
        return new ValidationView(id, findings.size(), blocking, findingViews(findings, r.periodStart()));
    }

    @AttTransactional
    public RosterView publish(UUID id, int version, String overrideReason) {
        RosterRow r = roster(id, true);
        require(AttendancePermissions.ROSTER_PUBLISH, r);
        if (!"DRAFT".equals(r.status())) {
            throw ApiException.conflict("roster-not-draft", "Only a DRAFT roster can be published");
        }
        if (r.version() != version) {
            throw stale();
        }
        List<LineRow> lines = store.lines(id);
        if (lines.isEmpty()) {
            throw invalid("roster-empty", "The roster has no lines");
        }
        requireOpen(r, lines.stream().map(LineRow::workDate).distinct().toList());
        requireNoClash(r);
        List<Finding> findings = validator.validate(r, lines, null);
        String reason = overrideIfBlocking(r, findings, overrideReason);
        store.publish(id, reason);
        store.setValidation(id, findings.size(), (int) findings.stream().filter(Finding::blocking).count());
        lines.stream().collect(Collectors.groupingBy(LineRow::employmentId)).forEach((emp, ls) -> {
            LocalDate from = ls.stream().map(LineRow::workDate).min(LocalDate::compareTo).orElseThrow();
            LocalDate to = ls.stream().map(LineRow::workDate).max(LocalDate::compareTo).orElseThrow();
            outbox.publish(new PlannedDaysChanged(tenant(), r.legalEntityId(), emp, "ROSTER_PUBLISHED", id, from, to));
        });
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("lines", lines.size());
        details.put("findings", findings.size());
        if (reason != null) {
            details.put("overrideReason", reason);
            details.put("overriddenCodes", blockingCodes(findings)); // Dev1 ta-p2-r2 (D-ta-dev1-02)
        }
        auditAction("ROSTER_PUBLISHED", r, details);
        return view(store.find(id).orElseThrow());
    }

    /** Cancels a roster; a published one only when none of its days lies in a CLOSED / LOCKED period. */
    @AttTransactional
    public RosterView cancel(UUID id, int version, String reason) {
        RosterRow r = roster(id, true);
        boolean published = "PUBLISHED".equals(r.status());
        require(published ? AttendancePermissions.ROSTER_PUBLISH : AttendancePermissions.ROSTER_UPDATE, r);
        if ("CANCELLED".equals(r.status())) {
            throw ApiException.conflict("roster-cancelled", "The roster is already cancelled");
        }
        if (reason == null || reason.isBlank()) {
            throw invalid("reason-required", "Give the reason of the cancellation");
        }
        if (r.version() != version) {
            throw stale();
        }
        List<LineRow> lines = store.lines(id);
        if (published) {
            requireOpen(r, lines.stream().map(LineRow::workDate).distinct().toList());
        }
        store.cancel(id, reason.strip());
        if (published) {
            lines.stream().collect(Collectors.groupingBy(LineRow::employmentId)).forEach((emp, ls) -> outbox.publish(
                    new PlannedDaysChanged(tenant(), r.legalEntityId(), emp, "ROSTER_CANCELLED", id,
                            ls.stream().map(LineRow::workDate).min(LocalDate::compareTo).orElseThrow(),
                            ls.stream().map(LineRow::workDate).max(LocalDate::compareTo).orElseThrow())));
        }
        auditAction("ROSTER_CANCELLED", r, Map.of("reason", reason.strip()));
        return view(store.find(id).orElseThrow());
    }

    // ============================================================================================ helpers

    private LineData lineData(RosterRow r, LineInput l, Map<UUID, ShiftRow> byId, Map<String, ShiftRow> byCode) {
        if (l.employmentId() == null || l.workDate() == null) {
            throw invalid("roster-line-incomplete", "Each line needs the employment and the date");
        }
        if (l.workDate().isBefore(r.periodStart()) || l.workDate().isAfter(r.periodEnd())) {
            throw invalid("roster-line-outside-period", "The date " + l.workDate() + " lies outside the roster");
        }
        String kind = l.dayKind() == null ? "WORK" : l.dayKind().strip().toUpperCase(Locale.ROOT);
        if (!DAY_KINDS.contains(kind)) {
            throw invalid("roster-line-day-kind", "The day kind is WORK, REST or OFF");
        }
        ShiftRow s = null;
        if ("WORK".equals(kind)) {
            s = l.shiftId() != null ? byId.get(l.shiftId())
                    : l.shiftCode() == null ? null : byCode.get(l.shiftCode().strip().toUpperCase(Locale.ROOT));
            if (s == null) {
                throw invalid("roster-line-shift", "A WORK line needs an existing shift (" + l.workDate() + ")");
            }
            if (!"ACTIVE".equals(s.status())) {
                throw invalid("shift-inactive", "Shift " + s.data().code() + " is not active");
            }
        }
        List<Member> where = store.assignmentsOn(l.employmentId(), l.workDate());
        if (!where.isEmpty() && where.stream().noneMatch(m -> m.legalEntityId().equals(r.legalEntityId()))) {
            throw invalid("employment-not-in-legal-entity", "The employment does not work for the roster's legal "
                    + "entity on " + l.workDate());
        }
        String note = l.note() == null || l.note().isBlank() ? null : l.note().strip();
        if (note != null && note.length() > 500) {
            throw invalid("note-too-long", "A note has at most 500 characters");
        }
        return new LineData(l.employmentId(), l.workDate(), kind, s == null ? null : s.id(), note);
    }

    // Dev1 ta-p2-r2 (D-ta-dev1-02): which blocking rules an override set aside (e.g. weekly-rest-missing), for audits
    private static String blockingCodes(List<Finding> findings) {
        return findings.stream().filter(Finding::blocking).map(Finding::code).distinct().sorted()
                .collect(Collectors.joining(","));
    }
    // end Dev1 ta-p2-r2

    /** @return the override reason when there are blocking findings (permission and reason checked), else null */
    private String overrideIfBlocking(RosterRow r, List<Finding> findings, String reason) {
        if (findings.stream().noneMatch(Finding::blocking)) {
            return null;
        }
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("roster-invalid", "The roster has blocking "
                    + "validation findings; correct them or publish with an override reason",
                    Map.of("findings", findingMaps(findings)));
        }
        require(AttendancePermissions.ROSTER_OVERRIDE, r);
        return reason.strip();
    }

    private void requireOpen(RosterRow r, List<LocalDate> dates) {
        if (!dates.isEmpty() && periods.inFrozenPeriod(r.legalEntityId(), dates)) {
            throw ApiException.conflict("period-closed", "A day of the roster lies in a CLOSED or LOCKED attendance"
                    + " period of the legal entity; reopen the period first");
        }
    }

    private void requireNoClash(RosterRow r) {
        List<LineRow> clashes = store.publishedClashes(r.id());
        if (!clashes.isEmpty()) {
            LineRow c = clashes.getFirst();
            throw new ApiException(HttpStatus.CONFLICT, "roster-overlap", clashes.size() + " day(s) are already "
                    + "planned in another published roster (first: " + c.workDate() + ")",
                    Map.of("rosterId", c.rosterId().toString(), "employmentId", c.employmentId().toString(),
                            "workDate", c.workDate().toString()));
        }
    }

    private RosterView view(RosterRow r) {
        List<LineRow> lines = store.lines(r.id());
        Set<UUID> shiftIds = new HashSet<>();
        lines.stream().map(LineRow::shiftId).filter(Objects::nonNull).forEach(shiftIds::add);
        Map<UUID, ShiftRow> shiftRows = shifts.shifts(shiftIds);
        Map<UUID, EmployeeLabel> names = labels.of(lines.stream().map(LineRow::employmentId).distinct().toList(),
                r.periodStart());
        return new RosterView(summary(r), lines.stream().map(l -> new LineView(l.id(), l.employmentId(),
                label(names, l.employmentId()), l.workDate(), l.dayKind(), l.shiftId(),
                l.shiftId() == null || !shiftRows.containsKey(l.shiftId()) ? null
                        : shiftRows.get(l.shiftId()).data().code(),
                l.lineVersion(), l.note())).toList());
    }

    private List<FindingView> findingViews(List<Finding> findings, LocalDate asOf) {
        Map<UUID, EmployeeLabel> names = labels.of(findings.stream().map(Finding::employmentId)
                .filter(Objects::nonNull).distinct().toList(), asOf);
        return findings.stream().map(f -> new FindingView(f.employmentId(),
                f.employmentId() == null ? null : label(names, f.employmentId()), f.workDate(), f.code(),
                f.severity().name(), f.message())).toList();
    }

    private static List<Map<String, Object>> findingMaps(List<Finding> findings) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Finding f : findings) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("employmentId", f.employmentId() == null ? null : f.employmentId().toString());
            m.put("workDate", f.workDate() == null ? null : f.workDate().toString());
            m.put("code", f.code());
            m.put("severity", f.severity().name());
            m.put("message", f.message());
            out.add(m);
        }
        return out;
    }

    private static String label(Map<UUID, EmployeeLabel> names, UUID emp) {
        EmployeeLabel l = names.get(emp);
        return l == null ? null : EmploymentLabels.text(l);
    }

    static RosterSummary summary(RosterRow r) {
        return new RosterSummary(r.id(), r.legalEntityId(), r.orgUnitId(), r.locationId(), r.periodStart(),
                r.periodEnd(), r.name(), r.status(), r.copiedFromId(), r.validatedAt(), r.findingCount(),
                r.blockingCount(), r.overrideReason(), r.cancelReason(), r.publishedAt(), r.version());
    }

    private RosterRow roster(UUID id, boolean lock) {
        return (lock ? store.lock(id) : store.find(id)).orElseThrow(() -> ApiException.notFound("Roster", id));
    }

    private boolean can(String permission, RosterRow r) {
        return authz.can(permission, new AuthorizationTarget.OrgUnit(r.orgUnitId()));
    }

    private void require(String permission, RosterRow r) {
        require(permission, r.orgUnitId());
    }

    private void require(String permission, UUID orgUnitId) {
        if (!authz.can(permission, new AuthorizationTarget.OrgUnit(orgUnitId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "org-unit-not-in-scope",
                    "Org unit " + orgUnitId + " is outside your data scope for " + permission);
        }
    }

    private void auditAction(String action, RosterRow r, Map<String, Object> details) {
        Map<String, String> text = new LinkedHashMap<>();
        details.forEach((k, v) -> text.put(k, String.valueOf(v)));
        audit.record(new BusinessAction(action, "att", "roster", r.id(), r.legalEntityId(), text));
    }

    private static void span(LocalDate from, LocalDate to) {
        if (to.isBefore(from)) {
            throw invalid("roster-dates", "The period ends on or after its start");
        }
        if (to.toEpochDay() - from.toEpochDay() > MAX_SPAN_DAYS) {
            throw invalid("roster-too-long", "A roster covers at most " + (MAX_SPAN_DAYS + 1) + " days");
        }
    }

    private static String name(String raw) {
        if (raw == null || raw.isBlank()) {
            throw invalid("name-required", "Give the roster a name");
        }
        return raw.strip();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    static ApiException invalid(String code, String message) {
        return ApiException.unprocessable(code, message);
    }

    static ApiException stale() {
        return ApiException.conflict("stale-version", "The roster was changed meanwhile; reload it");
    }

    LocalDate today() {
        return clock.today();
    }
}
