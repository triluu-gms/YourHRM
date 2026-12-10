package vn.yourhrm.saas.internal.infra;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;
import vn.yourhrm.shared.common.tenancy.TenantAwareDataSourceTransactionManager;

/**
 * The SaaS pool and transaction manager (ADR-0021). Properties, all optional:
 * {@code yhrm.saas.datasource.url} (default: {@code spring.datasource.url}, same database),
 * {@code .username} (default {@code yhrm_app_saas}), {@code .password}, {@code .maximum-pool-size} (default 5).
 */
@Configuration(proxyBeanMethods = false)
class SaasDataSourceConfiguration {

    @Bean(destroyMethod = "close")
    SaasDb saasDb(Environment env) {
        HikariDataSource ds = new HikariDataSource();
        ds.setPoolName("yhrm-saas");
        ds.setJdbcUrl(env.getProperty("yhrm.saas.datasource.url", env.getRequiredProperty("spring.datasource.url")));
        ds.setUsername(env.getProperty("yhrm.saas.datasource.username", "yhrm_app_saas"));
        ds.setPassword(env.getProperty("yhrm.saas.datasource.password", ""));
        ds.setMaximumPoolSize(env.getProperty("yhrm.saas.datasource.maximum-pool-size", Integer.class, 5));
        // No session-level SET: the tenant context is set per TRANSACTION by the transaction manager.
        return new SaasDb(ds);
    }

    @Bean(name = SaasDb.TX)
    PlatformTransactionManager saasTransactionManager(SaasDb db) {
        return new TenantAwareDataSourceTransactionManager(db.dataSource());
    }
}
