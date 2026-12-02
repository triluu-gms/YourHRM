package vn.yourhrm.payroll.internal.domain.component;

/** PIT treatment of a component (BR-PAY-002/003; DDL {@code component_version_pit_ck}). Independent of SI. */
public enum PitTreatment {
    /** Chịu thuế: fully part of taxable income. */
    TAXABLE,
    /** Miễn thuế: fully exempt. */
    EXEMPT,
    /** Miễn một phần: exempt up to a cap (an LPS parameter key or a company-policy amount); the excess is taxable. */
    PARTIAL_EXEMPT;

    public static PitTreatment parse(String raw) {
        return Inputs.parseEnum(PitTreatment.class, raw, "invalid-pit-treatment", "The PIT treatment");
    }
}
