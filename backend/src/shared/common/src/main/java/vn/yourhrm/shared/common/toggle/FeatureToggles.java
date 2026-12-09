package vn.yourhrm.shared.common.toggle;

/**
 * Calculation toggles per tenant and release ring (NFR-SAAS-015, US-SAAS-072; P1 = configuration toggles, R2-19).
 * Implemented by the SaaS module: a toggle is on for the tenant of the current {@code TenantContext} when its ring is
 * one of the toggle's rings, when the toggle's announced date has come, or when the tenant opted in early. Modules
 * guard a changed calculation with {@code isOn(key)}; an unknown key is off (fail safe: old behaviour).
 */
public interface FeatureToggles {

    boolean isOn(String key);
}
