package vn.yourhrm.core.internal.application;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import vn.yourhrm.core.internal.application.MasterDataReleaseLoader.AdminUnit;
import vn.yourhrm.shared.common.masterdata.ReleaseCsv;

/**
 * Reader of the <b>official</b> commune / ward list after 1 July 2025 (BR-CORE-080, review 2026-12-07 X5, Q-04):
 * the 3,321 commune-level units of Quyết định 19/2025/QĐ-TTg Phụ lục II as exported by the GSO portal
 * (danhmuchanhchinh.gso.gov.vn, "Xuất Excel" of the commune level) or the same table saved as CSV. YourHRM does not ship
 * these rows: they must come from that file, never typed by hand.
 *
 * <p>The file is a flat table, one commune per row, the header in the first row (or first non-comment CSV line). The
 * columns are matched by name without accents and case ({@link #PROVINCE_CODE}, {@link #CODE}, {@link #NAME},
 * {@link #KIND}); other columns are ignored. Rows become COMMUNE {@link AdminUnit}s under their province, valid from
 * 2025-07-01, {@code source_decision} = the file's legal basis. Old communes / districts and the old → new commune
 * mapping are not in this file (see the master-data README).
 */
public final class GsoCommuneFile {

    public static final LocalDate VALID_FROM = LocalDate.of(2025, 7, 1);
    public static final String SOURCE_DECISION = "QĐ 19/2025/QĐ-TTg Phụ lục II";
    /** Official count announced with QĐ 19/2025/QĐ-TTg (2,621 xã, 687 phường, 13 đặc khu). */
    public static final int EXPECTED_COUNT = 3321;

    static final List<String> PROVINCE_CODE = List.of("ma tp", "ma tinh", "ma tinh/tp", "ma tinh/thanh pho",
            "ma tinh, thanh pho", "ma don vi hanh chinh cap tinh", "province code");
    static final List<String> CODE = List.of("ma", "ma xa", "ma px", "ma phuong xa", "ma phuong/xa", "ma so",
            "ma don vi hanh chinh cap xa", "ma dvhc", "commune code", "code");
    static final List<String> NAME = List.of("ten", "ten xa", "phuong xa", "ten phuong xa", "ten phuong/xa",
            "ten don vi hanh chinh", "ten don vi hanh chinh cap xa", "name");
    static final List<String> KIND = List.of("cap", "loai", "level");
    static final List<String> NAME_EN = List.of("ten tieng anh", "name en", "english name");

    /** One parsed commune and the problems of the file. */
    public record Result(List<AdminUnit> communes, List<String> problems) {
    }

    private GsoCommuneFile() {
    }

