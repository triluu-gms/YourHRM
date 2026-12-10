package vn.yourhrm.shared.auth.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The suspension allow-list (BR-SAAS-017, US-SAAS-002, ADR-0011): a tenant endpoint that keeps working, writes
 * included, while the tenant is SUSPENDED (read-only or locked) or TERMINATING, for every user of the tenant. Only the
 * statutory and data-subject rights belong here: the employee's own payslip and PIT withholding certificate, the
 * owner's data export and data-subject requests. In addition to, never instead of, {@link RequiresPermission}.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface AllowedWhileSuspended {

    /** Which allow-list right the endpoint serves. */
    String reason();
}
