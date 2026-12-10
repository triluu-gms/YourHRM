package vn.yourhrm.saas.internal.infra;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;
import vn.yourhrm.shared.common.tenancy.TenantAwareDataSourceTransactionManager;

/**
 * The operator back-office pool. Properties, all optional: {@code yhrm.saas.platform-datasource.url} (default:
 * {@code spring.datasource.url}), {@code .username} (default {@code yhrm_platform}), {@code .password},
 * {@code .maximum-pool-size} (default 2: a handful of operators). The pool opens its connections lazily
 * ({@code minimum-idle} 0), so an installation without operator access never logs in as {@code yhrm_platform}.
 */
@Configuration(proxyBeanMethods = false)
class PlatformDataSourceConfiguration {

    @Bean(destroyMethod = "close")
    PlatformDb platformDb(Environment env) {
        HikariDataSource ds = new HikariDataSource();
        ds.setPoolName("yhrm-platform");
        ds.setJdbcUrl(env.getProperty("yhrm.saas.platform-datasource.url",
                env.getRequiredProperty("spring.datasource.url")));
        ds.setUsername(env.getProperty("yhrm.saas.platform-datasource.username", "yhrm_platform"));
        ds.setPassword(env.getProperty("yhrm.saas.platform-datasource.password", ""));
        ds.setMaximumPoolSize(env.getProperty("yhrm.saas.platform-datasource.maximum-pool-size", Integer.class, 2));
        ds.setMinimumIdle(0);
        ds.setInitializationFailTimeout(-1);
        return new PlatformDb(ds);
    }

    @Bean(name = PlatformDb.TX)
    PlatformTransactionManager saasPlatformTransactionManager(PlatformDb db) {
        return new TenantAwareDataSourceTransactionManager(db.dataSource());
    }
}
