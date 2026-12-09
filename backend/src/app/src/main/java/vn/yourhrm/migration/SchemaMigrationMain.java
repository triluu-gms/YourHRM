package vn.yourhrm.migration;

import java.util.List;

/**
 * Command-line entry of the migration pipeline (ADR-0031): {@code ./gradlew :app:dbMigrate}, or the migration job of
 * a deployment. Settings come from system properties, then environment variables:
 * {@code yhrm.db.url} / {@code YHRM_DB_URL}, {@code yhrm.db.admin.user} / {@code YHRM_DB_ADMIN_USER},
 * {@code yhrm.db.admin.password} / {@code YHRM_DB_ADMIN_PASSWORD}, {@code yhrm.db.migrator.user} /
 * {@code YHRM_DB_MIGRATOR_USER}, {@code yhrm.db.migrator.password} / {@code YHRM_DB_MIGRATOR_PASSWORD},
 * {@code yhrm.migration.baselineExisting} / {@code YHRM_MIGRATION_BASELINE_EXISTING}. No defaults: the Gradle task
 * supplies the local development values.
 */
public final class SchemaMigrationMain {

    private SchemaMigrationMain() {
    }

    public static void main(String[] args) {
        String url = setting("yhrm.db.url", "YHRM_DB_URL");
        SchemaMigrator m = new SchemaMigrator(
                new SchemaMigrator.Credentials(url, setting("yhrm.db.admin.user", "YHRM_DB_ADMIN_USER"),
                        setting("yhrm.db.admin.password", "YHRM_DB_ADMIN_PASSWORD")),
                new SchemaMigrator.Credentials(url, setting("yhrm.db.migrator.user", "YHRM_DB_MIGRATOR_USER"),
                        setting("yhrm.db.migrator.password", "YHRM_DB_MIGRATOR_PASSWORD")),
                Boolean.parseBoolean(optional("yhrm.migration.baselineExisting", "YHRM_MIGRATION_BASELINE_EXISTING")));
        List<SchemaMigrator.Applied> applied = m.migrate();
        for (SchemaMigrator.Applied a : applied) {
            System.out.printf("%-13s %-14s executed %d%s%n", a.location(), a.version(), a.migrationsExecuted(),
                    a.baselinedAt() == null ? "" : ", baselined at " + a.baselinedAt());
        }
    }

    private static String setting(String property, String env) {
        String v = optional(property, env);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("Missing setting " + property + " (or environment " + env + ")");
        }
        return v;
    }

    private static String optional(String property, String env) {
        String v = System.getProperty(property);
        return v != null ? v : System.getenv(env);
    }
}
