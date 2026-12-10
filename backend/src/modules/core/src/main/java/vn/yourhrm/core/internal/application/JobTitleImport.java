package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.core.internal.application.JobTitleService.JobTitleAttributes;
import vn.yourhrm.core.internal.application.JobTitleService.JobTitleView;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Import of job titles at go-live (US-CORE-025, BR-CORE-020/110/114): one row per job title code; an existing title is
 * updated (its JD document is kept). The job family and the grade structure are looked up by code or name; the default
 * grade range names two grades of that structure valid on the job's date. The heavy / hazardous category must be a
 * value of the statutory code list {@value JobTitleService#HAZARD_LIST} [verify-legal]. Job titles are not
 * effective-dated (DDL), so the row has no date. Needs {@code core.job_catalogue.update} tenant-wide, like the screen.
 */
@Component
public class JobTitleImport implements ImportType {

    static final String CODE = "CORE_JOB_TITLE";
    static final String ENTITY = "core.job_title";

    private final JobTitleService titles;
    private final AuthorizationService authz;
    private final JdbcClient jdbc;
    private final BusinessClock clock;

    public JobTitleImport(JobTitleService titles, AuthorizationService authz, JdbcClient jdbc, BusinessClock clock) {
        this.titles = titles;
        this.authz = authz;
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public Definition definition() {
        return new Definition(CODE, "core", "Chức danh", "Job titles", "1", CorePermissions.IMPORT_RUN,
                List.of(Column.of("code", "Mã chức danh", "Job title code", ColumnType.TEXT, true),
                        Column.of("name_vi", "Tên tiếng Việt", "Name (Vietnamese)", ColumnType.TEXT, true),
                        Column.of("name_en", "Tên tiếng Anh", "Name (English)", ColumnType.TEXT, false),
                        Column.lookup("job_family", "Nhóm chức danh", "Job family", "JOB_FAMILY", false),
                        Column.of("description", "Mô tả công việc", "Job description", ColumnType.TEXT, false),
                        new Column("occupation_code", "Mã nghề nghiệp", "Occupation code", ColumnType.TEXT, false,
                                null, false, "Mã nghề trong danh mục nghề nghiệp Việt Nam (dùng cho báo cáo luật định)",
                                "Code of the Vietnamese occupation classification (statutory reports)"),
                        Column.lookup("hazardous_category", "Nghề nặng nhọc, độc hại", "Heavy / hazardous category",
                                "CODE_LIST:" + JobTitleService.HAZARD_LIST, false),
                        Column.lookup("grade_structure", "Ngạch", "Grade structure", "GRADE_STRUCTURE", false),
                        new Column("grade_min", "Bậc thấp nhất", "Lowest grade", ColumnType.TEXT, false, null, false,
                                "Mã bậc trong ngạch ở cột Ngạch; nhập cùng Bậc cao nhất",
                                "Grade code in the structure of column Grade structure; give it with Highest grade"),
                        new Column("grade_max", "Bậc cao nhất", "Highest grade", ColumnType.TEXT, false, null, false,
                                "Mã bậc trong ngạch ở cột Ngạch", "Grade code in the structure of column Grade structure"),
                        Column.of("active", "Đang sử dụng", "Active", ColumnType.BOOLEAN, false)),
                List.of("code"), false, true, List.of(), List.of());
    }

    @Override
    public List<RowMessage> validate(ImportContext ctx, ImportRow row) {
        List<RowMessage> out = new ArrayList<>();
        if (!authz.hasTenantWidePermission(CorePermissions.JOB_CATALOGUE_UPDATE)) {
            out.add(RowMessage.error("code", "forbidden", "Cần quyền cập nhật danh mục chức danh trên toàn công ty",
                    "Needs " + CorePermissions.JOB_CATALOGUE_UPDATE + " for the whole tenant"));
            return out;
        }
        String code = row.text("code");
        if (code.length() > 30 || !code.matches("[A-Za-z0-9._-]+")) {
            out.add(RowMessage.error("code", "invalid-code", "Mã chỉ gồm chữ, số, '.', '_', '-' (tối đa 30 ký tự)",
                    "The code may hold letters, digits, '.', '_', '-' (at most 30)"));
        }
        out.addAll(gradeRange(ctx, row).messages());
        if (existing(code).isPresent()) {
            out.add(RowMessage.warning("code", "will-update", "Mã đã tồn tại: dòng này cập nhật chức danh",
                    "The code exists: this row updates the job title"));
        }
        return out;
    }

    @Override
    public CommitResult commit(ImportContext ctx, ImportRow row) {
        GradeRange range = gradeRange(ctx, row);
        Object active = row.values().get("active");
        Optional<UUID> id = existing(row.text("code"));
        UUID jd = id.map(i -> titles.title(i).jdDocumentId()).orElse(null);
        JobTitleAttributes a = new JobTitleAttributes(row.id("job_family"), row.text("name_vi"), row.text("name_en"),
                row.text("description"), jd, range.min(), range.max(), row.text("occupation_code"),
                row.text("hazardous_category"), active == null || (Boolean) active);
        if (id.isPresent()) {
            JobTitleView current = titles.title(id.get());
            titles.updateTitle(current.id(), a, current.version());
            return CommitResult.updated(ENTITY, current.id());
        }
        return CommitResult.created(ENTITY, titles.createTitle(row.text("code"), a).id());
    }

    @Override
    public List<String> undoBlockers(ImportContext ctx, List<CommittedRow> rows) {
        List<String> out = new ArrayList<>();
        if (rows.stream().anyMatch(r -> "UPDATED".equals(r.action()))) {
            out.add("The job updated existing job titles; their previous values are not restored automatically");
        }
        out.addAll(jdbc.sql("""
                select distinct 'Job title ' || j.code || ' is used by position ' || p.code
                  from core.position_version v
                  join core.job_title j on j.tenant_id = v.tenant_id and j.id = v.job_title_id
                  join core.position p on p.tenant_id = v.tenant_id and p.id = v.position_id
                 where v.tenant_id = :t and v.job_title_id = any(:ids)""")
                .param("t", ctx.tenantId()).param("ids", created(rows)).query(String.class).list());
        return out;
    }

    @Override
    public void undo(ImportContext ctx, List<CommittedRow> rows) {
        jdbc.sql("delete from core.job_title where tenant_id = :t and id = any(:ids)")
                .param("t", ctx.tenantId()).param("ids", created(rows)).update();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private record GradeRange(UUID min, UUID max, List<RowMessage> messages) {
    }

    /** The default grade range: both grades or neither, of the given structure, valid on the job's date, low first. */
    private GradeRange gradeRange(ImportContext ctx, ImportRow row) {
        String lo = row.text("grade_min");
        String hi = row.text("grade_max");
        UUID structure = row.id("grade_structure");
        List<RowMessage> out = new ArrayList<>();
        if (lo == null && hi == null) {
            return new GradeRange(null, null, out);
        }
        if (lo == null || hi == null || structure == null) {
            out.add(RowMessage.error("grade_min", "invalid-grade-range",
                    "Nhập đủ Ngạch, Bậc thấp nhất và Bậc cao nhất (hoặc để trống cả ba)",
                    "Give the grade structure, the lowest and the highest grade (or none of them)"));
            return new GradeRange(null, null, out);
        }
        LocalDate asOf = ctx.asOfDate() != null ? ctx.asOfDate() : clock.today();
        Grade min = grade(structure, lo, asOf).orElse(null);
        Grade max = grade(structure, hi, asOf).orElse(null);
        if (min == null) {
            out.add(RowMessage.error("grade_min", "grade-not-found", "Không tìm thấy bậc " + lo + " trong ngạch",
                    "Grade " + lo + " not found in the structure"));
        }
        if (max == null) {
            out.add(RowMessage.error("grade_max", "grade-not-found", "Không tìm thấy bậc " + hi + " trong ngạch",
                    "Grade " + hi + " not found in the structure"));
        }
        if (min != null && max != null && min.rank() > max.rank()) {
            out.add(RowMessage.error("grade_min", "invalid-grade-range", "Bậc thấp nhất xếp sau bậc cao nhất",
                    "The lowest grade ranks above the highest grade"));
        }
        return out.isEmpty() ? new GradeRange(min.id(), max.id(), out) : new GradeRange(null, null, out);
    }

    private record Grade(UUID id, int rank) {
    }

    private Optional<Grade> grade(UUID structure, String code, LocalDate asOf) {
        return jdbc.sql("""
                select id, rank_order from core.grade
                 where tenant_id = sys.current_tenant_id() and grade_structure_id = :s and upper(code) = upper(:c)
                   and is_active and valid_during @> cast(:d as date)""")
                .param("s", structure).param("c", code).param("d", asOf)
                .query((rs, n) -> new Grade(rs.getObject(1, UUID.class), rs.getInt(2))).optional();
    }

    private static UUID[] created(List<CommittedRow> rows) {
        return rows.stream().filter(r -> "CREATED".equals(r.action())).map(CommittedRow::targetId)
                .toArray(UUID[]::new);
    }

    private Optional<UUID> existing(String code) {
        return jdbc.sql("select id from core.job_title where tenant_id = sys.current_tenant_id() and upper(code) = upper(:c)")
                .param("c", code).query(UUID.class).optional();
    }
}
