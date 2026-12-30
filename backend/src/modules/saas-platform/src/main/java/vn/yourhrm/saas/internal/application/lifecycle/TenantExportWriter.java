package vn.yourhrm.saas.internal.application.lifecycle;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.TenantExportExclusion;
import vn.yourhrm.saas.internal.domain.lifecycle.ArchiveCipher;
import vn.yourhrm.saas.internal.infra.lifecycle.LifecycleStore.ColumnInfo;

/**
 * Writes the full tenant export archive, format {@value #FORMAT} (NFR-SAAS-019: documented and stable; a later
 * version only adds files or keys):
 *
 * <pre>
 * README.txt                    how to read the archive (vi / en)
 * manifest.json                 format, tenant, time, per table: file, rows, sha256; documents; omitted columns
 * data-dictionary.json          per table: description, columns (type, nullable, pii class, description, exported)
 * data/&lt;schema&gt;.&lt;table&gt;.jsonl  one JSON object per row (JSON Lines, UTF-8), column names as in the database
 * documents/&lt;object key&gt;         the files the rows point to ({@code object_key} of the tenant's prefix)
 * </pre>
 *
 * Columns holding ciphertext or blind indexes ({@code bytea}) and columns classified {@code pii:P3} are not readable
 * by the platform: the owning module supplies their clear values through a {@code TenantExportContributor} (listed in
 * the manifest as {@code decryptedColumns}); the others are not written and are listed as {@code omittedColumns}
 * (D-dev2-02: the export is complete only when none is omitted). Columns excluded by design (SAAS-P2C-01/02: every
 * {@code *_bidx}, secrets, staging data) are never written, whatever their type, and are listed apart as
 * {@code excludedColumns} with their reason; they do not make the export incomplete.
 */
final class TenantExportWriter implements AutoCloseable {

    static final String FORMAT = "yhrm-tenant-export/1";
    private static final Pattern PII = Pattern.compile("^pii:(P[0-3])\\b\\s*(.*)$", Pattern.DOTALL);

    record TableEntry(String table, String file, long rows, String sha256, List<String> omittedColumns,
            List<String> decryptedColumns, Map<String, TenantExportExclusion> excludedColumns) {
    }

    /** A column left out by design, {@code schema.table.column}. */
    record Excluded(String column, TenantExportExclusion reason) {
    }

    private final ZipOutputStream zip;
    private final JsonMapper json;
    private final UUID tenantId;
    private final List<TableEntry> tables = new ArrayList<>();
    private final List<Map<String, Object>> dictionary = new ArrayList<>();
    private final Set<String> documentKeys = new LinkedHashSet<>();
    private final List<String> missingDocuments = new ArrayList<>();
    private int documents;
    private long totalRows;

    TenantExportWriter(OutputStream out, JsonMapper json, UUID tenantId) {
        this.zip = new ZipOutputStream(out, StandardCharsets.UTF_8);
        this.json = json;
        this.tenantId = tenantId;
    }

    /** One table: its dictionary entry, then its rows from {@code rows} (which calls the sink once per row). */
    void table(String table, String description, List<ColumnInfo> columns, RowSource rows) throws IOException {
        table(table, description, columns, Set.of(), rows);
    }

    /** As above; {@code decrypted} are the columns a module contributor supplies in clear (merged into the rows). */
    void table(String table, String description, List<ColumnInfo> columns, Set<String> decrypted, RowSource rows)
            throws IOException {
        table(table, description, columns, decrypted, Map.of(), rows);
    }

