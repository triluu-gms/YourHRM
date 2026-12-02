package vn.yourhrm.payroll.internal.domain.component;

/** Where a version appears on the payslip (BR-PAY-001): group code, order within the payslip and visibility. */
public record PayslipSettings(String group, int displayOrder, boolean show) {
}
