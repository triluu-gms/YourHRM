package vn.yourhrm.support;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.Container.ExecResult;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;
import vn.yourhrm.migration.SchemaMigrator;

/**
 * One throw-away PostgreSQL 17 per test JVM, built by the migration pipeline ({@link SchemaMigrator}: the frozen DDL
 * baseline database/postgresql/ddl/000..007 plus database/postgresql/migrations), then the dev seed script.
 * The DDL files are also copied to /yhrm-ddl/ in the container, for tests that load them by psql.
 * The application connects as the real runtime roles yhrm_app_core and yhrm_app_hr (test-only passwords set here),
 * so RLS is exercised exactly as in production. The developer database (container YHRMDB) is never used.
 */
public final class PostgresTestDatabase {

    public static final String APP_ROLE = "yhrm_app_core";
    public static final String APP_PASSWORD = "test-only-app-core";
    /** People's own pool (ADR-0021). */
    public static final String HR_ROLE = "yhrm_app_hr";
    public static final String HR_PASSWORD = "test-only-app-hr";
    /** Time & Attendance's own pool (ADR-0021). */
    public static final String ATT_ROLE = "yhrm_app_att";
    public static final String ATT_PASSWORD = "test-only-app-att";
    /** Payroll's own pool (ADR-0021). */
    public static final String PAY_ROLE = "yhrm_app_pay";
    public static final String PAY_PASSWORD = "test-only-app-pay";
    /** Recruitment's own pool (ADR-0021). */
    public static final String REC_ROLE = "yhrm_app_rec";
    public static final String REC_PASSWORD = "test-only-app-rec";

    public static final String SAAS_ROLE = "yhrm_app_saas";
    public static final String SAAS_PASSWORD = "test-only-app-saas";
    /** Flyway's role (ADR-0031): member of yhrm_owner. */
    public static final String MIGRATOR_ROLE = "yhrm_migrator";
    public static final String MIGRATOR_PASSWORD = "test-only-migrator";
    /** The release job's role: writes only the global (sentinel-tenant) rows it is granted. */
    public static final String PLATFORM_ROLE = "yhrm_platform";
    public static final String PLATFORM_PASSWORD = "test-only-platform";
    /** The outbox relay of the Phase-1 event bus (ADR-0004 rev. 2). */
    public static final String RELAY_ROLE = "yhrm_relay";
    public static final String RELAY_PASSWORD = "test-only-relay";

    private static final PostgreSQLContainer CONTAINER = start();

    private PostgresTestDatabase() {
    }

    public static PostgreSQLContainer container() {
        return CONTAINER;
    }

    public static String jdbcUrl() {
        return CONTAINER.getJdbcUrl();
    }

    /** Superuser access for fixtures and assertions (bypasses RLS). Never used by the application. */
    public static JdbcTemplate admin() {
        return new JdbcTemplate(new DriverManagerDataSource(CONTAINER.getJdbcUrl(), CONTAINER.getUsername(),
                CONTAINER.getPassword()));
    }

    /** Connection as {@code yhrm_platform}, the role of the real release job (RLS applies). */
    public static JdbcTemplate platform() {
        return new JdbcTemplate(new DriverManagerDataSource(CONTAINER.getJdbcUrl(), PLATFORM_ROLE, PLATFORM_PASSWORD));
    }

