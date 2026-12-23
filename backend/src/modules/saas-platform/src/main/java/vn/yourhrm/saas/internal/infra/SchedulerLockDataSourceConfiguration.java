package vn.yourhrm.saas.internal.infra;

import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * The scheduler lock pool (CORE-P2-21, see {@link SchedulerLockDb}). Properties, all optional:
 * {@code yhrm.scheduler.datasource.url} (unset = reuse the SaaS pool), {@code .username} (default: the SaaS pool's
 * user), {@code .password} (default: the SaaS pool's password), {@code .maximum-pool-size} (default: scheduler pool
 * size + 1; one connection is held for the whole run of each task).
 */
@Configuration(proxyBeanMethods = false)
class SchedulerLockDataSourceConfiguration {

    private static final Logger log = LoggerFactory.getLogger(SchedulerLockDataSourceConfiguration.class);

    @Bean(destroyMethod = "close")
    SchedulerLockDb schedulerLockDb(Environment env, SaasDb saasDb) {
        String url = env.getProperty("yhrm.scheduler.datasource.url");
        if (url == null || url.isBlank()) {
            log.info("Scheduler locks on the SaaS pool (yhrm.scheduler.datasource.url not set: no PgBouncer assumed)");
            return new SchedulerLockDb(saasDb.dataSource());
        }
        HikariDataSource ds = new HikariDataSource();
        ds.setPoolName("yhrm-scheduler-lock");
        ds.setJdbcUrl(url);
        ds.setUsername(env.getProperty("yhrm.scheduler.datasource.username",
                env.getProperty("yhrm.saas.datasource.username", "yhrm_app_saas")));
        ds.setPassword(env.getProperty("yhrm.scheduler.datasource.password",
                env.getProperty("yhrm.saas.datasource.password", "")));
        int tasks = env.getProperty("yhrm.saas.scheduler.pool-size", Integer.class, 4);
        ds.setMaximumPoolSize(env.getProperty("yhrm.scheduler.datasource.maximum-pool-size", Integer.class, tasks + 1));
        ds.setMinimumIdle(0);
        log.info("Scheduler locks on a dedicated direct pool {}", url.replaceAll("password=[^&]*", "password=***"));
        return new SchedulerLockDb(ds);
    }
}
