package vn.yourhrm.saas.internal.domain.golive;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * The P9 load order of a go-live (BRD 06 §3 P9 step 2, BR-SAAS-069/071, ADR-0037 §5): org structure →
 * {@code OB_EMPLOYEE_MASTER} (and its sheets) → salary history → {@code OB_SI_HISTORY} → {@code OB_YTD_PAYROLL} →
 * {@code OB_LEAVE_BALANCE} (and the year-to-date overtime) → {@code OB_LOAN}. A step is done when its anchor import type
 * has a committed opening-balance job for the legal entity; a template of a later step may be loaded only when every
 * earlier step is done, skipped or not required. The import types themselves are registered by their owner modules on
 * Core's engine; SaaS only orders them.
 *
 * <p>Which steps may be skipped is {@code [high-uncertainty]}: the BRD lists every template but does not say which are
 * mandatory. Assumed: org, employee master and (for a go-live after January) the year to date are mandatory; salary
 * history, SI history, leave and loans may be declared "no data" on the plan.
 */
public enum LoadStep {

    ORG("Cơ cấu tổ chức, vị trí, trung tâm chi phí", "Org units, positions, cost centres", "CORE_ORG_UNIT",
            List.of("CORE_ORG_UNIT", "CORE_COST_CENTRE"), false),
    EMPLOYEE_MASTER("Hồ sơ nhân viên gốc", "Employee master", "OB_EMPLOYEE_MASTER",
            List.of("OB_EMPLOYEE_MASTER", "OB_EMP_CONTACT", "OB_EMP_ASSIGNMENT", "OB_EMP_CONTRACT", "OB_EMP_SALARY",
                    "OB_EMP_FAMILY", "OB_EMP_BANK", "OB_EMP_SERVICE_HISTORY"), false),
    SALARY_HISTORY("Lịch sử lương", "Salary history", "OB_EMP_SALARY_HISTORY", List.of("OB_EMP_SALARY_HISTORY"), true),
    SI_HISTORY("Lịch sử đóng BHXH", "SI contribution history", "OB_SI_HISTORY", List.of("OB_SI_HISTORY"), true),
    YTD_PAYROLL("Thu nhập, bảo hiểm, thuế TNCN lũy kế theo tháng", "Monthly year-to-date pay, insurance and PIT",
            "OB_YTD_PAYROLL", List.of("OB_YTD_PAYROLL"), false),
    LEAVE("Số dư phép và giờ làm thêm lũy kế", "Leave balances and year-to-date overtime", "OB_LEAVE_BALANCE",
            List.of("OB_LEAVE_BALANCE", "OB_OT_YTD"), true),
    LOAN("Khoản vay và tạm ứng còn dư nợ", "Outstanding loans and advances", "OB_LOAN", List.of("OB_LOAN"), true);

    /** The optional legacy final payroll of the one-month comparison (BR-SAAS-073); outside the load order. */
    public static final String LEGACY_PAYROLL = "PAY_LEGACY_PAYROLL";

    private final String nameVi;
    private final String nameEn;
    private final String anchor;
    private final List<String> importTypes;
    private final boolean skippable;

    LoadStep(String nameVi, String nameEn, String anchor, List<String> importTypes, boolean skippable) {
        this.nameVi = nameVi;
        this.nameEn = nameEn;
        this.anchor = anchor;
        this.importTypes = importTypes;
        this.skippable = skippable;
    }

    public String nameVi() {
        return nameVi;
    }

    public String nameEn() {
        return nameEn;
    }

    public String anchor() {
        return anchor;
    }

    public List<String> importTypes() {
        return importTypes;
    }

    public boolean skippable() {
        return skippable;
    }

    /** The year to date is not needed for a January go-live (BR-SAAS-089, US-SAAS-063). */
    public boolean required(LocalDate goLiveMonth) {
        return this != YTD_PAYROLL || goLiveMonth.getMonthValue() > 1;
    }

    public static Optional<LoadStep> of(String importType) {
        for (LoadStep s : values()) {
            if (s.importTypes.contains(importType)) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }
}
