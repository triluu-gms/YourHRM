package vn.yourhrm.payroll.internal.domain.component;

/**
 * The period a PIT exemption cap applies to (BR-PAY-003; DDL {@code component_version_cap_period_ck}): a monthly cap
 * (meal allowance) or a yearly one tracked year-to-date (uniform).
 */
public enum PitCapPeriod {
    MONTH, YEAR;

    public static PitCapPeriod parse(String raw) {
        return Inputs.parseEnum(PitCapPeriod.class, raw, "invalid-pit-cap-period", "The PIT cap period");
    }
}
