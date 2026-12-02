package vn.yourhrm.payroll.internal.domain.component;

/**
 * What a prorated component is divided by (BR-PAY-022/023; DDL {@code component_version_proration_ck}): the standard
 * days or hours of the period (as published by the pay group's standard-day method, BR-PAY-009) or calendar days.
 */
public enum ProrationBasis {
    STD_DAYS, STD_HOURS, CALENDAR_DAYS;

    public static ProrationBasis parse(String raw) {
        return Inputs.parseEnum(ProrationBasis.class, raw, "invalid-proration-basis", "The proration basis");
    }
}
