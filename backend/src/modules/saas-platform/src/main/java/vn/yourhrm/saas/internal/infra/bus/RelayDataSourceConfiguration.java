package vn.yourhrm.saas.internal.infra.bus;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.transaction.PlatformTransactionManager;
import vn.yourhrm.shared.common.tenancy.TenantAwareDataSourceTransactionManager;

/**
 * The relay pool. Properties, all optional: {@code yhrm.saas.relay-datasource.url} (default
 * {@code spring.datasource.url}), {@code .username} (default {@code yhrm_relay}), {@code .password},
 * {@code .maximum-pool-size} (default 2). Connections open lazily.
 */
@Configuration(proxyBeanMethods = false)
class RelayDataSourceConfiguration {

    @Bean(destroyMethod = "close")
    RelayDb relayDb(Environment env) {
        HikariDataSource ds = new HikariDataSource();
        ds.setPoolName("yhrm-relay");
        ds.setJdbcUrl(env.getProperty("yhrm.saas.relay-datasource.url",
                env.getRequiredProperty("spring.datasource.url")));
        ds.setUsername(env.getProperty("yhrm.saas.relay-datasource.username", "yhrm_relay"));
        ds.setPassword(env.getProperty("yhrm.saas.relay-datasource.password", ""));
        ds.setMaximumPoolSize(env.getProperty("yhrm.saas.relay-datasource.maximum-pool-size", Integer.class, 2));
        ds.setMinimumIdle(0);
        ds.setInitializationFailTimeout(-1);
        return new RelayDb(ds);
    }

    @Bean(name = RelayDb.TX)
    PlatformTransactionManager busRelayTransactionManager(RelayDb db) {
        return new TenantAwareDataSourceTransactionManager(db.dataSource());
    }
}
