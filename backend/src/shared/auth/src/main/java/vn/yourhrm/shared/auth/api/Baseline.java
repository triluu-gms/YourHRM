package vn.yourhrm.shared.auth.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The endpoint belongs to an always-on capability (R2-18, BR-SAAS-091: e.g. {@code baseline.people.master}) or is a
 * runtime reference service other modules and every tenant use (ADR-0003 §5): it is never gated by the subscription.
 * On a method it overrides a class-level {@link Entitled}. Every controller of a sellable module (People, T&A,
 * Payroll) declares either {@link Entitled} or this (ArchUnit), so an endpoint is never left ungated by accident.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface Baseline {

    /** The baseline capability key, or the reason the endpoint is always on. */
    String value();
}
