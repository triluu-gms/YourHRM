package vn.yourhrm.payroll.internal.domain.template;

import java.util.ArrayList;
import java.util.List;

/**
 * The Vietnamese starter template (BR-PAY-011, Phase 2): what a new tenant can copy and then adjust. Pure data,
 * versioned with {@link #VERSION}; no legal values (rates, caps) are in it, those stay in LPS. The account numbers
 * follow the Vietnamese charts of accounts (Thông tư 200/2014 and 133/2016; Thông tư 99/2025 replaces 200 from 2026
 * with the same payroll accounts) and are a starting point to check with the customer's accountant
 * [verify-legal].
 *
 * <ul>
 * <li>Components: the partially PIT-exempt presets of {@code PitPresets} (meal, uniform, housing...) are created by
 * the preset service; the template adds the usual allowances, bonuses and deductions below.</li>
 * <li>Structures OFFICE (văn phòng) and FACTORY (nhà máy), by employee category, created DRAFT.</li>
 * <li>GL mappings for the template components and the kernel lines.</li>
 * </ul>
 */
public final class VnStarterTemplate {

    public static final String CODE = "VN_STANDARD";
    public static final String VERSION = "2027.1";

    /** A component of the template: MANUAL or IMPORT, with the bases it counts for. */
    public record Component(String code, String nameVi, String nameEn, String type, String calcMethod,
            boolean siBasis, boolean contractAllowance, String payslipGroup, int displayOrder) {
    }

    /** A structure of the template: by employee category, its component codes in calculation order. */
    public record Structure(String code, String nameVi, String employeeCategoryCode, List<String> components) {
    }

    /** One GL mapping: debit / credit accounts of a component for a chart of accounts and a cost category. */
    public record Mapping(String componentCode, String costCategory, String debitAccount, String creditAccount) {
    }

    public static final List<Component> COMPONENTS = List.of(
            new Component("ALW_RESPONSIBILITY", "Phụ cấp trách nhiệm", "Responsibility allowance", "ALLOWANCE",
                    "MANUAL", true, true, "THU_NHAP", 20),
            new Component("ALW_HAZARD", "Phụ cấp độc hại, nguy hiểm", "Hazardous work allowance", "ALLOWANCE",
                    "MANUAL", true, true, "THU_NHAP", 21),
            new Component("ALW_SENIORITY", "Phụ cấp thâm niên", "Seniority allowance", "ALLOWANCE", "MANUAL", true,
                    true, "THU_NHAP", 22),
            new Component("ALW_TRANSPORT", "Phụ cấp đi lại", "Transport allowance", "ALLOWANCE", "MANUAL", false,
                    false, "THU_NHAP", 23),
            new Component("ALW_ATTENDANCE", "Thưởng chuyên cần", "Attendance bonus", "ALLOWANCE", "MANUAL", false,
                    false, "THU_NHAP", 24),
            new Component("BONUS_KPI", "Thưởng KPI / hiệu quả", "KPI bonus", "EARNING", "IMPORT", false, false,
                    "THU_NHAP", 30),
            new Component("BONUS_OTHER", "Thưởng khác", "Other bonus", "EARNING", "MANUAL", false, false, "THU_NHAP",
                    31),
            new Component("DED_OTHER", "Khấu trừ khác", "Other deduction", "DEDUCTION", "MANUAL", false, false,
                    "KHAU_TRU", 60));

    public static final List<Structure> STRUCTURES = List.of(
            new Structure("VN_OFFICE", "Văn phòng (mẫu)", "OFFICE", List.of("ALW_RESPONSIBILITY", "ALW_SENIORITY",
                    "ALW_LUNCH", "ALW_TRANSPORT", "BONUS_KPI", "BONUS_OTHER", "DED_OTHER")),
            new Structure("VN_FACTORY", "Nhà máy (mẫu)", "FACTORY", List.of("ALW_RESPONSIBILITY", "ALW_HAZARD",
                    "ALW_SENIORITY", "ALW_LUNCH", "ALW_ATTENDANCE", "BONUS_OTHER", "DED_OTHER")));

    /** Kernel codes and the template's codes that are an employee cost (debited to the expense account). */
    private static final List<String> COST_CODES = List.of("BASE_SALARY", "LEAVE_PAY", "OT_PAY", "NIGHT_PAY",
            "ALW_RESPONSIBILITY", "ALW_HAZARD", "ALW_SENIORITY", "ALW_TRANSPORT", "ALW_ATTENDANCE", "ALW_LUNCH",
            "BONUS_KPI", "BONUS_OTHER");

    private VnStarterTemplate() {
    }

    /**
     * The charts of accounts the template has mappings for (PAY-P2-05): TT99/2025 (the default for an ordinary
     * enterprise from fiscal year 2026), TT200/2014 (replaced by TT99, kept for tenants still on it) and TT133/2016
     * (small and medium enterprises, chosen by the user).
     */
    public static final List<String> CHARTS = List.of("TT99", "TT200", "TT133");

    /** The chart used when the user chooses none (PAY-P2-05). */
    public static final String DEFAULT_CHART = "TT99";

    /**
     * The GL mappings of {@code chart}. TT99 keeps the TT200 numbers of the payroll accounts (334, 3382..3386, 3335,
     * 622, 627, 641, 642, 1388, 112) [verify-legal: accountant to confirm]; TT133 uses 154 / 6421 / 6422 / 3385.
     */
    public static List<Mapping> mappings(String chart) {
        boolean tt133 = "TT133".equals(chart);
        String expense = tt133 ? "6422" : "642";
        String ui = tt133 ? "3385" : "3386";
        List<Mapping> out = new ArrayList<>();
        for (String code : COST_CODES) {
            out.add(new Mapping(code, "ANY", expense, "334"));
            if (!tt133) {
                out.add(new Mapping(code, "DIRECT", "622", "334"));
                out.add(new Mapping(code, "PRODUCTION_OVERHEAD", "627", "334"));
                out.add(new Mapping(code, "SELLING", "641", "334"));
            } else {
                out.add(new Mapping(code, "DIRECT", "154", "334"));
                out.add(new Mapping(code, "PRODUCTION_OVERHEAD", "154", "334"));
                out.add(new Mapping(code, "SELLING", "6421", "334"));
            }
        }
        // employer contributions: expense / insurance liabilities (KPCĐ 3382, BHXH 3383, BHYT 3384, BHTN)
        for (String[] er : new String[][] {{"SI_ER", "3383"}, {"OA_OD_ER", "3383"}, {"HI_ER", "3384"},
                {"UI_ER", ui}, {"TU_ER", "3382"}}) {
            out.add(new Mapping(er[0], "ANY", expense, er[1]));
        }
        // employee contributions, union dues, PIT and deductions: from the salary payable 334
        out.add(new Mapping("SI_EE", "ANY", "334", "3383"));
        out.add(new Mapping("HI_EE", "ANY", "334", "3384"));
        out.add(new Mapping("UI_EE", "ANY", "334", ui));
        out.add(new Mapping("TU_EE", "ANY", "334", "3388"));
        out.add(new Mapping("PIT", "ANY", "334", "3335"));
        out.add(new Mapping("DED_OTHER", "ANY", "334", "1388"));
        out.add(new Mapping("NET_PAY", "ANY", "334", "112"));
        return List.copyOf(out);
    }
}
