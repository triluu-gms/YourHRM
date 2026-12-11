package vn.yourhrm.attendance.internal.application.schedule;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.punch.PunchImportSupport;
import vn.yourhrm.attendance.internal.domain.schedule.DateRange;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.AssignmentRow;
import vn.yourhrm.attendance.internal.infra.schedule.ScheduleAssignmentStore.LineVersion;
import vn.yourhrm.attendance.internal.infra.schedule.ShiftPatternStore;
import vn.yourhrm.attendance.internal.infra.schedule.ShiftPatternStore.PatternRow;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Bulk schedule assignment by Excel ({@code ATT_SCHEDULE_ASSIGNMENT}, BR-ATT-015, US-ATT-011) on Core's import engine,
 * which supplies the template, the dry run and the error file. One row assigns a weekly pattern to one employee's
 * assignment line from a date, with exactly the rules of one manual assignment
 * ({@link ScheduleAssignmentService#place}, source IMPORT):
 * <ul>
 *   <li>the employee is found by employee number in the job's legal entity (People's directory as of the job's as-of
 *       date, in the importer's scope); the line is the employment's line valid on the start date, or the one of the
 *       given assignment type when the employment has several;</li>
 *   <li>the end date in the file is INCLUSIVE (the last day of the schedule; empty = open) and stored exclusive;</li>
 *   <li>the period must lie within the assignment line; an overlapping MANUAL or IMPORT schedule is an error (end or
 *       cancel it first); overlapping rule schedules are replaced, the rules regenerating around the row;</li>
 *   <li>two rows of the file for the same line with overlapping periods are an error on the later row;</li>
 *   <li>a row equal to an active manual / imported schedule (same line, pattern and dates) is skipped with a warning,
 *       so a re-run of the file is idempotent.</li>
 * </ul>
 * Rows are independent: partial commit, each in its own T&amp;A transaction ({@link PunchImportSupport}). Within Core's
 * rollback window a committed job can be undone: its schedules still ACTIVE are cancelled and the rules regenerate.
 */
@Component
class ScheduleAssignmentImport implements ImportType {

    static final String CODE = "ATT_SCHEDULE_ASSIGNMENT";
    static final String SOURCE = "IMPORT";

    private final PunchImportSupport s;
    private final ScheduleAssignmentService service;
    private final ScheduleAssignmentStore store;
    private final ShiftPatternStore patterns;
    private final ScheduleGenerator generator;
    private final AuthorizationService authz;

    ScheduleAssignmentImport(PunchImportSupport support, ScheduleAssignmentService service,
            ScheduleAssignmentStore store, ShiftPatternStore patterns, ScheduleGenerator generator,
            AuthorizationService authz) {
        this.s = support;
        this.service = service;
        this.store = store;
        this.patterns = patterns;
        this.generator = generator;
        this.authz = authz;
    }

    @Override
    public Definition definition() {
        return new Definition(CODE, "att", "Phân lịch làm việc hàng loạt", "Schedule assignments (bulk)", "1",
                AttendancePermissions.SCHEDULE_ASSIGNMENT_IMPORT, List.of(
                        new Column("employee_no", "Mã nhân viên", "Employee number", ColumnType.TEXT, true, null,
                                false, "Nhân viên của pháp nhân chọn cho lô import",
                                "An employee of the import job's legal entity"),
                        new Column("assignment_type", "Loại phân công", "Assignment type", ColumnType.TEXT, false,
                                null, false, "Chỉ cần khi nhân viên có nhiều dòng phân công (vd. PRIMARY, CONCURRENT)",
                                "Only when the employee has several assignment lines (e.g. PRIMARY, CONCURRENT)"),
                        new Column("pattern_code", "Mã lịch làm việc", "Schedule pattern code", ColumnType.TEXT, true,
                                null, false, "Mã lịch làm việc tuần đang hoạt động",
                                "Code of an active weekly schedule pattern"),
                        new Column("valid_from", "Từ ngày", "Valid from", ColumnType.DATE, true, null, false,
                                "Ngày bắt đầu áp dụng", "First day of the schedule"),
                        new Column("valid_to", "Đến ngày", "Valid to", ColumnType.DATE, false, null, false,
                                "Ngày cuối cùng áp dụng (bao gồm); để trống = không thời hạn",
                                "Last day of the schedule (inclusive); empty = open-ended")),
                List.of("employee_no", "assignment_type", "valid_from"), true, false, List.of(), List.of());
    }

    // --------------------------------------------------------------------------------------------- ImportType

    @Override
    public List<RowMessage> validate(ImportContext ctx, ImportRow row) {
        Map<String, Object> st = s.state(ctx, row, "V");
        List<RowMessage> out = new ArrayList<>();
        Parsed p = parse(ctx, row, st, out);
        if (p == null) {
            return out;
        }
        out.addAll(s.dryRun(() -> write(p).warnings()));
        return out;
    }

    @Override
    public CommitResult commit(ImportContext ctx, ImportRow row) {
        Map<String, Object> st = s.state(ctx, row, "C");
        List<RowMessage> out = new ArrayList<>();
        Parsed p = parse(ctx, row, st, out);
        if (p == null) {
            throw ApiException.unprocessable(out.getFirst().code(), out.getFirst().messageEn());
        }
        return s.write(() -> write(p).result());
    }

    /** Rollback is allowed; schedules already cancelled or ended by hand since are left as they are. */
    @Override
    public List<String> undoBlockers(ImportContext ctx, List<CommittedRow> rows) {
        return List.of();
    }

    /** Cancels the schedules the job created that are still ACTIVE; the rules regenerate the freed periods. */
    @Override
    public void undo(ImportContext ctx, List<CommittedRow> rows) {
        for (CommittedRow r : rows) {
            if (!"CREATED".equals(r.action()) || r.targetId() == null) {
                continue;
            }
            s.write(() -> {
                store.assignment(r.targetId())
                        .filter(a -> "ACTIVE".equals(a.status()) && SOURCE.equals(a.source()))
                        .ifPresent(a -> {
                            store.cancelAssignment(a.id());
                            generator.regenerate(a.assignmentKey(), store.activeRules(), SOURCE,
                                    List.of(new DateRange(a.validFrom(), a.validTo())));
                        });
                return null;
            });
        }
    }

    // ------------------------------------------------------------------------------------------------- rows

    /** A row resolved to its line; {@code validTo} exclusive. */
    private record Parsed(int rowNo, UUID employmentId, UUID assignmentKey, PatternRow pattern, LocalDate validFrom,
            LocalDate validTo) {
    }

    private record Written(CommitResult result, List<RowMessage> warnings) {
    }

    @SuppressWarnings("unchecked")
    private Parsed parse(ImportContext ctx, ImportRow row, Map<String, Object> st, List<RowMessage> out) {
        String no = trimmed(row, "employee_no");
        LocalDate from = row.date("valid_from");
        LocalDate lastDay = row.date("valid_to");
        if (from == null) {
            out.add(RowMessage.error("valid_from", "valid-from-required", "Thiếu ngày bắt đầu",
                    "The start date is required"));
            return null;
        }
        if (lastDay != null && lastDay.isBefore(from)) {
            out.add(RowMessage.error("valid_to", "invalid-period", "Ngày kết thúc phải từ ngày bắt đầu trở đi",
                    "The end date must not be before the start date"));
            return null;
        }
        UUID emp = no == null ? null : s.employmentByNumber(ctx, st, no);
        if (emp == null) {
            out.add(RowMessage.error("employee_no", "employee-not-found", "Không tìm thấy nhân viên " + no
                    + " của pháp nhân trong phạm vi dữ liệu", "Employee " + no
                    + " is not an employee of the job's legal entity in your scope"));
            return null;
        }
        Map<String, PatternRow> byCode = (Map<String, PatternRow>) st.computeIfAbsent("$patterns", k -> {
            Map<String, PatternRow> m = new HashMap<>();
            s.write(() -> {
                patterns.patterns().forEach(pr -> m.put(pr.data().code().toUpperCase(Locale.ROOT), pr));
                return null;
            });
            return m;
        });
        String code = trimmed(row, "pattern_code");
        PatternRow pattern = code == null ? null : byCode.get(code.toUpperCase(Locale.ROOT));
        if (pattern == null) {
            out.add(RowMessage.error("pattern_code", "unknown-pattern", "Không có lịch làm việc mã " + code,
                    "There is no schedule pattern " + code));
            return null;
        }
        if (!"ACTIVE".equals(pattern.status())) {
            out.add(RowMessage.error("pattern_code", "pattern-inactive", "Lịch làm việc " + code
                    + " đang ngừng sử dụng", "Pattern " + code + " is inactive"));
            return null;
        }
        String type = trimmed(row, "assignment_type");
        List<LineVersion> lines = s.write(() -> store.lineVersionsOfEmployment(emp));
        List<LineVersion> onStart = lines.stream().filter(l -> l.covers(from))
                .filter(l -> type == null || type.equalsIgnoreCase(l.assignmentType())).toList();
        if (onStart.isEmpty()) {
            out.add(RowMessage.error("valid_from", "no-assignment-line", "Nhân viên " + no
                    + " không có dòng phân công" + (type == null ? "" : " loại " + type) + " vào ngày " + from,
                    "Employee " + no + " has no" + (type == null ? "" : " " + type) + " assignment line on " + from));
            return null;
        }
        if (onStart.stream().map(LineVersion::assignmentKey).distinct().count() > 1) {
            out.add(RowMessage.error("assignment_type", "assignment-type-required", "Nhân viên " + no
                    + " có nhiều dòng phân công vào ngày " + from + "; điền loại phân công", "Employee " + no
                    + " has several assignment lines on " + from + "; give the assignment type"));
            return null;
        }
        LineVersion line = onStart.getFirst();
        if (!authz.can(AttendancePermissions.SCHEDULE_ASSIGNMENT_IMPORT, new AuthorizationTarget.Employee(emp,
                line.legalEntityId(), line.orgUnitId(), line.locationId()), from)) {
            out.add(RowMessage.error("employee_no", "employment-not-in-scope", "Nhân viên " + no
                    + " nằm ngoài phạm vi dữ liệu của bạn", "Employee " + no + " is outside your data scope"));
            return null;
        }
        LocalDate to = lastDay == null ? null : lastDay.plusDays(1);
        // overlap with an earlier row of the file (in the dry run the earlier rows were rolled back)
        Map<UUID, List<DateRange>> seen = (Map<UUID, List<DateRange>>) st.computeIfAbsent("$ranges",
                k -> new HashMap<UUID, List<DateRange>>());
        DateRange range = new DateRange(from, to);
        List<DateRange> earlier = seen.computeIfAbsent(line.assignmentKey(), k -> new ArrayList<>());
        if (earlier.stream().anyMatch(range::overlaps)) {
            out.add(RowMessage.error("valid_from", "overlap-in-file", "Thời gian trùng với một dòng trước trong tệp"
                    + " cho cùng nhân viên và dòng phân công", "The period overlaps an earlier row of the file for"
                    + " the same employee and assignment line"));
            return null;
        }
        earlier.add(range);
        return new Parsed(row.rowNo(), emp, line.assignmentKey(), pattern, from, to);
    }

    private Written write(Parsed p) {
        List<RowMessage> warnings = new ArrayList<>();
        for (AssignmentRow a : store.activeAssignmentsOfKey(p.assignmentKey())) {
            boolean same = !"RULE".equals(a.source()) && a.patternId().equals(p.pattern().id())
                    && a.validFrom().equals(p.validFrom()) && java.util.Objects.equals(a.validTo(), p.validTo());
            if (same) {
                warnings.add(RowMessage.warning(null, "already-assigned", "Lịch này đã được phân với cùng thời gian;"
                        + " bỏ qua", "This schedule is already assigned for the same period; skipped"));
                return new Written(CommitResult.updated("att.schedule_assignment", a.id()), warnings);
            }
            if ("RULE".equals(a.source()) && new DateRange(a.validFrom(), a.validTo())
                    .overlaps(new DateRange(p.validFrom(), p.validTo()))) {
                warnings.add(RowMessage.warning("valid_from", "replaces-rule-schedule", "Thay thế lịch theo quy tắc"
                        + " từ " + a.validFrom() + " trong thời gian của dòng", "Replaces the rule schedule from "
                        + a.validFrom() + " within the row's period"));
            }
        }
        UUID id = service.place(p.employmentId(), p.assignmentKey(), p.pattern().id(), p.validFrom(), p.validTo(),
                SOURCE);
        return new Written(CommitResult.created("att.schedule_assignment", id), warnings);
    }

    private static String trimmed(ImportRow row, String key) {
        String v = row.text(key);
        return v == null || v.isBlank() ? null : v.strip();
    }
}
