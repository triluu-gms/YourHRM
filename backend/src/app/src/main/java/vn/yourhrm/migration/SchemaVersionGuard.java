package vn.yourhrm.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.flywaydb.core.api.MigrationVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.support.ResourcePatternUtils;
import org.springframework.stereotype.Component;

/**
 * Start-up check of the database schema version (US-TECH-028): the application refuses to start on a database that
 * lacks migrations it ships, because its code expects them (a new column, a function, a grant). The deployment runs
 * the migration job ({@code SchemaMigrationMain}, {@code ./gradlew :app:dbMigrate}) before the new release starts.
 *
 * <p>{@code yhrm.schema-check.mode}: {@code fail} (default: refuse to start), {@code warn} (log and start: the dev
 * profile, where a developer database may lag), {@code off}. A database AHEAD of the build (the next release's
 * migrations already applied) is fine under expand/contract (DESIGN §12) and only logged. A database without
 * {@code sys.schema_migrations_applied()} predates the check, so it is behind by definition.
 *
 * <p>Reads through the application's own pool (yhrm_app_core); the function returns version numbers only.
 */
@Component
public class SchemaVersionGuard implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(SchemaVersionGuard.class);

    /** What the guard does with a database that is behind. */
    public enum Mode { FAIL, WARN, OFF }

    private final ObjectProvider<DataSource> dataSource;
    private final ResourceLoader resources;
    private final Mode mode;

    public SchemaVersionGuard(ObjectProvider<DataSource> dataSource, ResourceLoader resources,
            @Value("${yhrm.schema-check.mode:fail}") String mode) {
        this.dataSource = dataSource;
        this.resources = resources;
        this.mode = Mode.valueOf(mode.trim().toUpperCase(Locale.ROOT));
    }

    @Override
    public void afterPropertiesSet() {
        DataSource ds = dataSource.getIfAvailable();
        if (mode == Mode.OFF || ds == null) {
            log.info("Schema version check skipped ({})", ds == null ? "no data source" : "yhrm.schema-check.mode=off");
            return;
        }
        Map<String, Set<MigrationVersion>> shipped =
                SchemaVersionCheck.shipped(ResourcePatternUtils.getResourcePatternResolver(resources));
        SchemaVersionCheck.Result result;
        try {
            result = SchemaVersionCheck.compare(shipped, applied(ds));
        } catch (SQLException e) {
            handle("Schema version check could not read the database: " + e.getMessage(), e);
            return;
        }
        if (!result.unreadable().isEmpty()) {
            log.warn("Schema version check: the migration history of {} is not readable; those locations are not "
                    + "checked", result.unreadable());
        }
        if (!result.unknownToBuild().isEmpty()) {
            log.info("Schema version check: the database has migrations this build does not ship (a newer release): {}",
                    result.unknownToBuild());
        }
        if (result.behind()) {
            handle("The database schema is behind this application: migrations not applied -> "
                    + result.describePending() + ". Run the migration job (./gradlew :app:dbMigrate, "
                    + "vn.yourhrm.migration.SchemaMigrationMain) before starting this release.", null);
        } else {
            log.info("Schema version check: the database has every migration this build ships");
        }
    }

    /** Rows of {@code sys.schema_migrations_applied()}; empty when the function does not exist yet. */
    static List<SchemaVersionCheck.AppliedRow> applied(DataSource ds) throws SQLException {
        List<SchemaVersionCheck.AppliedRow> rows = new ArrayList<>();
        try (Connection con = ds.getConnection()) {
            try (PreparedStatement exists = con.prepareStatement(
                    "select to_regprocedure('sys.schema_migrations_applied()') is not null");
                 ResultSet rs = exists.executeQuery()) {
                rs.next();
                if (!rs.getBoolean(1)) {
                    return rows;
                }
            }
            try (PreparedStatement ps = con.prepareStatement(
                    "select location, version, readable from sys.schema_migrations_applied()");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new SchemaVersionCheck.AppliedRow(rs.getString(1), rs.getString(2), rs.getBoolean(3)));
                }
            }
        }
        return rows;
    }

    private void handle(String message, Exception cause) {
        if (mode == Mode.FAIL) {
            throw new IllegalStateException(message + " (yhrm.schema-check.mode=fail)", cause);
        }
        log.warn("{} (yhrm.schema-check.mode=warn: starting anyway)", message);
    }
}