    public static Result read(Path file) {
        String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
        try {
            if (name.endsWith(".xlsx")) {
                try (InputStream in = Files.newInputStream(file)) {
                    return parse(xlsx(in));
                }
            }
            ReleaseCsv csv = ReleaseCsv.read(file);
            List<List<String>> rows = new ArrayList<>();
            rows.add(csv.header());
            for (Map<String, String> r : csv.rows()) {
                rows.add(csv.header().stream().map(h -> r.get(h) == null ? "" : r.get(h)).toList());
            }
            return parse(rows);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * The header is the first of the first 10 rows that names a code and a name column (exports may start with a
     * title row).
     */
    static Result parse(List<List<String>> rows) {
        List<String> problems = new ArrayList<>();
        if (rows.isEmpty()) {
            return new Result(List.of(), List.of("The file is empty"));
        }
        int headerRow = 0;
        for (int i = 0; i < Math.min(10, rows.size()); i++) {
            Map<String, Integer> c = columns(rows.get(i));
            if (c.containsKey("code") && c.containsKey("name")) {
                headerRow = i;
                break;
            }
        }
        rows = rows.subList(headerRow, rows.size());
        Map<String, Integer> col = columns(rows.getFirst());
        for (String need : List.of("province", "code", "name")) {
            if (!col.containsKey(need)) {
                problems.add("No " + need + " column; header was " + rows.getFirst());
            }
        }
        if (!problems.isEmpty()) {
            return new Result(List.of(), problems);
        }
        List<AdminUnit> out = new ArrayList<>();
        Map<String, Integer> seen = new HashMap<>();
        for (int i = 1; i < rows.size(); i++) {
            List<String> r = rows.get(i);
            String code = digits(cell(r, col.get("code")), 5);
            String province = digits(cell(r, col.get("province")), 2);
            String unitName = cell(r, col.get("name"));
            if (code == null && province == null && unitName == null) {
                continue;
            }
            int line = headerRow + i + 1;
            if (code == null || !code.matches("^[0-9]{5}$")) {
                problems.add("Row " + line + ": commune code '" + code + "' is not 5 digits");
                continue;
            }
            if (province == null || !province.matches("^[0-9]{2}$")) {
                problems.add("Row " + line + ": province code '" + province + "' is not 2 digits");
                continue;
            }
            if (unitName == null) {
                problems.add("Row " + line + ": name is empty");
                continue;
            }
            Integer first = seen.putIfAbsent(code, line);
            if (first != null) {
                problems.add("Row " + line + ": commune " + code + " already on row " + first);
                continue;
            }
            String kind = col.containsKey("kind") ? cell(r, col.get("kind")) : null;
            String full = kind != null && !fold(unitName).startsWith(fold(kind)) ? kind + " " + unitName : unitName;
            out.add(new AdminUnit(code, "COMMUNE", full,
                    col.containsKey("name_en") ? cell(r, col.get("name_en")) : null, province, VALID_FROM, null, null,
                    SOURCE_DECISION));
        }
        return new Result(List.copyOf(out), List.copyOf(problems));
    }

    private static Map<String, Integer> columns(List<String> header) {
        Map<String, Integer> col = new LinkedHashMap<>();
        for (int i = 0; i < header.size(); i++) {
            String h = fold(header.get(i));
            put(col, "province", PROVINCE_CODE, h, i);
            put(col, "code", CODE, h, i);
            put(col, "name", NAME, h, i);
            put(col, "kind", KIND, h, i);
            put(col, "name_en", NAME_EN, h, i);
        }
        return col;
    }

    private static void put(Map<String, Integer> col, String key, List<String> aliases, String header, int i) {
        if (!col.containsKey(key) && aliases.contains(header)) {
            col.put(key, i);
        }
    }

    /** Lower case, no accents, đ → d, single spaces. */
    static String fold(String s) {
        if (s == null) {
            return "";
        }
        String n = Normalizer.normalize(s.strip().toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replace('đ', 'd');
        return n.replaceAll("\\s+", " ");
    }

    /** A code stored as a number loses its leading zeros in Excel: pad an all-digit value to {@code width}. */
    private static String digits(String v, int width) {
        if (v != null && v.matches("^[0-9]+$") && v.length() < width) {
            return "0".repeat(width - v.length()) + v;
        }
        return v;
    }

    private static String cell(List<String> r, int i) {
        if (i >= r.size()) {
            return null;
        }
        String v = r.get(i) == null ? "" : r.get(i).strip();
        return v.isEmpty() ? null : v;
    }

    private static List<List<String>> xlsx(InputStream in) throws IOException {
        List<List<String>> out = new ArrayList<>();
        try (Workbook wb = new XSSFWorkbook(in)) {
            Sheet sheet = wb.getSheetAt(0);
            DataFormatter fmt = new DataFormatter();
            for (Row row : sheet) {
                List<String> cells = new ArrayList<>();
                for (int c = 0; c < Math.max(0, row.getLastCellNum()); c++) {
                    Cell cell = row.getCell(c);
                    cells.add(cell == null ? "" : fmt.formatCellValue(cell));
                }
                out.add(cells);
            }
        }
        return out;
    }
}
