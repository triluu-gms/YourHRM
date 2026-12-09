package vn.yourhrm.shared.auth.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The tenant must be entitled to every listed feature key (e.g. {@code module.pay},
 * {@code feature.pay.net_to_gross}) to call the endpoint (BR-SAAS-008); otherwise 403 {@code feature-not-entitled}.
 * Checked tenant-wide, after authentication and before the permission check. In addition to, never instead of,
 * {@link RequiresPermission}. Runtime reference services other modules call are not gated (ADR-0003 §5).
 * Without an {@code Entitlements} implementation (tests) nothing is gated.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface Entitled {

    String[] value();
}
