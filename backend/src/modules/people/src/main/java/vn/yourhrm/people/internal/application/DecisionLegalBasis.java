package vn.yourhrm.people.internal.application;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The legal basis (căn cứ pháp lý) of HR decisions (BR-PPL-130; review 2026-12-07 Q11, default answer pending PO
 * confirmation): a catalogue with one text per decision type that HR can edit ({@code hr.decision_legal_basis_template},
 * one row per tenant and type). A type without a tenant row uses the built-in {@link #DEFAULTS}. When a decision is
 * issued the catalogue text is copied onto it ({@code hr.decision.legal_basis}) and can then be edited per decision
 * until the decision is signed.
 *
 * <p><b>[verify-legal]</b> The built-in defaults are deliberately generic: they name the Labour Code 2019 and the
 * employer's own documents only, with no article numbers or implementing decrees. HR / the VN legal consultant must
 * review and complete them per tenant before decisions are printed.
 */
@Service
public class DecisionLegalBasis {

    /** Longest accepted text (DDL checks {@code decision_legal_basis_len_ck}). */
    public static final int MAX_LENGTH = 4000;

    private static final String LABOUR_CODE = "Căn cứ Bộ luật Lao động số 45/2019/QH14;";
    private static final String CHARTER = "Căn cứ Điều lệ tổ chức và hoạt động, Nội quy lao động và các quy chế của Công ty;";
    private static final String AUTHORITY = "Căn cứ chức năng, nhiệm vụ, quyền hạn của người ký quyết định;";
    private static final String CONTRACT = "Căn cứ hợp đồng lao động đã ký giữa Công ty và người lao động;";
    private static final String PROPOSAL = "Xét đề nghị của bộ phận Nhân sự.";

    /** Built-in generic catalogue per {@link DecisionService#TYPES} code. [verify-legal] */
    public static final Map<String, String> DEFAULTS = Map.ofEntries(
            Map.entry("HIRE", lines(LABOUR_CODE, CHARTER, AUTHORITY,
                    "Căn cứ nhu cầu nhân sự của Công ty và kết quả tuyển dụng;", PROPOSAL)),
            Map.entry("PROBATION_RESULT", lines(LABOUR_CODE, CHARTER, AUTHORITY,
                    "Căn cứ thỏa thuận thử việc / hợp đồng thử việc đã ký;",
                    "Căn cứ kết quả đánh giá thử việc của người lao động;", PROPOSAL)),
            Map.entry("TRANSFER", lines(LABOUR_CODE, CHARTER, AUTHORITY, CONTRACT,
                    "Căn cứ nhu cầu sản xuất, kinh doanh của Công ty;", PROPOSAL)),
            Map.entry("PROMOTION", lines(LABOUR_CODE, CHARTER, AUTHORITY,
                    "Căn cứ nhu cầu tổ chức và năng lực, kết quả công tác của người lao động;", PROPOSAL)),
            Map.entry("DEMOTION", lines(LABOUR_CODE, CHARTER, AUTHORITY,
                    "Căn cứ nhu cầu tổ chức và kết quả đánh giá công tác của người lao động;", PROPOSAL)),
            Map.entry("TEMPORARY_TRANSFER", lines(LABOUR_CODE, CHARTER, AUTHORITY, CONTRACT,
                    "Căn cứ nhu cầu đột xuất của hoạt động sản xuất, kinh doanh của Công ty;", PROPOSAL)),
            Map.entry("JOB_CHANGE", lines(LABOUR_CODE, CHARTER, AUTHORITY, CONTRACT,
                    "Căn cứ nhu cầu sản xuất, kinh doanh của Công ty;", PROPOSAL)),
            Map.entry("SALARY_CHANGE", lines(LABOUR_CODE, CHARTER, AUTHORITY, CONTRACT,
                    "Căn cứ thang lương, bảng lương và quy chế trả lương của Công ty;", PROPOSAL)),
            Map.entry("CONTRACT_SUSPENSION", lines(LABOUR_CODE, CHARTER, AUTHORITY, CONTRACT,
                    "Căn cứ văn bản đề nghị / giấy tờ chứng minh lý do tạm hoãn;", PROPOSAL)),
            Map.entry("TERMINATION", lines(LABOUR_CODE, CHARTER, AUTHORITY, CONTRACT,
                    "Căn cứ văn bản đề nghị / thông báo chấm dứt hợp đồng lao động;", PROPOSAL)),
            Map.entry("RETIREMENT", lines(LABOUR_CODE, CHARTER, AUTHORITY,
                    "Căn cứ quy định của pháp luật về tuổi nghỉ hưu và hồ sơ của người lao động;", PROPOSAL)),
            // Dev3 ppl-p2 (BR-PPL-080..085) [verify-legal]
            Map.entry("DISCIPLINE", lines(LABOUR_CODE, CHARTER, AUTHORITY,
                    "Căn cứ Nội quy lao động đã đăng ký của Công ty;",
                    "Căn cứ biên bản họp xử lý kỷ luật lao động;", PROPOSAL)),
            Map.entry("WORK_SUSPENSION", lines(LABOUR_CODE, CHARTER, AUTHORITY,
                    "Căn cứ Nội quy lao động đã đăng ký của Công ty;",
                    "Xét tính chất phức tạp của vụ việc vi phạm cần xác minh;", PROPOSAL)),
            Map.entry("MATERIAL_LIABILITY", lines(LABOUR_CODE, CHARTER, AUTHORITY, CONTRACT,
                    "Căn cứ Nội quy lao động đã đăng ký của Công ty;",
                    "Căn cứ biên bản xác định thiệt hại;", PROPOSAL)),
            Map.entry("REWARD", lines(LABOUR_CODE, CHARTER, AUTHORITY,
                    "Căn cứ quy chế khen thưởng của Công ty;", PROPOSAL)),
            // Dev1 ppl-p2
            Map.entry("SECONDMENT", lines(LABOUR_CODE, CHARTER, AUTHORITY, CONTRACT,
                    "Căn cứ thỏa thuận giữa các pháp nhân về việc biệt phái người lao động;", PROPOSAL)),
            Map.entry("CONCURRENT_POSITION", lines(LABOUR_CODE, CHARTER, AUTHORITY,
                    "Căn cứ nhu cầu tổ chức và năng lực của người lao động;", PROPOSAL)),
            Map.entry("REORG", lines(LABOUR_CODE, CHARTER, AUTHORITY,
                    "Căn cứ quyết định tái cơ cấu tổ chức của Công ty;", PROPOSAL)),
            Map.entry("GRADE_STEP", lines(LABOUR_CODE, CHARTER, AUTHORITY,
                    "Căn cứ quy chế nâng bậc, nâng lương định kỳ của Công ty;", PROPOSAL)));

    /** One catalogue line. {@code builtIn}: no tenant row, the built-in generic text applies. */
    public record Entry(String decisionTypeCode, String legalBasis, boolean builtIn, boolean verifyLegal,
            Integer version) {
    }

    private final HrDb db;
    private final AuthorizationService authz;

    public DecisionLegalBasis(HrDb db, AuthorizationService authz) {
        this.db = db;
        this.authz = authz;
    }

    /** The catalogue text of {@code type} for the current tenant (tenant row, else the built-in default). */
    @HrTransactional(readOnly = true)
    public String textFor(String type) {
        return db.jdbc().sql("""
                        select legal_basis from hr.decision_legal_basis_template
                         where tenant_id = :t and decision_type_code = :type""")
                .param("t", tenant()).param("type", type).query(String.class).optional()
                .orElse(DEFAULTS.get(type));
    }

    /** The catalogue of every P1 decision type, sorted by type code. */
    @HrTransactional(readOnly = true)
    public List<Entry> catalogue() {
        record Row(String text, int version) {
        }
        Map<String, Row> rows = new HashMap<>();
        db.jdbc().sql("select decision_type_code, legal_basis, version from hr.decision_legal_basis_template where tenant_id = :t")
                .param("t", tenant())
                .query(rs -> {
                    rows.put(rs.getString(1), new Row(rs.getString(2), rs.getInt(3)));
                });
        return new TreeSet<>(DecisionService.TYPES).stream().map(type -> {
            Row r = rows.get(type);
            return r == null ? new Entry(type, DEFAULTS.get(type), true, true, null)
                    : new Entry(type, r.text(), false, false, r.version());
        }).toList();
    }

    /** HR edits the text of a type (tenant-wide setting: needs {@code hr.decision.update} at tenant level). */
    @HrTransactional
    public Entry save(String type, String text, Integer expectedVersion) {
        requireTenantAdmin();
        requireType(type);
        String basis = normalise(text);
        if (basis == null) {
            throw ApiException.unprocessable("legal-basis-required",
                    "The legal basis text is required; reset the type to use the default");
        }
        UUID t = tenant();
        UUID actor = TenantContext.current().userAccountId();
        int updated = db.jdbc().sql("""
                        update hr.decision_legal_basis_template set legal_basis = :lb, version = version + 1,
                               updated_by = :actor, updated_at = now()
                         where tenant_id = :t and decision_type_code = :type
                           and (cast(:v as int) is null or version = :v)""")
                .param("lb", basis).param("actor", actor).param("t", t).param("type", type)
                .param("v", expectedVersion).update();
        if (updated == 0) {
            boolean exists = db.jdbc().sql("""
                            select exists (select 1 from hr.decision_legal_basis_template
                                            where tenant_id = :t and decision_type_code = :type)""")
                    .param("t", t).param("type", type).query(Boolean.class).single();
            if (exists) {
                throw ApiException.conflict("stale-version", "The legal basis of " + type
                        + " was changed; reload and retry");
            }
            db.jdbc().sql("""
                            insert into hr.decision_legal_basis_template (tenant_id, decision_type_code, legal_basis,
                                   created_by, updated_by)
                            values (:t, :type, :lb, :actor, :actor)""")
                    .param("t", t).param("type", type).param("lb", basis).param("actor", actor).update();
        }
        return catalogue().stream().filter(e -> e.decisionTypeCode().equals(type)).findFirst().orElseThrow();
    }

    /** Back to the built-in default of the type. */
    @HrTransactional
    public Entry reset(String type) {
        requireTenantAdmin();
        requireType(type);
        db.jdbc().sql("delete from hr.decision_legal_basis_template where tenant_id = :t and decision_type_code = :type")
                .param("t", tenant()).param("type", type).update();
        return catalogue().stream().filter(e -> e.decisionTypeCode().equals(type)).findFirst().orElseThrow();
    }

    /** Trimmed text with normalised line breaks, null when blank; rejects texts over {@link #MAX_LENGTH}. */
    public static String normalise(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        String s = text.replace("\r\n", "\n").strip();
        if (s.length() > MAX_LENGTH) {
            throw ApiException.unprocessable("legal-basis-too-long", "The legal basis is limited to " + MAX_LENGTH
                    + " characters");
        }
        return s;
    }

    private void requireTenantAdmin() {
        if (!authz.can(PeoplePermissions.DECISION_UPDATE, new AuthorizationTarget.Tenant())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "out-of-scope",
                    "Editing the legal basis catalogue needs " + PeoplePermissions.DECISION_UPDATE + " for the whole tenant");
        }
    }

    private static void requireType(String type) {
        if (!DecisionService.TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-decision-type", "Unknown decision type " + type);
        }
    }

    private static String lines(String... lines) {
        return String.join("\n", lines);
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
