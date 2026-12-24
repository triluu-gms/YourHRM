package vn.yourhrm.migration;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.output.MigrateResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Applies the schema migrations (ADR-0031, database/postgresql/migrations/README.md): one Flyway location and one
 * history table per schema, in the order {@link #LOCATIONS}. The {@code V1__baseline} of each location is the frozen
 * DDL file of database/postgresql/ddl, packaged by the build.
 *
 * <p>Platform locations (roles, extensions, {@code sys}, publications) run on the admin connection. Module schemas run
 * as {@code yhrm_migrator} with {@code SET ROLE yhrm_owner}, so every object is owned by {@code yhrm_owner}.
 *
 * <p>A location whose history table is missing although its objects exist (a database loaded from ddl/ by psql) is
 * refused, unless {@code baselineExisting} is set: then it is baselined at version 1 and only the newer migrations run.
 */
public final class SchemaMigrator {

    private static final Logger log = LoggerFactory.getLogger(SchemaMigrator.class);

    /** JDBC connection settings. */
    public record Credentials(String url, String user, String password) {
        @Override
        public String toString() {
            return user + "@" + url;
        }
    }

    /** Which connection a location runs on. */
    public enum Runner { ADMIN, MIGRATOR }

    /**
     * One Flyway location.
     *
     * @param name            folder under {@code db/migration/}
     * @param historySchema   schema of the history table (the module schema itself for module locations)
     * @param historyTable    history table name
     * @param runner          connection used
     * @param presentSql      a boolean query: are the baseline objects of this location already in the database?
     */
    public record Location(String name, String historySchema, String historyTable, Runner runner, String presentSql) {
        String history() {
            return historySchema + "." + historyTable;
        }
    }

    /** All locations, in the order they must run (DESIGN §12: sys → saas → core/audit → hr → att → pay → rec). */
    public static final List<Location> LOCATIONS = List.of(
            new Location("bootstrap", "public", "flyway_history_bootstrap", Runner.ADMIN,
                    "select to_regprocedure('sys.uuid_v7()') is not null"),
            module("saas", "saas.tenant"),
            module("core", "core.legal_entity"),
            module("hr", "hr.person"),
            module("att", "att.attendance_period"),
            module("pay", "pay.pay_group"),
            module("rec", "rec.candidate"),
            new Location("publications", "public", "flyway_history_publications", Runner.ADMIN,
                    "select exists (select 1 from pg_publication where pubname = 'pub_rpt_core')"));

    private static Location module(String schema, String markerTable) {
        return new Location(schema, schema, "flyway_schema_history", Runner.MIGRATOR,
                "select to_regclass('" + markerTable + "') is not null");
    }

    /** What one location did. */
    public record Applied(String location, String baselinedAt, int migrationsExecuted, String version) {
    }

    private final Credentials admin;
    private final Credentials migrator;
    private final boolean baselineExisting;

    public SchemaMigrator(Credentials admin, Credentials migrator, boolean baselineExisting) {
        this.admin = admin;
        this.migrator = migrator;
        this.baselineExisting = baselineExisting;
    }

    /** Migrates every location. */
    public List<Applied> migrate() {
        return migrate(l -> true);
    }

    /** Migrates the selected locations, in {@link #LOCATIONS} order. */
    public List<Applied> migrate(Predicate<Location> which) {
        List<Applied> out = new ArrayList<>();
        for (Location loc : LOCATIONS) {
            if (which.test(loc)) {
                out.add(migrate(loc));
            }
        }
        return out;
    }

    private Applied migrate(Location loc) {
        Credentials c = loc.runner() == Runner.ADMIN ? admin : migrator;
        boolean hasHistory = queryBoolean(c, "select to_regclass('" + loc.history() + "') is not null");
        boolean baselineNow = false;
        FluentConfiguration cfg = Flyway.configure()
                .dataSource(c.url(), c.user(), c.password())
                .locations("classpath:db/migration/" + loc.name())
                .schemas(loc.historySchema())
                .defaultSchema(loc.historySchema())
                .table(loc.historyTable())
                .createSchemas(false)          // schemas are created by the bootstrap, owned by yhrm_owner
                .cleanDisabled(true)
                .outOfOrder(false)
                .validateMigrationNaming(true)
                .failOnMissingLocations(false);
        if (loc.runner() == Runner.MIGRATOR) {
            cfg.initSql("SET ROLE yhrm_owner").callbacks(new OwnerRole());
        }
        if (!hasHistory) {
            if (queryBoolean(c, loc.presentSql())) {
                if (!baselineExisting) {
                    throw new IllegalStateException("Location '" + loc.name() + "': the baseline objects exist but "
                            + loc.history() + " does not. The database was loaded from ddl/ without Flyway. "
                            + "If it was loaded from the frozen baseline, run again with baselineExisting "
                            + "(./gradlew :app:dbMigrate -PbaselineExisting); otherwise recreate it.");
                }
                // Explicit baseline(): baselineOnMigrate would run V1 again where Flyway sees the schema as empty
                // (public holding only extension objects).
                baselineNow = true;
                cfg.baselineVersion("1").baselineDescription("existing database loaded from the ddl baseline");
            } else {
                // Empty location on a schema that may already hold other objects (public: extensions):
                // a version-0 marker lets V1__baseline run.
                cfg.baselineOnMigrate(true).baselineVersion("0").baselineDescription("<< empty >>");
            }
        }
        Flyway flyway = cfg.load();
        if (baselineNow) {
            flyway.baseline();
        }
        MigrateResult r = flyway.migrate();
        MigrationInfo current = flyway.info().current();
        String version = current == null || current.getVersion() == null ? "-" : current.getVersion().getVersion();
        if (loc.runner() == Runner.MIGRATOR) {
            revokeHistoryGrants(c, loc);
        } else {
            grantHistoryToOwner(c, loc);
        }
        String baselinedAt = baselineNow ? "1" : null;
        log.info("schema migration {}: {} migration(s) executed, now at {}{}", loc.name(), r.migrationsExecuted,
                version, baselinedAt == null ? "" : " (baselined at " + baselinedAt + ")");
        return new Applied(loc.name(), baselinedAt, r.migrationsExecuted, version);
    }

    /**
     * A schema's default privileges (e.g. saas → yhrm_platform) also apply to the history table Flyway creates there;
     * only yhrm_owner may touch it.
     */
    private static void revokeHistoryGrants(Credentials c, Location loc) {
        String sql = """
                DO $$
                DECLARE r record;
                BEGIN
                  FOR r IN SELECT DISTINCT a.grantee FROM pg_class t, aclexplode(t.relacl) a
                            WHERE t.oid = '%1$s'::regclass AND a.grantee <> t.relowner LOOP
                    EXECUTE format('REVOKE ALL ON TABLE %1$s FROM %%s',
                                   CASE WHEN r.grantee = 0 THEN 'PUBLIC' ELSE quote_ident(r.grantee::regrole::text) END);
                  END LOOP;
                END $$""".formatted(loc.history());
        try (Connection con = DriverManager.getConnection(c.url(), c.user(), c.password());
             Statement st = con.createStatement()) {
            st.execute("SET ROLE yhrm_owner");
            st.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not revoke the grants on " + loc.history(), e);
        }
    }

    /**
     * The history table of an admin location (bootstrap, publications) is owned by the admin user; yhrm_owner may read
     * it, so that {@code sys.schema_migrations_applied()} (SECURITY DEFINER as yhrm_owner) can report its versions to
     * the application's start-up check ({@link SchemaVersionGuard}).
     */
    private static void grantHistoryToOwner(Credentials c, Location loc) {
        try (Connection con = DriverManager.getConnection(c.url(), c.user(), c.password());
             Statement st = con.createStatement()) {
            st.execute("GRANT SELECT ON TABLE " + loc.history() + " TO yhrm_owner");
        } catch (SQLException e) {
            throw new IllegalStateException("Could not grant yhrm_owner SELECT on " + loc.history(), e);
        }
    }

    private static boolean queryBoolean(Credentials c, String sql) {
        try (Connection con = DriverManager.getConnection(c.url(), c.user(), c.password());
             Statement st = con.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getBoolean(1);
        } catch (SQLException e) {
            throw new IllegalStateException("Query failed as " + c + ": " + sql, e);
        }
    }

    /**
     * The baseline files end with {@code RESET ROLE}; every migration of a module location must still run as
     * {@code yhrm_owner}, so the role is set again before each one.
     */
    private static final class OwnerRole implements Callback {
        @Override
        public boolean supports(Event event, Context context) {
            return event == Event.BEFORE_EACH_MIGRATE;
        }

        @Override
        public boolean canHandleInTransaction(Event event, Context context) {
            return true;
        }

        @Override
        public void handle(Event event, Context context) {
            try (Statement st = context.getConnection().createStatement()) {
                st.execute("SET ROLE yhrm_owner");
            } catch (SQLException e) {
                throw new IllegalStateException("SET ROLE yhrm_owner failed", e);
            }
        }

        @Override
        public String getCallbackName() {
            return "yhrm-owner-role";
        }
    }
}
