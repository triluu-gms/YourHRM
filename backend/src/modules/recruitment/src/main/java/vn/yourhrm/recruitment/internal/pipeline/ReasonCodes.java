package vn.yourhrm.recruitment.internal.pipeline;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Configurable rejection / withdrawal reason codes (BR-REC-029). A tenant's own list ({@code rec.reason_code}) replaces
 * the built-in defaults of that kind as soon as it has one row of the kind; until then the built-in codes apply (tenant
 * seed data is not a migration, ADR-0031 §6). Codes are stored on the application and in the append-only stage
 * history (never free text).
 */
@Service
public class ReasonCodes {

    public static final Set<String> KINDS = Set.of("REJECTION", "WITHDRAWAL");

    public record ReasonCode(UUID id, String kind, String code, String nameVi, String nameEn, boolean active,
            int sortOrder, boolean builtIn, int version) {
    }

    static final List<ReasonCode> BUILT_IN = List.of(
            builtIn("REJECTION", "NOT_QUALIFIED", "Không đáp ứng yêu cầu", "Does not meet the requirements", 10),
            builtIn("REJECTION", "EXPERIENCE", "Chưa đủ kinh nghiệm", "Not enough experience", 20),
            builtIn("REJECTION", "SKILLS", "Kỹ năng chưa phù hợp", "Skills do not match", 30),
            builtIn("REJECTION", "SALARY", "Mức lương mong muốn không phù hợp", "Salary expectation does not fit", 40),
            builtIn("REJECTION", "CULTURE", "Chưa phù hợp văn hóa / nhóm", "Team fit", 50),
            builtIn("REJECTION", "POSITION_FILLED", "Vị trí đã tuyển đủ", "Position filled", 60),
            builtIn("REJECTION", "NO_SHOW", "Không tham dự phỏng vấn", "Did not attend", 70),
            builtIn("REJECTION", "OFFER_DECLINED", "Từ chối đề nghị tuyển dụng", "Declined the offer", 80),
            builtIn("REJECTION", "OTHER", "Lý do khác", "Other", 90),
            builtIn("WITHDRAWAL", "OTHER_OFFER", "Nhận việc nơi khác", "Accepted another offer", 10),
            builtIn("WITHDRAWAL", "PERSONAL", "Lý do cá nhân", "Personal reasons", 20),
            builtIn("WITHDRAWAL", "SALARY", "Mức lương không phù hợp", "Salary", 30),
            builtIn("WITHDRAWAL", "LOCATION", "Địa điểm làm việc", "Work location", 40),
            builtIn("WITHDRAWAL", "NO_RESPONSE", "Không phản hồi", "No response", 50),
            builtIn("WITHDRAWAL", "NO_SHOW", "Không đến nhận việc", "Did not start work", 60),
            builtIn("WITHDRAWAL", "OTHER", "Lý do khác", "Other", 90));

    private final RecDb db;

    public ReasonCodes(RecDb db) {
        this.db = db;
    }

    /** The effective list of a kind (tenant list, or the built-in one while the tenant has none). */
    @RecTransactional(readOnly = true)
    public List<ReasonCode> list(String kind) {
        requireKind(kind);
        List<ReasonCode> own = db.jdbc().sql("""
                select id, kind, code, name_vi, name_en, is_active, sort_order, version from rec.reason_code
                 where kind = :k order by sort_order, code""").param("k", kind)
                .query((rs, n) -> new ReasonCode(rs.getObject("id", UUID.class), rs.getString("kind"),
                        rs.getString("code"), rs.getString("name_vi"), rs.getString("name_en"),
                        rs.getBoolean("is_active"), rs.getInt("sort_order"), false, rs.getInt("version")))
                .list();
        return own.isEmpty() ? BUILT_IN.stream().filter(r -> r.kind().equals(kind)).toList() : own;
    }

    /** Throws 422 unless {@code code} is an active reason of {@code kind}. */
    public void requireValid(String kind, String code) {
        if (code == null || list(kind).stream().noneMatch(r -> r.active() && r.code().equals(code))) {
            throw ApiException.unprocessable("invalid-reason-code",
                    "A valid " + kind.toLowerCase() + " reason code is required", java.util.Map.of("kind", kind));
        }
    }

    /** Creates or changes a tenant reason (version null = create). */
    @RecTransactional
    public ReasonCode save(String kind, String code, String nameVi, String nameEn, Boolean active, Integer sortOrder,
            Integer version) {
        requireKind(kind);
        if (code == null || !code.matches("^[A-Z0-9_]{1,40}$")) {
            throw ApiException.unprocessable("invalid-code", "Code must be 1-40 of A-Z, 0-9, _");
        }
        UUID existing = db.jdbc().sql("select id from rec.reason_code where kind = :k and code = :c")
                .param("k", kind).param("c", code).query(UUID.class).optional().orElse(null);
        if (existing == null) {
            if (nameVi == null || nameVi.isBlank()) {
                throw ApiException.unprocessable("name-required", "The Vietnamese name is required");
            }
            db.jdbc().sql("""
                    insert into rec.reason_code (tenant_id, id, kind, code, name_vi, name_en, is_active, sort_order,
                           created_by, updated_by)
                    values (:t, :id, :k, :c, :vi, :en, :a, :s, :u, :u)""")
                    .param("t", PipelineTemplateService.tenant()).param("id", Ids.newId()).param("k", kind)
                    .param("c", code).param("vi", nameVi).param("en", nameEn).param("a", active == null || active)
                    .param("s", sortOrder == null ? 0 : sortOrder).param("u", PipelineTemplateService.user())
                    .update();
        } else {
            int n = db.jdbc().sql("""
                    update rec.reason_code set name_vi = coalesce(:vi, name_vi), name_en = coalesce(:en, name_en),
                           is_active = coalesce(:a, is_active), sort_order = coalesce(:s, sort_order),
                           version = version + 1, updated_by = :u
                     where id = :id and version = :v""")
                    .param("vi", nameVi).param("en", nameEn).param("a", active).param("s", sortOrder)
                    .param("u", PipelineTemplateService.user()).param("id", existing)
                    .param("v", version == null ? -1 : version).update();
            if (n == 0) {
                throw PipelineTemplateService.stale();
            }
        }
        return list(kind).stream().filter(r -> r.code().equals(code)).findFirst().orElseThrow();
    }

    private static void requireKind(String kind) {
        if (!KINDS.contains(kind)) {
            throw ApiException.unprocessable("invalid-kind", "Kind must be REJECTION or WITHDRAWAL");
        }
    }

    private static ReasonCode builtIn(String kind, String code, String vi, String en, int sort) {
        return new ReasonCode(null, kind, code, vi, en, true, sort, true, 0);
    }
}