    /**
     * As above; {@code excluded} are the columns left out by design (the rows must not carry them: the store asks
     * {@code saas.export_tenant_rows} to leave them out, and a contributor never supplies them).
     */
    void table(String table, String description, List<ColumnInfo> columns, Set<String> decrypted,
            Map<String, TenantExportExclusion> excluded, RowSource rows) throws IOException {
        Map<String, TenantExportExclusion> out = new LinkedHashMap<>();
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("table", table);
        entry.put("description", description);
        List<Map<String, Object>> cols = new ArrayList<>();
        List<String> omitted = new ArrayList<>();
        List<String> clear = new ArrayList<>();
        for (ColumnInfo c : columns) {
            Map<String, Object> col = new LinkedHashMap<>();
            col.put("name", c.name());
            col.put("type", c.type());
            col.put("nullable", c.nullable());
            String piiClass = null;
            String text = c.description();
            if (text != null) {
                Matcher m = PII.matcher(text.strip());
                if (m.matches()) {
                    piiClass = m.group(1);
                    text = m.group(2).isBlank() ? null : m.group(2).strip();
                }
            }
            col.put("piiClass", piiClass);
            col.put("description", text);
            TenantExportExclusion reason = excluded.get(c.name());
            boolean byModule = reason == null && !c.exported() && decrypted.contains(c.name());
            col.put("exported", reason == null && (c.exported() || byModule));
            if (reason != null) {
                col.put("excluded", reason.name());
                out.put(c.name(), reason);
            } else if (byModule) {
                col.put("decrypted", true);
                clear.add(c.name());
            } else if (!c.exported()) {
                omitted.add(c.name());
            }
            cols.add(col);
        }
        entry.put("columns", cols);
        dictionary.add(entry);

        String file = "data/" + table + ".jsonl";
        zip.putNextEntry(new ZipEntry(file));
        MessageDigest sha = sha256();
        OutputStream body = new DigestOutputStream(new NonClosing(zip), sha);
        long[] n = {0};
        rows.read(line -> {
            try {
                body.write(line.getBytes(StandardCharsets.UTF_8));
                body.write('\n');
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            n[0]++;
            collectDocument(line);
        });
        zip.closeEntry();
        totalRows += n[0];
        tables.add(new TableEntry(table, file, n[0], HexFormat.of().formatHex(sha.digest()), omitted, clear, out));
    }

    /** Adds the documents the rows pointed to; {@code fetch} returns null for a missing object. */
    void documents(Function<String, byte[]> fetch) throws IOException {
        for (String key : documentKeys) {
            byte[] content;
            try {
                content = fetch.apply(key);
            } catch (RuntimeException e) {
                content = null;
            }
            if (content == null) {
                missingDocuments.add(key);
                continue;
            }
            zip.putNextEntry(new ZipEntry("documents/" + key.substring(tenantId.toString().length() + 1)));
            zip.write(content);
            zip.closeEntry();
            documents++;
        }
    }

    /** Writes the manifest, the dictionary and the README and finishes the ZIP. */
    void finish(UUID exportId, String tenantSlug, Instant generatedAt) throws IOException {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("format", FORMAT);
        manifest.put("tenantId", tenantId.toString());
        manifest.put("tenantSlug", tenantSlug);
        manifest.put("exportId", exportId.toString());
        manifest.put("generatedAt", generatedAt.toString());
        manifest.put("encoding", "UTF-8, JSON Lines; timestamps ISO-8601 (UTC), dates ISO-8601, money as decimal text");
        List<Map<String, Object>> t = new ArrayList<>();
        for (TableEntry e : tables) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("table", e.table());
            m.put("file", e.file());
            m.put("rows", e.rows());
            m.put("sha256", e.sha256());
            if (!e.omittedColumns().isEmpty()) {
                m.put("omittedColumns", e.omittedColumns());
            }
            if (!e.decryptedColumns().isEmpty()) {
                m.put("decryptedColumns", e.decryptedColumns());
            }
            if (!e.excludedColumns().isEmpty()) {
                List<Map<String, String>> x = new ArrayList<>();
                e.excludedColumns().forEach((c, r) -> x.add(Map.of("column", c, "reason", r.name())));
                m.put("excludedColumns", x);
            }
            t.add(m);
        }
        long omittedCount = tables.stream().mapToLong(e -> e.omittedColumns().size()).sum();
        long excludedCount = tables.stream().mapToLong(e -> e.excludedColumns().size()).sum();
        manifest.put("tables", t);
        manifest.put("totalRows", totalRows);
        manifest.put("documents", Map.of("count", documents, "missing", missingDocuments));
        manifest.put("omittedColumnsCount", omittedCount);
        manifest.put("complete", omittedCount == 0);
        manifest.put("excludedColumnsCount", excludedCount);
        manifest.put("excludedColumnsNote", "Columns left out by design, never written: BLIND_INDEX (every *_bidx, a "
                + "platform-keyed hash; the clear value is exported), SUBJECT_SECRET (a secret of the person, e.g. the "
                + "payslip password), SECURITY_SECRET (credential hashes, signing / wrapped keys, provider secrets), "
                + "TRANSIENT_STAGING (temporary import data). They do not make the export incomplete.");
        manifest.put("omittedColumnsNote", "Encrypted (bytea) and pii:P3 columns are written in clear when their module "
                + "supplies them (decryptedColumns); the others are omitted (omittedColumns), their masked forms "
                + "(e.g. *_last4) are exported.");
        put("manifest.json", json.writerWithDefaultPrettyPrinter().writeValueAsBytes(manifest));
        put("data-dictionary.json", json.writerWithDefaultPrettyPrinter()
                .writeValueAsBytes(Map.of("format", FORMAT, "tables", dictionary)));
        put("README.txt", readme().getBytes(StandardCharsets.UTF_8));
        zip.finish();
    }

