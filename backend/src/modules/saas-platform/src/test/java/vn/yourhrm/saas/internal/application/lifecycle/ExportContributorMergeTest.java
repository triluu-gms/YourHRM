package vn.yourhrm.saas.internal.application.lifecycle;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.ColumnInfo;

/** D-dev2-02: module contributors put the clear P3 values into the export; the manifest says what is still omitted. */
class ExportContributorMergeTest {

    final JsonMapper json = JsonMapper.builder().build();
    final UUID a = UUID.fromString("018f0000-0000-7000-8000-00000000000a");
    final UUID b = UUID.fromString("018f0000-0000-7000-8000-00000000000b");

    @Test
    void onlyDeclaredColumnsAreMergedUnderTheirOwnNames() {
        List<String> lines = List.of("{\"id\":\"" + a + "\",\"full_name\":\"Ánh\"}", "{\"id\":\"" + b + "\"}");
        Map<UUID, Map<String, Object>> values = new HashMap<>();
        ExportRowMerger.add(values, Map.of(a, Map.of("national_id_enc", "001203004567", "full_name", "HACK")));
        List<String> out = ExportRowMerger.merge(json, lines, List.of(a, b), values, Set.of("national_id_enc"));
        JsonNode first = json.readTree(out.get(0));
        assertThat(first.path("national_id_enc").asString()).isEqualTo("001203004567");
        assertThat(first.path("full_name").asString()).as("not declared: untouched").isEqualTo("Ánh");
        assertThat(out.get(1)).isEqualTo(lines.get(1));
    }

    @Test
    void theManifestListsDecryptedAndOmittedColumnsAndCompleteness() throws Exception {
        ByteArrayOutputStream zip = new ByteArrayOutputStream();
        UUID tenant = UUID.randomUUID();
        List<ColumnInfo> cols = List.of(new ColumnInfo("id", "uuid", false, "pii:P0", true),
                new ColumnInfo("national_id_enc", "bytea", true, "pii:P3 CCCD", false),
                new ColumnInfo("tax_code_enc", "bytea", true, "pii:P3 MST", false));
        try (TenantExportWriter w = new TenantExportWriter(zip, json, tenant)) {
            w.table("hr.person", "people", cols, Set.of("national_id_enc"),
                    sink -> sink.accept("{\"id\":\"" + a + "\",\"national_id_enc\":\"001203004567\"}"));
            w.finish(UUID.randomUUID(), "acme", java.time.Instant.now());
        }
        Map<String, byte[]> files = new HashMap<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip.toByteArray()))) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                files.put(e.getName(), in.readAllBytes());
            }
        }
        JsonNode manifest = json.readTree(files.get("manifest.json"));
        JsonNode person = manifest.path("tables").get(0);
        assertThat(person.path("decryptedColumns").toString()).contains("national_id_enc");
        assertThat(person.path("omittedColumns").toString()).contains("tax_code_enc").doesNotContain("national_id");
        assertThat(manifest.path("complete").asBoolean()).isFalse();
        assertThat(manifest.path("omittedColumnsCount").asLong()).isEqualTo(1);
        JsonNode dict = json.readTree(files.get("data-dictionary.json")).path("tables").get(0).path("columns");
        assertThat(dict.get(1).path("exported").asBoolean()).isTrue();
        assertThat(dict.get(1).path("decrypted").asBoolean()).isTrue();
        assertThat(dict.get(2).path("exported").asBoolean()).isFalse();
    }
}
