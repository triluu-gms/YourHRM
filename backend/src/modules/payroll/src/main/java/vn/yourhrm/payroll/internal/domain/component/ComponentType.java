package vn.yourhrm.payroll.internal.domain.component;

/** The kind of a pay component (BR-PAY-001; DDL {@code salary_component_type_ck}). */
public enum ComponentType {
    /** Thu nhập: basic salary, bonus, overtime pay ... */
    EARNING,
    /** Phụ cấp: allowances (meal, phone, responsibility ...). */
    ALLOWANCE,
    /** Khấu trừ: employee deductions (SI/HI/UI employee share, PIT, union fee, loan instalment ...). */
    DEDUCTION,
    /** Chi phí của người sử dụng lao động: employer SI/HI/UI/OA-OD and KPCĐ, not paid to the employee. */
    EMPLOYER_CONTRIBUTION,
    /** Mục thông tin: shown or used in calculation only (paid days, OT hours ...), never paid. */
    INFORMATION;

    public static ComponentType parse(String raw) {
        return Inputs.parseEnum(ComponentType.class, raw, "invalid-component-type", "The component type");
    }
}
