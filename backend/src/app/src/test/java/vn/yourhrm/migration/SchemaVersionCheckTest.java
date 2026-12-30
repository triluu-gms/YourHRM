package vn.yourhrm.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import vn.yourhrm.migration.SchemaVersionCheck.AppliedRow;

/** US-TECH-028: what the start-up check calls behind, ahead and unreadable (no database). */
class SchemaVersionCheckTest {

    static Map<String, Set<MigrationVersion>> shipped(Object... locAndVersions) {
        Map<String, Set<MigrationVersion>> m = new LinkedHashMap<>();
        for (int i = 0; i < locAndVersions.length; i += 2) {
            Set<MigrationVersion> s = new TreeSet<>();
            for (String v : (String[]) locAndVersions[i + 1]) {
                s.add(MigrationVersion.fromVersion(v));
            }
            m.put((String) locAndVersions[i], s);
        }
        return m;
    }

    static AppliedRow row(String loc, String version) {
        return new AppliedRow(loc, version, true);
    }

    @Test
    void aDatabaseWithEveryShippedMigrationIsNotBehind() {
        var r = SchemaVersionCheck.compare(
                shipped("core", new String[] {"1", "202612191200"}, "hr", new String[] {"1"}),
                List.of(row("core", "0"), row("core", "1"), row("core", "202612191200"), row("hr", "1")));
        assertThat(r.behind()).isFalse();
        assertThat(r.unknownToBuild()).as("Flyway's version-0 marker is not a migration").isEmpty();
    }

    @Test
    void aMissingMigrationOrAMissingLocationMakesTheDatabaseBehind() {
        var r = SchemaVersionCheck.compare(
                shipped("core", new String[] {"1", "202612191200", "202612221000"}, "rec", new String[] {"1"}),
                List.of(row("core", "1"), row("core", "202612191200")));
        assertThat(r.behind()).isTrue();
        assertThat(r.pending()).containsOnlyKeys("core", "rec");
        assertThat(r.pending().get("core")).containsExactly("202612221000");
        assertThat(r.pending().get("rec")).containsExactly("1");
        assertThat(r.describePending()).isEqualTo("core: 202612221000; rec: 1");
    }

    @Test
    void aDatabaseWithoutTheFunctionReportsNothingAndIsBehindEverywhere() {
        var r = SchemaVersionCheck.compare(shipped("bootstrap", new String[] {"1", "202612221000"}), List.of());
        assertThat(r.pending().get("bootstrap")).containsExactly("1", "202612221000");
    }

    @Test
    void migrationsOfANewerReleaseAreReportedButAreNotBehind() {
        var r = SchemaVersionCheck.compare(shipped("pay", new String[] {"1"}),
                List.of(row("pay", "1"), row("pay", "209901010000")));
        assertThat(r.behind()).isFalse();
        assertThat(r.unknownToBuild()).containsEntry("pay", List.of("209901010000"));
    }

    @Test
    void anUnreadableHistoryIsNotChecked() {
        var r = SchemaVersionCheck.compare(shipped("publications", new String[] {"1"}, "att", new String[] {"1"}),
                List.of(new AppliedRow("publications", null, false), row("att", "1")));
        assertThat(r.behind()).isFalse();
        assertThat(r.unreadable()).containsExactly("publications");
    }

    @Test
    void versionsAreReadFromFlywayFileNames() {
        assertThat(SchemaVersionCheck.versionOf("V1__baseline.sql")).isEqualTo(MigrationVersion.fromVersion("1"));
        assertThat(SchemaVersionCheck.versionOf("V202612071800__saas_row_audit.sql"))
                .isEqualTo(MigrationVersion.fromVersion("202612071800"));
        assertThat(SchemaVersionCheck.versionOf("V2_1__x.sql")).isEqualTo(MigrationVersion.fromVersion("2.1"));
        assertThat(SchemaVersionCheck.versionOf("R__view.sql")).isNull();
        assertThat(SchemaVersionCheck.versionOf("V3__x.sql.conf")).isNull();
    }

    @Test
    void theBuildShipsTheBaselineOfEveryLocationAndTheCheckFunction() {
        Map<String, Set<MigrationVersion>> s = SchemaVersionCheck.shipped(new PathMatchingResourcePatternResolver());
        assertThat(s).containsOnlyKeys(SchemaMigrator.LOCATIONS.stream().map(SchemaMigrator.Location::name).toList());
        assertThat(s.values()).allSatisfy(v -> assertThat(v).contains(MigrationVersion.fromVersion("1")));
        assertThat(s.get("bootstrap")).contains(MigrationVersion.fromVersion("202612221000"));
    }
}
