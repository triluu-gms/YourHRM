package vn.yourhrm.payroll.internal.domain.calc;

import java.util.LinkedHashMap;
import java.util.Map;
import vn.yourhrm.payroll.internal.domain.run.RunResults;
import vn.yourhrm.payroll.internal.domain.settlement.SettlementItems;

/**
 * Bilingual display names of the engine-owned (system) pay components, used when the run seeds them into
 * {@code pay.salary_component} (FE-BUG-019: payslips and run lines showed the bare code). The Vietnamese names follow
 * the kernel's own line names ({@link GrossToNet}), so a payslip reads like the simulation.
 */
public final class SystemComponentNames {

    /** A Vietnamese and an English name. */
    public record Name(String vi, String en) {
    }

    private static final Map<String, Name> NAMES = names();

    private SystemComponentNames() {
    }

    /** The name of a system code; the code itself in both languages when unknown. */
    public static Name of(String code) {
        Name n = NAMES.get(code);
        return n != null ? n : new Name(code, code);
    }

    public static boolean known(String code) {
        return NAMES.containsKey(code);
    }

    private static Map<String, Name> names() {
        Map<String, Name> m = new LinkedHashMap<>();
        m.put(KernelCodes.BASE_SALARY, new Name("Lương cơ bản theo ngày công", "Base salary for days worked"));
        m.put(KernelCodes.LEAVE_PAY, new Name("Lương ngày nghỉ phép, lễ", "Paid leave and holiday pay"));
        m.put(KernelCodes.OT_PAY, new Name("Tiền làm thêm giờ", "Overtime pay"));
        m.put(KernelCodes.NIGHT_PAY, new Name("Phụ cấp làm đêm", "Night work premium"));
        m.put(KernelCodes.UNPAID_DEDUCTION, new Name("Giảm trừ ngày không lương, vắng",
                "Unpaid days and absences (information)"));
        m.put(KernelCodes.SI_LEAVE_DAYS, new Name("Ngày nghỉ hưởng BHXH (BHXH chi trả)",
                "SI-paid leave days (paid by SI)"));
        m.put(KernelCodes.SI_EE, new Name("BHXH người lao động", "Social insurance (employee)"));
        m.put(KernelCodes.HI_EE, new Name("BHYT người lao động", "Health insurance (employee)"));
        m.put(KernelCodes.UI_EE, new Name("BHTN người lao động", "Unemployment insurance (employee)"));
        m.put(KernelCodes.SI_ER, new Name("BHXH người sử dụng lao động", "Social insurance (employer)"));
        m.put(KernelCodes.HI_ER, new Name("BHYT người sử dụng lao động", "Health insurance (employer)"));
        m.put(KernelCodes.UI_ER, new Name("BHTN người sử dụng lao động", "Unemployment insurance (employer)"));
        m.put(KernelCodes.OA_OD_ER, new Name("BH tai nạn lao động, bệnh nghề nghiệp",
                "Occupational accident and disease insurance (employer)"));
        m.put(KernelCodes.TU_EE, new Name("Đoàn phí công đoàn", "Trade union dues"));
        m.put(KernelCodes.TU_ER, new Name("Kinh phí công đoàn", "Trade union fee (employer)"));
        m.put(KernelCodes.PIT, new Name("Thuế TNCN", "Personal income tax"));
        m.put(KernelCodes.PIT_EMPLOYER_BORNE, new Name("Thuế TNCN người sử dụng lao động chịu",
                "PIT borne by the employer"));
        m.put(KernelCodes.NET_PAY, new Name("Thực lĩnh", "Net pay"));
        m.put(KernelCodes.LOAN_RECOVERY, new Name("Thu hồi khoản vay", "Loan recovery"));
        m.put(KernelCodes.ADVANCE_RECOVERY, new Name("Thu hồi tạm ứng", "Advance recovery"));
        m.put(KernelCodes.NET_ROUNDING, new Name("Làm tròn thực lĩnh", "Net pay rounding"));
        m.put(KernelCodes.SUSPENSION_UNPAID, new Name("Tạm hoãn hợp đồng lao động", "Contract suspension"));
        m.put(KernelCodes.WAGE_PROTECTION, new Name("Bảo đảm tiền lương khi chuyển làm công việc khác",
                "Wage protection on temporary transfer"));
        m.put(RunResults.PIT_FINALISATION, new Name("Quyết toán thuế TNCN", "PIT finalisation"));
        m.put(SettlementItems.LEAVE_PAYOUT, new Name("Thanh toán ngày phép chưa nghỉ", "Unused leave payout"));
        m.put(SettlementItems.LEAVE_RECOVERY, new Name("Thu hồi ngày phép nghỉ trước", "Advance leave recovery"));
        m.put(SettlementItems.NOTICE_PAY, new Name("Tiền lương những ngày không báo trước (NSDLĐ trả)",
                "Pay in lieu of notice"));
        m.put(SettlementItems.NOTICE_PENALTY, new Name("Bồi thường vi phạm thời hạn báo trước",
                "Notice period shortfall"));
        m.put(SettlementItems.SEVERANCE_PAY, new Name("Trợ cấp thôi việc", "Severance allowance"));
        m.put(SettlementItems.JOB_LOSS_PAY, new Name("Trợ cấp mất việc làm", "Job loss allowance"));
        m.put("TRAINING_REFUND", new Name("Hoàn trả chi phí đào tạo", "Training cost refund"));
        m.put("SETTLEMENT_DAMAGE", new Name("Bồi thường thiệt hại", "Damage compensation"));
        m.put("SETTLEMENT_OTHER_DEDUCTION", new Name("Khấu trừ khác khi nghỉ việc", "Other settlement deduction"));
        m.put("SETTLEMENT_OTHER_EARNING", new Name("Khoản thu nhập khác khi nghỉ việc", "Other settlement earning"));
        // Dev3 pay-p2: retro pay taxed in its origin month (BR-PAY-064)
        m.put("PIT_RETRO", new Name("Thuế TNCN truy lĩnh tính theo tháng phát sinh",
                "PIT on retro pay recalculated in the origin month"));
        m.put("PIT_RETRO_BASE", new Name("Thu nhập truy lĩnh tính thuế theo tháng phát sinh",
                "Retro pay taxed in the origin month (information)"));
        return Map.copyOf(m);
    }
}
