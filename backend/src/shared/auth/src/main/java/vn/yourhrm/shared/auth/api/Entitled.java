package vn.yourhrm.shared.auth.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The tenant must be entitled to every listed feature key (e.g. {@code module.pay},
 * {@code feature.pay.net_to_gross}) to call the endpoint (BR-SAAS-008); otherwise 403 {@code feature-not-entitled}.
 * A feature whose subscription ended (US-SAAS-007) still answers reads (GET, HEAD, OPTIONS) and refuses changes with
 * 403 {@code feature-read-only}. Checked after authentication and before the permission check, for the legal entity
 * the request names (the {@link #legalEntityOf()} record's when its id is in the path, else path variable or query
 * parameter {@link #legalEntityParam()}, each one when repeated); a request
 * that names none needs the feature tenant-wide or for at least one legal entity, and a service checks a legal entity
 * found in the body or a record with {@link EntitlementCheck}. In
 * addition to, never instead of, {@link RequiresPermission}. A method-level declaration (or {@link Baseline}) replaces
 * the class-level one. Runtime reference services other modules call are not gated (ADR-0003 §5). Without an
 * {@code Entitlements} implementation nothing is gated.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface Entitled {

    String[] value();

    /** Name of the path variable or query parameter that holds the legal entity the request is about. */
    String legalEntityParam() default "legalEntityId";

    /**
     * Kind of the record the path variable {@link #recordParam()} names (e.g. {@code pay.run}), whose legal entity
     * ({@link vn.yourhrm.shared.auth.api.spi.LegalEntityLookup}) is checked when that variable is present; empty =
     * none.
     */
    String legalEntityOf() default "";

    /** Path variable holding the id of the {@link #legalEntityOf()} record. */
    String recordParam() default "id";
}
