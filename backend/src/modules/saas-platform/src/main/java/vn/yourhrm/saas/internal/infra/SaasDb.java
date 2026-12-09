package vn.yourhrm.saas.internal.infra;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * SaaS Platform's own connection pool, as login role {@code yhrm_app_saas} (ADR-0021): SELECT on the global legal
 * packs, DML on the tenant tables of schema {@code saas} under RLS. Deliberately NOT exposed as a {@link DataSource}
 * or {@link JdbcClient} bean, so Spring Boot keeps auto-configuring Core's primary ones.
 *
 * <p>Every statement runs inside a SaaS transaction ({@link SaasTransactional}), which first sets the tenant (or
 * platform) context; without one RLS returns no tenant rows (fail closed).
 */
public final class SaasDb implements AutoCloseable {

    /** Bean name of the SaaS transaction manager. */
    public static final String TX = "saasTransactionManager";

    private final HikariDataSource dataSource;
    private final JdbcClient jdbc;

    SaasDb(HikariDataSource dataSource) {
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
