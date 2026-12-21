package vn.yourhrm.shared.auth.api;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The endpoint is refused while an operator views the tenant as a user (BR-SAAS-035, D-dev3-07/08/13): 403
 * {@code blocked-during-impersonation}, the attempt still in the tenant's operator access log. For approvals,
 * password/MFA, pay release and bank files, signing, exports, API keys / OAuth secrets / webhooks, offboarding,
 * ownership transfer and plan/payment changes. A plain support session (no impersonation) is not affected: its own
 * read-only / module rules apply. A method-level declaration or one on the controller class both count.
 *
 * <p>Transition (D-dev3-13): until every branch has annotated its handlers, Core's path-segment list keeps refusing
 * the same requests too; the annotation is the rule, the list goes once all branches are merged.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface BlockedDuringImpersonation {

    /** Why (log and access log), e.g. {@code CREDENTIAL}, {@code EXPORT}, {@code OWNER_ONLY}. */
    String value() default "ANNOTATED";
}
