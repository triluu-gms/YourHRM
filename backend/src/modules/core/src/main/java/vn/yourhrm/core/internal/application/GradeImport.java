package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.core.internal.application.GradeService.GradeView;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Import of the grade catalogue at go-live (US-CORE-025, BR-CORE-021/110/114): one row per grade structure (ngạch,
 * looked up by code or name; created on the Grades screen first) + grade code (bậc). A new grade is valid from the
 * row's date; an existing grade is renamed, re-ranked, ended or (de)activated (its start date is immutable). The rank
 * order must be unique within the structure at any date, against the catalogue and the rows above in the file.
 * Grades carry no pay data (BR-CORE-021). Needs {@code core.job_catalogue.update} tenant-wide, like the screen.
 */
@Component
public class GradeImport implements ImportType {

    static final String CODE = "CORE_GRADE";
    static final String ENTITY = "core.grade";

    private final GradeService grades;
    private final AuthorizationService authz;
    private final JdbcClient jdbc;
    private final BusinessClock clock;
    /** Per job: the ranks the rows above claim, by structure + rank (reset at the first row of a pass). */
    private final Map<UUID, Map<String, List<Claim>>> claims = new ConcurrentHashMap<>();

    public GradeImport(GradeService grades, AuthorizationService authz, JdbcClient jdbc, BusinessClock clock) {
        this.grades = grades;
        this.authz = authz;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public Definition definition() {
        return new Definition(CODE, "core", "Ngạch bậc", "Grades", "1", CorePermissions.IMPORT_RUN,
                List.of(new Column("grade_structure", "Ngạch", "Grade structure", ColumnType.CODE, true,
                                "GRADE_STRUCTURE", false, "Mã hoặc tên ngạch đã tạo trên màn hình Ngạch bậc",
                                "Code or name of a grade structure created on the Grades screen"),
                        Column.of("code", "Mã bậc", "Grade code", ColumnType.TEXT, true),
                        Column.of("name", "Tên bậc", "Grade name", ColumnType.TEXT, true),
                        new Column("rank_order", "Thứ tự", "Rank order", ColumnType.INTEGER, true, null, false,
                                "Số nguyên, không trùng trong cùng ngạch tại cùng thời điểm",
                                "A whole number, unique within the structure at any date"),
                        Column.of("valid_from", "Hiệu lực từ", "Valid from", ColumnType.DATE, false),
                        Column.of("valid_to", "Hiệu lực đến (không gồm)", "Valid to (exclusive)", ColumnType.DATE,
                                false),
                        Column.of("active", "Đang sử dụng", "Active", ColumnType.BOOLEAN, false)),
                List.of("grade_structure", "code"), false, true, List.of(), List.of());
    }

    @Override
    public List<RowMessage> validate(ImportContext ctx, ImportRow row) {
        List<RowMessage> out = new ArrayList<>();
        if (ctx.seenKeys().isEmpty()) {
            if (claims.size() > 32) {
                claims.clear(); // bounded: passes of jobs that finished long ago
            }
            claims.put(ctx.jobId(), new HashMap<>());
        }
        if (!authz.hasTenantWidePermission(CorePermissions.JOB_CATALOGUE_UPDATE)) {
            out.add(RowMessage.error("code", "forbidden", "Cần quyền cập nhật danh mục ngạch bậc trên toàn công ty",
                    "Needs " + CorePermissions.JOB_CATALOGUE_UPDATE + " for the whole tenant"));
            return out;
        }
        String code = row.text("code");
        if (code.length() > 30 || !code.matches("[A-Za-z0-9._-]+")) {
            out.add(RowMessage.error("code", "invalid-code", "Mã chỉ gồm chữ, số, '.', '_', '-' (tối đa 30 ký tự)",
                    "The code may hold letters, digits, '.', '_', '-' (at most 30)"));
        }
        long rankValue = (Long) row.values().get("rank_order");
        if (rankValue < 0 || rankValue > Integer.MAX_VALUE) {
            out.add(RowMessage.error("rank_order", "invalid-rank", "Thứ tự phải là số nguyên không âm",
                    "The rank order must be a non-negative whole number"));
            return out;
        }
        int rank = (int) rankValue;
        UUID structure = row.id("grade_structure");
        Optional<GradeView> existing = existing(structure, code);
        LocalDate from = existing.map(GradeView::validFrom).orElseGet(() -> from(ctx, row));
        LocalDate to = row.date("valid_to");
        if (to != null && !to.isAfter(from)) {
            out.add(RowMessage.error("valid_to", "invalid-period", "Ngày hết hiệu lực phải sau " + from,
                    "The end date must be after " + from));
            return out;
        }
        if (existing.isPresent()) {
            out.add(RowMessage.warning("code", "will-update", "Mã đã tồn tại: dòng này cập nhật bậc",
                    "The code exists: this row updates the grade"));
            if (row.date("valid_from") != null && !row.date("valid_from").equals(from)) {
                out.add(RowMessage.warning("valid_from", "valid-from-kept", "Ngày hiệu lực của bậc đã có ("
                        + from + ") không đổi", "The existing grade keeps its start date " + from));
            }
        }
        String clash = jdbc.sql("""
                select code from core.grade
                 where tenant_id = sys.current_tenant_id() and grade_structure_id = :s and rank_order = :r
                   and upper(code) <> upper(:c) and valid_during && daterange(cast(:from as date), cast(:to as date), '[)')
                 limit 1""")
                .param("s", structure).param("r", rank).param("c", code).param("from", from).param("to", to)
                .query(String.class).optional().orElse(null);
        if (clash == null) {
            List<Claim> above = claims.computeIfAbsent(ctx.jobId(), j -> new HashMap<>())
                    .computeIfAbsent(structure + "|" + rank, k -> new ArrayList<>());
            clash = above.stream().filter(c -> c.overlaps(from, to)).map(Claim::code).findFirst().orElse(null);
            above.add(new Claim(code, from, to));
        }
        if (clash != null) {
            out.add(RowMessage.error("rank_order", "grade-rank-taken", "Thứ tự " + rank + " đã dùng cho bậc " + clash
                    + " của ngạch trong cùng thời gian", "Rank " + rank + " is already used by grade " + clash
                    + " in an overlapping period"));
        }
        return out;
    }

    @Override
    public CommitResult commit(ImportContext ctx, ImportRow row) {
        UUID structure = row.id("grade_structure");
        int rank = ((Long) row.values().get("rank_order")).intValue();
        Object active = row.values().get("active");
        Optional<GradeView> existing = existing(structure, row.text("code"));
        if (existing.isPresent()) {
            GradeView g = existing.get();
            grades.updateGrade(g.id(), row.text("name"), rank, row.date("valid_to"), active == null || (Boolean) active,
                    g.version());
            return CommitResult.updated(ENTITY, g.id());
        }
        GradeView created = grades.createGrade(structure, row.text("code"), row.text("name"), rank, from(ctx, row),
                row.date("valid_to"));
        if (active != null && !(Boolean) active) {
            grades.updateGrade(created.id(), created.name(), created.rankOrder(), created.validTo(), false,
                    created.version());
        }
        return CommitResult.created(ENTITY, created.id());
    }

    @Override
    public List<String> undoBlockers(ImportContext ctx, List<CommittedRow> rows) {
        List<String> out = new ArrayList<>();
        if (rows.stream().anyMatch(r -> "UPDATED".equals(r.action()))) {
            out.add("The job updated existing grades; their previous values are not restored automatically");
        }
        UUID[] created = created(rows);
        out.addAll(jdbc.sql("""
                select distinct 'Grade ' || g.code || ' is the default grade range of job title ' || j.code
                  from core.job_title j
                  join core.grade g on g.tenant_id = j.tenant_id
                       and g.id in (j.default_grade_min_id, j.default_grade_max_id)
                 where j.tenant_id = :t and g.id = any(:ids)""")
                .param("t", ctx.tenantId()).param("ids", created).query(String.class).list());
        out.addAll(jdbc.sql("""
                select distinct 'Grade ' || g.code || ' is used by position ' || p.code
                  from core.position_version v
                  join core.grade g on g.tenant_id = v.tenant_id and g.id in (v.grade_min_id, v.grade_max_id)
                  join core.position p on p.tenant_id = v.tenant_id and p.id = v.position_id
                 where v.tenant_id = :t and g.id = any(:ids)""")
                .param("t", ctx.tenantId()).param("ids", created).query(String.class).list());
        return out;
    }

    @Override
    public void undo(ImportContext ctx, List<CommittedRow> rows) {
        jdbc.sql("delete from core.grade where tenant_id = :t and id = any(:ids)")
                .param("t", ctx.tenantId()).param("ids", created(rows)).update();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** A rank claimed by a row above in the file, over {@code [from, to)}. */
    private record Claim(String code, LocalDate from, LocalDate to) {

        boolean overlaps(LocalDate otherFrom, LocalDate otherTo) {
            return (otherTo == null || from.isBefore(otherTo)) && (to == null || otherFrom.isBefore(to));
        }
    }

    private LocalDate from(ImportContext ctx, ImportRow row) {
        return row.date("valid_from") != null ? row.date("valid_from")
                : ctx.asOfDate() != null ? ctx.asOfDate() : clock.today();
    }

    private static UUID[] created(List<CommittedRow> rows) {
        return rows.stream().filter(r -> "CREATED".equals(r.action())).map(CommittedRow::targetId)
                .toArray(UUID[]::new);
    }

    private Optional<GradeView> existing(UUID structure, String code) {
        return jdbc.sql("""
                select id, grade_structure_id, code, name, rank_order, is_active, valid_from, valid_to, version
                  from core.grade where tenant_id = sys.current_tenant_id() and grade_structure_id = :s
                   and upper(code) = upper(:c)""")
                .param("s", structure).param("c", code)
                .query((rs, n) -> new GradeView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getInt(5), rs.getBoolean(6),
                        rs.getObject(7, LocalDate.class), rs.getObject(8, LocalDate.class), rs.getInt(9)))
                .optional();
    }
}