    @SuppressWarnings("resource")
    private static PostgreSQLContainer start() {
        Path ddlDir = Paths.get(System.getProperty("yhrm.ddl.dir", "../../../database/postgresql/ddl"));
        Path seed = Paths.get(System.getProperty("yhrm.seed.file", "src/main/resources/dev/seed-dev-tenant.sql"));
        PostgreSQLContainer pg = new PostgreSQLContainer("postgres:17.11")
                .withDatabaseName("yhrm")
                .withCommand("postgres", "-c", "fsync=off", "-c", "shared_preload_libraries=pg_stat_statements",
                        "-c", "wal_level=logical", "-c", "timezone=UTC", "-c", "max_connections=50")
                .withEnv("TZ", "UTC")
                .withCopyFileToContainer(MountableFile.forHostPath(ddlDir), "/yhrm-ddl/")
                .withCopyFileToContainer(MountableFile.forHostPath(seed), "/yhrm-seed/seed-dev-tenant.sql");
        // Opt-in for a remote Docker host reachable only through an SSH tunnel: publish 5432 on a fixed host port
        // (forward it locally and set TESTCONTAINERS_HOST_OVERRIDE=127.0.0.1). Ryuk is usually disabled then, so the
        // container is stopped by a shutdown hook. Without the property the random-port default is unchanged.
        String fixedPort = System.getProperty("yhrm.test.pg.hostPort");
        if (fixedPort != null && !fixedPort.isBlank()) {
            int hostPort = Integer.parseInt(fixedPort.trim());
            pg.withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                    new PortBinding(Ports.Binding.bindPort(hostPort), new ExposedPort(5432))));
            Runtime.getRuntime().addShutdownHook(new Thread(pg::stop, "pg-test-container-stop"));
        }
        pg.start();
        try {
            // The real pipeline (ADR-0031): bootstrap as admin, then the module schemas as yhrm_migrator.
            SchemaMigrator.Credentials admin = new SchemaMigrator.Credentials(pg.getJdbcUrl(), pg.getUsername(),
                    pg.getPassword());
            SchemaMigrator.Credentials migrator = new SchemaMigrator.Credentials(pg.getJdbcUrl(), MIGRATOR_ROLE,
                    MIGRATOR_PASSWORD);
            SchemaMigrator migrations = new SchemaMigrator(admin, migrator, false);
            migrations.migrate(l -> l.name().equals("bootstrap"));
            psql(pg, "-c", "ALTER ROLE " + MIGRATOR_ROLE + " PASSWORD '" + MIGRATOR_PASSWORD + "'");
            migrations.migrate(l -> !l.name().equals("bootstrap"));
            psql(pg, "-c", "ALTER ROLE " + APP_ROLE + " PASSWORD '" + APP_PASSWORD + "'");
            psql(pg, "-c", "ALTER ROLE " + HR_ROLE + " PASSWORD '" + HR_PASSWORD + "'");
            psql(pg, "-c", "ALTER ROLE " + ATT_ROLE + " PASSWORD '" + ATT_PASSWORD + "'");
            psql(pg, "-c", "ALTER ROLE " + PAY_ROLE + " PASSWORD '" + PAY_PASSWORD + "'");
            psql(pg, "-c", "ALTER ROLE " + REC_ROLE + " PASSWORD '" + REC_PASSWORD + "'");
            psql(pg, "-c", "ALTER ROLE " + SAAS_ROLE + " PASSWORD '" + SAAS_PASSWORD + "'");
            psql(pg, "-c", "ALTER ROLE " + PLATFORM_ROLE + " PASSWORD '" + PLATFORM_PASSWORD + "'");
            psql(pg, "-c", "ALTER ROLE " + RELAY_ROLE + " PASSWORD '" + RELAY_PASSWORD + "'");
            psql(pg, "-f", "/yhrm-seed/seed-dev-tenant.sql");
        } catch (IOException | InterruptedException e) {
            throw new IllegalStateException("Could not build the test database", e);
        }
        return pg;
    }

    private static void psql(PostgreSQLContainer pg, String... args) throws IOException, InterruptedException {
        psqlOn(pg, pg.getDatabaseName(), args);
    }

    /** Runs psql as the superuser inside the container, on database {@code db}. */
    public static void psqlOn(PostgreSQLContainer pg, String db, String... args) throws IOException, InterruptedException {
        String[] cmd = Stream.concat(Stream.of("psql", "-v", "ON_ERROR_STOP=1", "-q", "-U", pg.getUsername(), "-d",
                db), Stream.of(args)).toArray(String[]::new);
        ExecResult r = pg.execInContainer(cmd);
        if (r.getExitCode() != 0) {
            throw new IllegalStateException("psql " + String.join(" ", args) + " failed (" + r.getExitCode() + "):\n"
                    + r.getStderr() + "\n" + r.getStdout());
        }
    }
}
