package vn.yourhrm.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.ResourceLoader;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import vn.yourhrm.support.PostgresTestDatabase;

/**
 * US-TECH-028: the start-up schema check against the Flyway-built test database, read through the application's own
 * role (yhrm_app_core): up to date → starts; a build shipping a migration the database lacks → refused (fail) or
 * logged (warn); a database that predates the check function → behind.
 */
class SchemaVersionGuardIT {

    static PostgreSQLContainer pg;

    @BeforeAll
    static void start() {
        pg = PostgresTestDatabase.container();
    }

    static DataSource appRole(String db) {
        String url = pg.getJdbcUrl().replaceFirst("/" + pg.getDatabaseName() + "(\\?|$)", "/" + db + "$1");
        return new DriverManagerDataSource(url, PostgresTestDatabase.APP_ROLE, PostgresTestDatabase.APP_PASSWORD);
    }

    static ObjectProvider<DataSource> provider(DataSource ds) {
        DefaultListableBeanFactory f = new DefaultListableBeanFactory();
        f.registerSingleton("dataSource", ds);
        return f.getBeanProvider(DataSource.class);
    }

    static SchemaVersionGuard guard(DataSource ds, ResourceLoader loader, String mode) {
        return new SchemaVersionGuard(provider(ds), loader, mode);
    }

    /** The real classpath plus a later migration of {@code location} that no database has. */
    static ResourceLoader withFutureMigration(Path dir, String location) throws IOException {
        Path loc = Files.createDirectories(dir.resolve("db/migration/" + location));
        Files.writeString(loc.resolve("V209912312359__future_change.sql"), "SELECT 1;");
        URL root = dir.toUri().toURL();
        return new DefaultResourceLoader(new URLClassLoader(new URL[] {root}, SchemaVersionGuardIT.class.getClassLoader()));
    }

    @Test
    void theApplicationRoleReadsTheVersionsOfEveryLocation() throws Exception {
        List<SchemaVersionCheck.AppliedRow> rows = SchemaVersionGuard.applied(appRole(pg.getDatabaseName()));
        assertThat(rows).allMatch(SchemaVersionCheck.AppliedRow::readable);
        assertThat(rows).extracting(SchemaVersionCheck.AppliedRow::location).containsAll(
                SchemaMigrator.LOCATIONS.stream().map(SchemaMigrator.Location::name).toList());
        assertThat(rows).contains(new SchemaVersionCheck.AppliedRow("bootstrap", "202612221000", true));
    }

    @Test
    void anUpToDateDatabaseStartsInFailMode() {
        assertThatCode(() -> guard(appRole(pg.getDatabaseName()), new DefaultResourceLoader(), "fail")
                .afterPropertiesSet()).doesNotThrowAnyException();
    }

    @Test
    void aDatabaseBehindTheBuildIsRefusedInFailModeAndOnlyLoggedInWarnMode(@TempDir Path dir) throws Exception {
        ResourceLoader newerBuild = withFutureMigration(dir, "core");
        DataSource ds = appRole(pg.getDatabaseName());
        assertThatThrownBy(() -> guard(ds, newerBuild, "fail").afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("behind")
                .hasMessageContaining("core: 209912312359");
        assertThatCode(() -> guard(ds, newerBuild, "warn").afterPropertiesSet()).doesNotThrowAnyException();
        assertThatCode(() -> guard(ds, newerBuild, "off").afterPropertiesSet()).doesNotThrowAnyException();
    }

    @Test
    void aDatabaseWithoutTheCheckFunctionIsBehind() throws Exception {
        String db = "yhrm_before_check";
        var admin = PostgresTestDatabase.admin();
        admin.execute("drop database if exists " + db);
        admin.execute("create database " + db);
        PostgresTestDatabase.psqlOn(pg, db, "-f", "/yhrm-ddl/000_extensions_roles.sql");
        admin.execute("grant connect on database " + db + " to " + PostgresTestDatabase.APP_ROLE);

        assertThat(SchemaVersionGuard.applied(appRole(db))).isEmpty();
        assertThatThrownBy(() -> guard(appRole(db), new DefaultResourceLoader(), "fail").afterPropertiesSet())
                .hasMessageContaining("bootstrap: 1, 202612221000");
    }
}
