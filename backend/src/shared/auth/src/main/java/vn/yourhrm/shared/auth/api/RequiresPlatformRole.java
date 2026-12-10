package vn.yourhrm.shared.auth.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The declaration of an operator back-office endpoint ({@code /api/v1/platform/**}): the signed-in
 * {@link PlatformOperator} must hold at least one of the roles. Platform handlers carry this instead of
 * {@link RequiresPermission} (tenant RBAC does not apply to operators); outside {@code /api/v1/platform/**} it
 * declares nothing, so a tenant endpoint can never be opened by it.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD})
public @interface RequiresPlatformRole {

    /** Any one of these platform roles is enough. */
    String[] value();
}
