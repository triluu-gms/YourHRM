package vn.yourhrm.saas.internal.infra;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.core.annotation.AliasFor;
import org.springframework.transaction.annotation.Transactional;

/**
 * A transaction on the SaaS pool ({@link SaasDb#TX}). Use it on every SaaS service method that touches {@code saas};
 * a plain {@code @Transactional} would open a transaction on Core's pool instead.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Transactional(transactionManager = SaasDb.TX)
public @interface SaasTransactional {

    @AliasFor(annotation = Transactional.class)
    boolean readOnly() default false;
}
