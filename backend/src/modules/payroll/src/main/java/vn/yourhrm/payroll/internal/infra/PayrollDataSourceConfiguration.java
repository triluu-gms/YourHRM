package vn.yourhrm.payroll.internal.infra;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;
import vn.yourhrm.shared.common.tenancy.TenantAwareDataSourceTransactionManager;

/**
 * Payroll's pool and transaction manager (ADR-0021). Properties, all optional:
 * {@code yhrm.payroll.datasource.url} (default: {@code spring.datasource.url}, same database),
 * {@code .username} (default {@code yhrm_app_pay}), {@code .password}, {@code .maximum-pool-size} (default 10).
 */
@Configuration(proxyBeanMethods = false)
class PayrollDataSourceConfiguration {

    @Bean(destroyMethod = "close")
    PayDb payDb(Environment env) {
        HikariDataSource ds = new HikariDataSource();
        ds.setPoolName("yhrm-pay");
        ds.setJdbcUrl(env.getProperty("yhrm.payroll.datasource.url",
                env.getRequiredProperty("spring.datasource.url")));
        ds.setUsername(env.getProperty("yhrm.payroll.datasource.username", "yhrm_app_pay"));
        ds.setPassword(env.getProperty("yhrm.payroll.datasource.password", ""));
        ds.setMaximumPoolSize(env.getProperty("yhrm.payroll.datasource.maximum-pool-size", Integer.class, 10));
        // No session-level SET: the tenant context is set per TRANSACTION by the transaction manager.
        return new PayDb(ds);
    }

    @Bean(name = PayDb.TX)
    PlatformTransactionManager payTransactionManager(PayDb db) {
        return new TenantAwareDataSourceTransactionManager(db.dataSource());
    }
}
