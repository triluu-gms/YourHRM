package vn.yourhrm.saas.internal.infra;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;

/**
 * The connections on which the platform task scheduler takes its session advisory locks (CORE-P2-21). A session lock
 * lives as long as the server session, so these connections must reach PostgreSQL directly: behind a PgBouncer in
 * transaction mode two application nodes could share or lose a server session and run the same task twice.
 *
 * <p>Configured by {@code yhrm.scheduler.datasource.*} ({@code url}, {@code username}, {@code password},
 * {@code maximum-pool-size}). Without a URL (dev, tests) the SaaS pool is reused, which is fine where there is no
 * PgBouncer. The direct endpoint must be the same database as the application (advisory locks are per database).
 */
public final class SchedulerLockDb implements AutoCloseable {

    private final DataSource dataSource;
    private final HikariDataSource owned;
    private final boolean dedicated;

    SchedulerLockDb(DataSource shared) {
        this.dataSource = shared;
        this.owned = null;
        this.dedicated = false;
    }

    SchedulerLockDb(HikariDataSource dedicated) {
        this.dataSource = dedicated;
        this.owned = dedicated;
        this.dedicated = true;
    }

    /** Wraps any data source (tests: a second scheduler instance on its own connections). */
    public static SchedulerLockDb of(DataSource dataSource) {
        return new SchedulerLockDb(dataSource);
    }

    public DataSource dataSource() {
        return dataSource;
    }

    /** True when {@code yhrm.scheduler.datasource.url} configured a pool of its own. */
    public boolean dedicated() {
        return dedicated;
    }

    @Override
    public void close() {
        if (owned != null) {
            owned.close();
        }
    }
}
