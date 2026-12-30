package vn.yourhrm.shared.common.masterdata;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The text format of release data files (master data, legal packs) kept in the repository under
 * {@code database/postgresql/release-data/} so that they can be reviewed line by line (X5 / Q7):
 * <ul>
 *   <li>UTF-8, comma separated, RFC 4180 quoting ({@code "a, b"}, {@code ""} for a quote);</li>
 *   <li>leading lines starting with {@code #} are comments; {@code # key: value} comments are file metadata
 *       (e.g. {@code status}, {@code source}, {@code title});</li>
 *   <li>the first other line is the header of column keys (lower case); empty lines are skipped.</li>
 * </ul>
 * Every data file carries a {@code status} column ({@code DRAFT} until the legal / business owner signed off,
 * then {@code APPROVED}) and a {@code source} column; loaders refuse DRAFT rows unless told otherwise.
 */
public record ReleaseCsv(Map<String, String> metadata, List<String> header, List<Map<String, String>> rows) {

    public ReleaseCsv {
        metadata = Map.copyOf(metadata);
        header = List.copyOf(header);
        rows = List.copyOf(rows);
    }

    public static ReleaseCsv read(Path file) {
        try {
            return parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static ReleaseCsv parse(String text) {
        Map<String, String> meta = new LinkedHashMap<>();
        List<String> header = null;
        List<Map<String, String>> rows = new ArrayList<>();
        String body = text.startsWith("﻿") ? text.substring(1) : text;
        List<List<String>> records = records(body, meta);
        for (List<String> rec : records) {
            if (header == null) {
                header = rec.stream().map(h -> h.strip().toLowerCase(Locale.ROOT)).toList();
                continue;
            }
            if (rec.size() != header.size()) {
                throw new IllegalArgumentException("Row " + (rows.size() + 1) + " has " + rec.size()
                        + " fields, the header " + header.size() + ": " + rec);
            }
            Map<String, String> row = new LinkedHashMap<>();
            for (int i = 0; i < header.size(); i++) {
                String v = rec.get(i).strip();
                row.put(header.get(i), v.isEmpty() ? null : v);
            }
            rows.add(row);
        }
        return new ReleaseCsv(meta, header == null ? List.of() : header, rows);
    }

    /** Renders rows with {@code header} (and the metadata as leading comments). */
    public static String write(Map<String, String> metadata, List<String> header, List<List<Object>> rows) {
        StringBuilder sb = new StringBuilder();
        metadata.forEach((k, v) -> sb.append("# ").append(k).append(": ").append(v).append('\n'));
        sb.append(String.join(",", header)).append('\n');
        for (List<Object> r : rows) {
            for (int i = 0; i < r.size(); i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(quote(r.get(i) == null ? "" : String.valueOf(r.get(i))));
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private static String quote(String s) {
        if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    private static List<List<String>> records(String body, Map<String, String> meta) {
        List<List<String>> out = new ArrayList<>();
        int i = 0;
        int n = body.length();
        boolean headerSeen = false;
        while (i < n) {
            int eol = body.indexOf('\n', i);
            String line = (eol < 0 ? body.substring(i) : body.substring(i, eol)).replace("\r", "");
            if (!headerSeen && line.startsWith("#")) {
                String c = line.substring(1).strip();
                int colon = c.indexOf(':');
                if (colon > 0) {
                    meta.put(c.substring(0, colon).strip().toLowerCase(Locale.ROOT), c.substring(colon + 1).strip());
                }
                i = eol < 0 ? n : eol + 1;
                continue;
            }
            if (line.isBlank()) {
                i = eol < 0 ? n : eol + 1;
                continue;
            }
            // one record, possibly spanning lines inside quotes
            List<String> fields = new ArrayList<>();
            StringBuilder f = new StringBuilder();
            boolean quoted = false;
            for (; i < n; i++) {
                char ch = body.charAt(i);
                if (quoted) {
                    if (ch == '"') {
                        if (i + 1 < n && body.charAt(i + 1) == '"') {
                            f.append('"');
                            i++;
                        } else {
                            quoted = false;
                        }
                    } else {
                        f.append(ch);
                    }
                } else if (ch == '"') {
                    quoted = true;
                } else if (ch == ',') {
                    fields.add(f.toString());
                    f.setLength(0);
                } else if (ch == '\n') {
                    i++;
                    break;
                } else if (ch != '\r') {
                    f.append(ch);
                }
            }
            if (quoted) {
                throw new IllegalArgumentException("Unterminated quote in record " + (out.size() + 1));
            }
            fields.add(f.toString());
            out.add(fields);
            headerSeen = true;
        }
        return out;
    }
}
