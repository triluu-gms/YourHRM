package vn.yourhrm.people.internal.application.report;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.LegalEntityProfiles;
import vn.yourhrm.core.api.MasterData;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Vietnamese labels for the printed statutory reports (BR-PPL-140/141/142; review 2026-12-07 §3.2): a printed register
 * shows "Nữ", "Việt Nam", "HĐLĐ xác định thời hạn" and the legal entity's name, never raw codes or ids. People-owned
 * enumerations (DDL CHECK lists) are labelled here; Core code lists (gender, qualification, skill level) and
 * nationalities come from Core's master data, with the code itself as the last fallback.
 */
@Component
class ReportLabels {

    static final Map<String, String> CONTRACT_TYPES = Map.of(
            "PROBATION", "Hợp đồng thử việc",
            "DEFINITE", "HĐLĐ xác định thời hạn",
            "INDEFINITE", "HĐLĐ không xác định thời hạn",
            "SEASONAL", "HĐLĐ thời vụ / ngắn hạn",
            "APPRENTICE", "Hợp đồng học nghề",
            "INTERNSHIP", "Thỏa thuận thực tập",
            "SERVICE", "Hợp đồng dịch vụ / cộng tác viên",
            "NONE", "Chưa có hợp đồng");

    static final Map<String, String> ID_TYPES = Map.of("CCCD", "Căn cước công dân / Căn cước", "CMND",
            "Chứng minh nhân dân", "PASSPORT", "Hộ chiếu");

    static final Map<String, String> SEPARATION_TYPES = Map.ofEntries(
            Map.entry("RESIGNATION", "Xin nghỉ việc"),
            Map.entry("CONTRACT_EXPIRY", "Hết hạn hợp đồng"),
            Map.entry("MUTUAL_AGREEMENT", "Thỏa thuận chấm dứt"),
            Map.entry("EMPLOYEE_UNILATERAL", "Người lao động đơn phương chấm dứt"),
            Map.entry("EMPLOYER_UNILATERAL", "Người sử dụng lao động đơn phương chấm dứt"),
            Map.entry("REDUNDANCY", "Cho thôi việc do thay đổi cơ cấu"),
            Map.entry("DISMISSAL", "Sa thải"),
            Map.entry("PROBATION_FAILED", "Không đạt thử việc"),
            Map.entry("RETIREMENT", "Nghỉ hưu"),
            Map.entry("DEATH", "Chết"),
            Map.entry("MISSING_DECLARED", "Bị tuyên bố mất tích"),
            Map.entry("ENTITY_CLOSURE", "Chấm dứt hoạt động"),
            Map.entry("OTHER", "Khác"));

    static final Map<String, String> HIRE_TYPES = Map.of("NEW", "Tuyển mới", "REHIRE", "Tuyển lại", "CONCURRENT",
            "Kiêm nhiệm", "TRANSFER_IN", "Điều chuyển đến");

    static final Map<String, String> GENDERS = Map.of("M", "Nam", "F", "Nữ");

    /**
     * Pay form (hình thức trả lương, Labour Code 2019 Art. 96 [verify-legal]: by time, by product, lump-sum) derived
     * from {@code hr.salary_record.salary_kind}: MONTHLY / DAILY / HOURLY are time-based, PIECE is product-based.
     * Lump-sum (khoán) has no salary kind yet (open question to the PO), so it never appears.
     */
    static String payForm(String salaryKind) {
        if (salaryKind == null) {
            return null;
        }
        return switch (salaryKind) {
            case "MONTHLY", "DAILY", "HOURLY" -> "Theo thời gian";
            case "PIECE" -> "Theo sản phẩm";
            default -> salaryKind;
        };
    }

    /** Labels for one report run (Core lookups done once). */
    record Labels(Map<String, MasterData.Label> genders, Map<String, MasterData.Label> nationalities,
            Map<String, MasterData.Label> qualifications, Map<String, MasterData.Label> skills) {

        String gender(String code) {
            return code == null ? null : core(genders, code, GENDERS.getOrDefault(code, code));
        }

        String nationality(String code) {
            return code == null ? null : core(nationalities, code.strip(), "VN".equals(code.strip()) ? "Việt Nam" : code);
        }

        String qualification(String code) {
            return code == null ? null : core(qualifications, code, "NONE".equals(code) ? "Chưa khai báo" : code);
        }

        String skill(String code) {
            return code == null ? null : core(skills, code, code);
        }

        private static String core(Map<String, MasterData.Label> m, String code, String fallback) {
            MasterData.Label l = m.get(code);
            return l == null || l.vi() == null ? fallback : l.vi();
        }
    }

    static String label(Map<String, String> labels, String code) {
        return code == null ? null : labels.getOrDefault(code, code);
    }

    private final MasterData masterData;
    private final LegalEntityProfiles legalEntities;

    private final BusinessClock clock;

    ReportLabels(MasterData masterData, LegalEntityProfiles legalEntities, BusinessClock clock) {
        this.masterData = masterData;
        this.legalEntities = legalEntities;
        this.clock = clock;
    }

    Labels load(LocalDate asOf) {
        return new Labels(masterData.codeLabels("GENDER", asOf), masterData.nationalities(),
                masterData.codeLabels("QUALIFICATION_LEVEL", asOf), masterData.codeLabels("VOCATIONAL_SKILL_LEVEL", asOf));
    }

    /** "Name (code)" of the legal entity's profile on {@code asOf}, or its latest one; the id only if Core has none. */
    String legalEntity(UUID legalEntityId, LocalDate asOf) {
        return legalEntities.asOf(legalEntityId, asOf)
                .or(() -> legalEntities.asOf(legalEntityId, clock.today()))
                .map(p -> p.legalNameVi() + (p.code() == null ? "" : " (" + p.code() + ")")
                        + (p.taxCode() == null ? "" : " - MST " + p.taxCode()))
                .orElse(legalEntityId.toString());
    }
}
