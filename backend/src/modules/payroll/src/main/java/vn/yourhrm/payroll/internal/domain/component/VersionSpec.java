package vn.yourhrm.payroll.internal.domain.component;

/**
 * The editable content of a component version (BR-PAY-001/002/004/012): its validity, calculation and payslip
 * settings and the independent PIT / SI / KPCĐ / proration / gross-net / basis flags (BR-PAY-002, US-PAY-010). Built
 * through {@link VersionRules#spec}.
 */
public record VersionSpec(EffectivePeriod period, CalcSettings calc, PayslipSettings payslip, TreatmentFlags flags) {
}
