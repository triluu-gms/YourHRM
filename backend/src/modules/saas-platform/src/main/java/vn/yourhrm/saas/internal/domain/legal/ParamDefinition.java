package vn.yourhrm.saas.internal.domain.legal;

/**
 * A typed legal parameter key ({@code saas.legal_param_definition}, US-SAAS-030).
 *
 * @param valueType     SCALAR, TABLE, MAP or CALENDAR_TEMPLATE
 * @param scalarType    for SCALAR: NUMBER, INT, MONEY, RATE, BOOL, TEXT or DATE; otherwise {@code null}
 * @param overrideScope most specific override level allowed; {@code null} when {@code overrideRule} is NONE
 */
public record ParamDefinition(String key, String domainCode, String valueType, String scalarType, String unit,
        OverrideRule overrideRule, OverrideLevel overrideScope, String descriptionVi, String descriptionEn) {

    public boolean overridable() {
        return overrideRule != OverrideRule.NONE;
    }

    public boolean numeric() {
        return "SCALAR".equals(valueType) && scalarType != null
                && switch (scalarType) {
                    case "NUMBER", "INT", "MONEY", "RATE" -> true;
                    default -> false;
                };
    }

    public boolean isMap() {
        return "MAP".equals(valueType);
    }
}