    /** {@code schema.table.column} of every column left out of the archive (no contributor supplies it). */
    List<String> omittedColumns() {
        return tables.stream().flatMap(e -> e.omittedColumns().stream().map(c -> e.table() + "." + c)).toList();
    }

    /** {@code schema.table.column} of every column a module contributor wrote in clear. */
    List<String> decryptedColumns() {
        return tables.stream().flatMap(e -> e.decryptedColumns().stream().map(c -> e.table() + "." + c)).toList();
    }

    /** Every column left out by design, {@code schema.table.column} with its reason. */
    List<Excluded> excludedColumns() {
        return tables.stream().flatMap(e -> e.excludedColumns().entrySet().stream()
                .map(x -> new Excluded(e.table() + "." + x.getKey(), x.getValue()))).toList();
    }

    int tableCount() {
        return tables.size();
    }

    long totalRows() {
        return totalRows;
    }

    int documentCount() {
        return documents;
    }

    @Override
    public void close() throws IOException {
        zip.close();
    }

    private void put(String name, byte[] content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content);
        zip.closeEntry();
    }

    private void collectDocument(String line) {
        if (!line.contains("\"object_key\"")) {
            return;
        }
        JsonNode node = json.readTree(line);
        String key = node.path("object_key").asString(null);
        if (key != null && key.startsWith(tenantId + "/") && !key.contains("..")) {
            documentKeys.add(key);
        }
    }

    private static String readme() {
        return """
                YourHRM - Bản xuất toàn bộ dữ liệu tenant / Full tenant data export
                Định dạng / Format: %s

                [vi]
                - manifest.json: danh sách bảng, số dòng, SHA-256 của từng tệp, tài liệu kèm theo.
                - data-dictionary.json: từ điển dữ liệu (kiểu, phân loại dữ liệu cá nhân, mô tả từng cột).
                - data/<schema>.<bảng>.jsonl: mỗi dòng là một bản ghi JSON (UTF-8).
                - documents/: tệp đính kèm (hợp đồng, phiếu lương, tài liệu) theo khóa lưu trữ.
                Các cột được mã hóa (CCCD, MST, tài khoản ngân hàng) được module chủ dữ liệu giải mã (decryptedColumns).
                Cột "không xuất theo thiết kế" (excludedColumns): blind index *_bidx, bí mật của người lao động (mật khẩu
                phiếu lương), bí mật bảo mật (băm token, khóa ký), dữ liệu import tạm.

                [en]
                - manifest.json: tables, row counts, SHA-256 of each file, documents.
                - data-dictionary.json: data dictionary (type, personal-data class, description of every column).
                - data/<schema>.<table>.jsonl: one JSON record per line (UTF-8).
                - documents/: attached files (contracts, payslips, documents) by storage key.
                Encrypted columns (ID / tax / bank numbers) are decrypted by their module (decryptedColumns).
                Columns excluded by design (excludedColumns): *_bidx blind indexes, subject secrets (payslip password),
                security secrets (token hashes, signing keys), temporary import data.

                Giải mã / Decrypt:
                %s -pass pass:<passphrase>
                """.formatted(FORMAT, ArchiveCipher.COMMAND);
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Streams the rows of one table to a line sink. */
    @FunctionalInterface
    interface RowSource {

        void read(java.util.function.Consumer<String> line) throws IOException;
    }

    /** The ZIP entry stream must not be closed by the digest stream. */
    private static final class NonClosing extends OutputStream {

        private final OutputStream out;

        NonClosing(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        @Override
        public void close() {
            // the entry is closed by the writer
        }
    }
}
