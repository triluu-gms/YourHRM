package vn.yourhrm.migration;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The DDL files 000..007 are the Flyway V1__baseline of every location (ADR-0031). An edit would change the checksum
 * Flyway recorded on every existing database and leave them without an upgrade path: changes go into
 * database/postgresql/migrations/ instead. The recorded checksums are database/postgresql/ddl/BASELINE.sha256.
 */
class FrozenBaselineTest {

    @Test
    void the_ddl_baseline_files_are_unchanged() throws IOException, NoSuchAlgorithmException {
        Path ddl = Paths.get(System.getProperty("yhrm.ddl.dir", "../../../database/postgresql/ddl"));
        Map<String, String> recorded = new TreeMap<>();
        for (String line : Files.readAllLines(ddl.resolve("BASELINE.sha256"))) {
            if (!line.isBlank() && !line.startsWith("#")) {
                String[] p = line.trim().split("\\s+");
                recorded.put(p[1], p[0]);
            }
        }
        Map<String, String> actual = new TreeMap<>();
        try (Stream<Path> files = Files.list(ddl)) {
            for (Path f : files.filter(f -> f.getFileName().toString().matches("\\d{3}_.*\\.sql")).toList()) {
                actual.put(f.getFileName().toString(),
                        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(f))));
            }
        }
        assertThat(actual)
                .as("database/postgresql/ddl is a frozen baseline: write a migration in database/postgresql/migrations/")
                .isEqualTo(recorded);
    }
}
