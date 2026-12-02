package vn.yourhrm.payroll.internal.infra;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Payroll's own connection pool, as login role {@code yhrm_app_pay} (ADR-0021): DML only on schema {@code pay},
 * INSERT on {@code audit.audit_event} (the row-audit triggers). Deliberately NOT exposed as a {@link DataSource} or
 * {@link JdbcClient} bean, so Spring Boot keeps auto-configuring Core's primary ones.
 *
 * <p>Every statement must run inside a Payroll transaction ({@link PayTransactional}), which first sets the tenant
 * context; without one RLS returns no rows (fail closed).
 */
public final class PayDb implements AutoCloseable {

    /** Bean name of Payroll's transaction manager. */
    public static final String TX = "payTransactionManager";

    private final HikariDataSource dataSource;
    private final JdbcClient jdbc;

    PayDb(HikariDataSource dataSource) {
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
