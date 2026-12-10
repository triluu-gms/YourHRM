package vn.yourhrm.saas.internal.infra.bus;

import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The outbox relay's pool, as login role {@code yhrm_relay} (ADR-0004 rev. 2): SELECT and UPDATE
 * ({@code published_at}) on every module's {@code outbox_event} through its relay policies, and EXECUTE on
 * {@code saas.enqueue_event_delivery}; nothing else. The delivery worker also reads event envelopes through it, so a
 * payload never passes through {@code saas.job} (pointer only).
 */
public final class RelayDb implements AutoCloseable {

    public static final String TX = "busRelayTransactionManager";

    private final HikariDataSource dataSource;
    private final JdbcClient jdbc;

    RelayDb(HikariDataSource dataSource) {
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
