package vn.yourhrm.attendance.internal.application.punch;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import vn.yourhrm.attendance.internal.domain.punch.PunchLayouts;
import vn.yourhrm.attendance.internal.domain.punch.PunchLayouts.StandardRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * P2C Dev3 (US-ATT-017): reads the cells of a tenant's punch export (CSV / TSV in UTF-8, or the first sheet of an
 * {@code .xlsx} / {@code .xls}) as text, Excel dates as ISO {@code yyyy-MM-ddTHH:mm:ss}, and writes converted rows as
 * the standard template workbook (sheet {@code DATA}, column keys as headers) that Core's import engine reads.
 */
final class PunchFileReader {

    static final int MAX_ROWS = 200_000;
    static final int MAX_BYTES = 20 * 1024 * 1024;

    private PunchFileReader() {
    }

    static List<List<String>> read(String fileName, byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            throw ApiException.unprocessable("empty-file", "The file is empty");
        }
        if (bytes.length > MAX_BYTES) {
            throw ApiException.unprocessable("file-too-large", "A punch file is at most 20 MB");
        }
        String name = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        boolean excel = name.endsWith(".xlsx") || name.endsWith(".xls")
                || (bytes.length > 4 && bytes[0] == 'P' && bytes[1] == 'K');
        return excel ? excel(bytes) : text(new String(bytes, StandardCharsets.UTF_8));
    }

    private static List<List<String>> excel(byte[] bytes) {
        try (Workbook wb = WorkbookFactory.create(new ByteArrayInputStream(bytes))) {
            Sheet sheet = wb.getSheetAt(0);
            DataFormatter fmt = new DataFormatter(Locale.ROOT);
            List<List<String>> rows = new ArrayList<>();
            for (int r = 0; r <= sheet.getLastRowNum() && rows.size() < MAX_ROWS; r++) {
                Row row = sheet.getRow(r);
                List<String> cells = new ArrayList<>();
                if (row != null) {
                    for (int c = 0; c < row.getLastCellNum(); c++) {
                        cells.add(cell(row.getCell(c), fmt));
                    }
                }
                rows.add(cells);
            }
            return rows;
        } catch (IOException | RuntimeException e) {
            throw ApiException.unprocessable("unreadable-file", "The file is not a readable Excel workbook");
        }
    }

    private static String cell(Cell c, DataFormatter fmt) {
        if (c == null) {
            return "";
        }
        CellType t = c.getCellType() == CellType.FORMULA ? c.getCachedFormulaResultType() : c.getCellType();
        if (t == CellType.NUMERIC && DateUtil.isCellDateFormatted(c)) {
            LocalDateTime v = c.getLocalDateTimeCellValue();
            double raw = c.getNumericCellValue();
            if (raw < 1) {
                return v.toLocalTime().toString(); // a time-only cell
            }
            return v.toLocalTime().toSecondOfDay() == 0 && raw == Math.floor(raw) ? v.toLocalDate().toString()
                    : v.withNano(0).toString();
        }
        return fmt.formatCellValue(c);
    }

    /** CSV / TSV / semicolon separated, quotes "" doubled; the separator is the one of the first line. */
    private static List<List<String>> text(String s) {
        if (!s.isEmpty() && s.charAt(0) == '\uFEFF') {
            s = s.substring(1);
        }
        String first = s.lines().findFirst().orElse("");
        char sep = first.indexOf('\t') >= 0 ? '\t' : count(first, ';') > count(first, ',') ? ';' : ',';
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (quoted) {
                if (ch == '"' && i + 1 < s.length() && s.charAt(i + 1) == '"') {
                    cell.append('"');
                    i++;
                } else if (ch == '"') {
                    quoted = false;
                } else {
                    cell.append(ch);
                }
            } else if (ch == '"' && cell.isEmpty()) {
                quoted = true;
            } else if (ch == sep) {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < s.length() && s.charAt(i + 1) == '\n') {
                    i++;
                }
                row.add(cell.toString());
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
                if (rows.size() >= MAX_ROWS) {
                    return rows;
                }
            } else {
                cell.append(ch);
            }
        }
        if (!cell.isEmpty() || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    private static long count(String s, char c) {
        return s.chars().filter(x -> x == c).count();
    }

    /** The standard template workbook of the converted rows. */
    static byte[] standardWorkbook(List<StandardRow> rows) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("DATA");
            Row h = sheet.createRow(0);
            for (int i = 0; i < PunchLayouts.STANDARD_COLUMNS.size(); i++) {
                h.createCell(i).setCellValue(PunchLayouts.STANDARD_COLUMNS.get(i));
            }
            int r = 1;
            for (StandardRow s : rows) {
                Row row = sheet.createRow(r++);
                String[] v = {s.terminal(), s.enrolId(), s.employeeNo(), s.date().toString(), s.time().toString()
                        .length() == 5 ? s.time() + ":00" : s.time().toString(), s.direction(), s.verifyMethod()};
                for (int i = 0; i < v.length; i++) {
                    if (v[i] != null) {
                        row.createCell(i).setCellValue(v[i]);
                    }
                }
            }
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
