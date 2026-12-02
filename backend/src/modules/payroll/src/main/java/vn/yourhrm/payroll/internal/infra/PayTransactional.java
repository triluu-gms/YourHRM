package vn.yourhrm.payroll.internal.infra;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.core.annotation.AliasFor;
import org.springframework.transaction.annotation.Transactional;

/**
 * A transaction on Payroll's pool ({@link PayDb#TX}). Use it on every Payroll service method that touches {@code pay};
 * a plain {@code @Transactional} would open a transaction on Core's pool instead.
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Transactional(transactionManager = PayDb.TX)
public @interface PayTransactional {

    @AliasFor(annotation = Transactional.class)
    boolean readOnly() default false;
}
