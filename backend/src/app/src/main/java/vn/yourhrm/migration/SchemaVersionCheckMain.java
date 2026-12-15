package vn.yourhrm.migration;

import java.util.List;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * Command-line form of the start-up schema check (US-TECH-027/028): {@code ./gradlew :app:dbCheck}, the CI upgrade
 * test and a deployment's pre-rollout step. Connects as an application role ({@code yhrm.db.url} / {@code YHRM_DB_URL},
 * {@code yhrm.db.app.user} / {@code YHRM_DB_USER}, {@code yhrm.db.app.password} / {@code YHRM_DB_PASSWORD}), prints
 * what is pending and exits with 1 when the database is behind the migrations of this build.
 */
public final class SchemaVersionCheckMain {

    private SchemaVersionCheckMain() {
    }

    public static void main(String[] args) throws Exception {
        DriverManagerDataSource ds = new DriverManagerDataSource(setting("yhrm.db.url", "YHRM_DB_URL"),
                setting("yhrm.db.app.user", "YHRM_DB_USER"), setting("yhrm.db.app.password", "YHRM_DB_PASSWORD"));
        List<SchemaVersionCheck.AppliedRow> applied = SchemaVersionGuard.applied(ds);
        SchemaVersionCheck.Result r = SchemaVersionCheck.compare(
                SchemaVersionCheck.shipped(new PathMatchingResourcePatternResolver()), applied);
        if (!r.unreadable().isEmpty()) {
            System.out.println("not readable (not checked): " + r.unreadable());
        }
        if (!r.unknownToBuild().isEmpty()) {
            System.out.println("applied but not in this build: " + r.unknownToBuild());
        }
        if (r.behind()) {
            System.out.println("BEHIND: " + r.describePending());
            System.exit(1);
        }
        System.out.println("OK: the database has every migration of this build");
    }

    private static String setting(String property, String env) {
        String v = System.getProperty(property);
        if (v == null) {
            v = System.getenv(env);
        }
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("Missing setting " + property + " (or environment " + env + ")");
        }
        return v;
    }
}
