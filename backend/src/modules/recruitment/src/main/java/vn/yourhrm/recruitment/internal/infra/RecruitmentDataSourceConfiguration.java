package vn.yourhrm.recruitment.internal.infra;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;
import vn.yourhrm.shared.common.tenancy.TenantAwareDataSourceTransactionManager;

/**
 * Recruitment's pool and transaction manager (ADR-0021). Properties, all optional:
 * {@code yhrm.recruitment.datasource.url} (default: {@code spring.datasource.url}, same database),
 * {@code .username} (default {@code yhrm_app_rec}), {@code .password}, {@code .maximum-pool-size} (default 10).
 */
@Configuration(proxyBeanMethods = false)
class RecruitmentDataSourceConfiguration {

    @Bean(destroyMethod = "close")
    RecDb attDb(Environment env) {
        HikariDataSource ds = new HikariDataSource();
        ds.setPoolName("yhrm-rec");
        ds.setJdbcUrl(env.getProperty("yhrm.recruitment.datasource.url",
                env.getRequiredProperty("spring.datasource.url")));
        ds.setUsername(env.getProperty("yhrm.recruitment.datasource.username", "yhrm_app_rec"));
        ds.setPassword(env.getProperty("yhrm.recruitment.datasource.password", ""));
        ds.setMaximumPoolSize(env.getProperty("yhrm.recruitment.datasource.maximum-pool-size", Integer.class, 10));
        // No session-level SET: the tenant context is set per TRANSACTION by the transaction manager.
        return new RecDb(ds);
    }

    @Bean(name = RecDb.TX)
    PlatformTransactionManager recTransactionManager(RecDb db) {
        return new TenantAwareDataSourceTransactionManager(db.dataSource());
    }
}
