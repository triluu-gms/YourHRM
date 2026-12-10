package vn.yourhrm.saas.internal.infra;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The operator back-office pool, as login role {@code yhrm_platform} (001_saas.sql: platform tables, legal pack
 * authoring, every tenant's rows of the {@code saas} tenant tables through its {@code platform_all} policies; no
 * access to module schemas). Used only by {@code /api/v1/platform/**} services, inside {@link PlatformTransactional}
 * with the operator bound ({@code PlatformContext.callAsOperator}), so the row audit names the operator.
 */
public final class PlatformDb implements AutoCloseable {

    /** Bean name of the platform transaction manager. */
    public static final String TX = "saasPlatformTransactionManager";

    private final HikariDataSource dataSource;
    private final JdbcClient jdbc;

    PlatformDb(HikariDataSource dataSource) {
        this.dataSource = dataSource;
        this.jdbc = JdbcClient.create(dataSource);
    }

    public JdbcClient jdbc() {
        return jdbc;
    }

    public DataSource dataSource() {
        return dataSource;
    }

    @Override
    public void close() {
        dataSource.close();
    }
}
