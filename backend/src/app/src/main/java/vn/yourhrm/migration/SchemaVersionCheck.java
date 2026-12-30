package vn.yourhrm.migration;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.flywaydb.core.api.MigrationVersion;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.ResourcePatternResolver;

/**
 * Compares the schema migrations an application build ships with those applied to its database (US-TECH-028, ADR-0031
 * §5): the build packages every Flyway location under {@code db/migration/<location>/} (the frozen baseline as
 * {@code V1__baseline.sql} plus database/postgresql/migrations), and the database reports what it has through
 * {@code sys.schema_migrations_applied()} (bootstrap migration {@code V202612221000}). Pure logic; the start-up
 * behaviour is {@link SchemaVersionGuard}.
 */
public final class SchemaVersionCheck {

    /** {@code V<version>__<description>.sql}; Flyway reads {@code _} inside the version as {@code .}. */
    private static final Pattern VERSIONED = Pattern.compile("^V([0-9][0-9_.]*)__.+\\.sql$");

    private SchemaVersionCheck() {
    }

    /** One applied migration as reported by the database; {@code readable = false} marks a history it cannot read. */
    public record AppliedRow(String location, String version, boolean readable) {
    }

    /**
     * Outcome of the comparison.
     *
     * @param pending         per location, migrations shipped with the application but not applied (sorted)
     * @param unreadable      locations whose history the database could not read (not checked)
     * @param unknownToBuild  per location, applied versions this build does not ship (a newer release's migrations:
     *                        allowed, expand/contract keeps an older application working on a newer schema)
     */
    public record Result(Map<String, List<String>> pending, List<String> unreadable,
            Map<String, List<String>> unknownToBuild) {

        public boolean behind() {
            return !pending.isEmpty();
        }

        /** A one-line summary for the log, e.g. {@code core: 202612191200, 202612221000; hr: 1 (baseline)}. */
        public String describePending() {
            List<String> parts = new ArrayList<>();
            pending.forEach((loc, versions) -> parts.add(loc + ": " + String.join(", ", versions)));
            return String.join("; ", parts);
        }
    }

    /** The versions shipped on the classpath, per location of {@link SchemaMigrator#LOCATIONS}. */
    public static Map<String, Set<MigrationVersion>> shipped(ResourcePatternResolver resolver) {
        Map<String, Set<MigrationVersion>> out = new LinkedHashMap<>();
        for (SchemaMigrator.Location loc : SchemaMigrator.LOCATIONS) {
            Set<MigrationVersion> versions = new TreeSet<>();
            try {
                for (Resource r : resolver.getResources("classpath*:db/migration/" + loc.name() + "/V*__*.sql")) {
                    MigrationVersion v = versionOf(r.getFilename());
                    if (v != null) {
                        versions.add(v);
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot list the migrations of location " + loc.name(), e);
            }
            out.put(loc.name(), versions);
        }
        return out;
    }

    /** The version of a versioned migration file name, or null for anything else. */
    static MigrationVersion versionOf(String fileName) {
        if (fileName == null) {
            return null;
        }
        Matcher m = VERSIONED.matcher(fileName);
        return m.matches() ? MigrationVersion.fromVersion(m.group(1).replace('_', '.')) : null;
    }

    /**
     * Compares shipped with applied. A location missing from {@code applied} has nothing applied. Flyway's own
     * markers (version 0 of an empty location) are never reported as unknown.
     */
    public static Result compare(Map<String, Set<MigrationVersion>> shipped, Collection<AppliedRow> applied) {
        Map<String, Set<MigrationVersion>> done = new LinkedHashMap<>();
        Set<String> unreadable = new TreeSet<>();
        for (AppliedRow row : applied) {
            if (!row.readable()) {
                unreadable.add(row.location());
            } else if (row.version() != null) {
                done.computeIfAbsent(row.location(), k -> new TreeSet<>()).add(MigrationVersion.fromVersion(row.version()));
            }
        }
        Map<String, List<String>> pending = new LinkedHashMap<>();
        Map<String, List<String>> unknown = new LinkedHashMap<>();
        shipped.forEach((loc, versions) -> {
            if (unreadable.contains(loc)) {
                return;
            }
            Set<MigrationVersion> have = done.getOrDefault(loc, Set.of());
            List<String> missing = versions.stream().filter(v -> !have.contains(v)).map(MigrationVersion::getVersion)
                    .toList();
            if (!missing.isEmpty()) {
                pending.put(loc, missing);
            }
            List<String> extra = have.stream()
                    .filter(v -> !versions.contains(v) && !MigrationVersion.fromVersion("0").equals(v))
                    .map(MigrationVersion::getVersion).toList();
            if (!extra.isEmpty()) {
                unknown.put(loc, extra);
            }
        });
        return new Result(pending, List.copyOf(unreadable), unknown);
    }
}
