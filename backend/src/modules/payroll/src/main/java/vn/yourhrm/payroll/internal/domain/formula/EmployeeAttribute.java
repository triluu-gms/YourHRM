package vn.yourhrm.payroll.internal.domain.formula;

import java.util.Arrays;
import java.util.Optional;
import vn.yourhrm.shared.expression.YflType;

/**
 * The fixed allow-list of employee attributes a formula may read with {@code EMP("name")} (US-PAY-003). Values come
 * from Payroll's People projection ({@code pay.employee_pay_profile}) and the salary frozen for the run
 * ({@code pay.ext_hr_salary}); nothing else of People is reachable, and no P3 value is on the list. A required
 * attribute that is not set is a calculation error ({@code ATTRIBUTE_MISSING}); an optional one is BLANK and may be
 * tested with {@code ISBLANK}.
 */
public enum EmployeeAttribute {

    HIRE_DATE("hire_date", YflType.DATE, true, "Ngày vào làm", "Hire date"),
    END_DATE("end_date", YflType.DATE, false, "Ngày chấm dứt (nếu có)", "End date, if any"),
    SENIORITY_DATE("seniority_date", YflType.DATE, false, "Ngày tính thâm niên", "Seniority date"),
    WORKER_CATEGORY("worker_category", YflType.TEXT, true, "Loại lao động (EMPLOYEE, EXPAT, APPRENTICE...)",
            "Worker category (EMPLOYEE, EXPAT, APPRENTICE...)"),
    EMPLOYEE_CATEGORY("employee_category", YflType.TEXT, false, "Nhóm nhân viên (văn phòng, nhà máy...)",
            "Employee category (office, factory...)"),
    CONTRACT_TYPE("contract_type", YflType.TEXT, false, "Loại hợp đồng hiện hành", "Current contract type"),
    PAY_BASIS("pay_basis", YflType.TEXT, true, "Cơ sở lương GROSS hoặc NET", "Pay basis GROSS or NET"),
    TAX_RESIDENCY("tax_residency", YflType.TEXT, true, "Cư trú thuế RESIDENT hoặc NON_RESIDENT",
            "Tax residency RESIDENT or NON_RESIDENT"),
    GRADE_CODE("grade_code", YflType.TEXT, false, "Mã ngạch", "Grade code"),
    STEP_CODE("step_code", YflType.TEXT, false, "Mã bậc lương", "Pay scale step code"),
    PAY_SCALE_CODE("pay_scale_code", YflType.TEXT, false, "Mã thang lương", "Pay scale code"),
    AGREED_SALARY("agreed_salary", YflType.DECIMAL, true, "Lương thỏa thuận của kỳ (đã đóng băng cho run)",
            "Agreed salary of the period (frozen for the run)"),
    IS_TRADE_UNION_MEMBER("is_trade_union_member", YflType.BOOLEAN, true, "Là đoàn viên công đoàn",
            "Trade union member"),
    DEPENDANT_COUNT("dependant_count", YflType.INTEGER, true, "Số người phụ thuộc được giảm trừ",
            "Number of dependants for the PIT deduction");

    private final String code;
    private final YflType type;
    private final boolean required;
    private final String labelVi;
    private final String labelEn;

    EmployeeAttribute(String code, YflType type, boolean required, String labelVi, String labelEn) {
        this.code = code;
        this.type = type;
        this.required = required;
        this.labelVi = labelVi;
        this.labelEn = labelEn;
    }

    public static Optional<EmployeeAttribute> byCode(String code) {
        return Arrays.stream(values()).filter(a -> a.code.equals(code)).findFirst();
    }

    public String code() {
        return code;
    }

    public YflType type() {
        return type;
    }

    public boolean required() {
        return required;
    }

    public String labelVi() {
        return labelVi;
    }

    public String labelEn() {
        return labelEn;
    }
}
