package vn.yourhrm.saas.internal.domain.legal;

/**
 * How far a tenant may depart from a statutory value ({@code saas.legal_param_definition.override_rule}, ADR-0010
 * §4): not at all, freely, only upwards (a minimum the law sets, e.g. a minimum wage) or only downwards (a maximum,
 * e.g. an hours limit).
 */
public enum OverrideRule {
    NONE, ANY, FLOOR, CAP
}
