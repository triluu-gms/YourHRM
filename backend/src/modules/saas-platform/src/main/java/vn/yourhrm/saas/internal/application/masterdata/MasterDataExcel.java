package vn.yourhrm.saas.internal.application.masterdata;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget.AdminUnit;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget.AdminUnitMapping;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget.Bank;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget.BankBranch;
import vn.yourhrm.shared.common.masterdata.MasterDataReleaseTarget.Country;

/**
 * The Excel template of a master-data release (US-SAAS-014): one sheet per dataset, the first row holds the column
 * keys below (order free), dates as Excel dates or {@code yyyy-MM-dd}, booleans as TRUE/FALSE (empty = true for
 * "active"). Sheets that are absent leave that dataset empty.
 */
final class MasterDataExcel {

    static final Map<String, List<String>> SHEETS = Map.of(
            "COUNTRY", List.of("code", "iso3", "name_vi", "name_en", "nationality_vi", "nationality_en", "active"),
            "ADMIN_UNIT", List.of("code", "level", "name_vi", "name_en", "parent_code", "valid_from", "valid_to",
                    "replaced_by_code", "source_decision"),
            "ADMIN_UNIT_MAPPING", List.of("old_code", "new_code", "effective_date", "mapping_type", "share_note"),
            "BANK", List.of("bank_code", "bin", "swift_code", "short_name", "name_vi", "name_en", "active"),
            "BANK_BRANCH", List.of("bank_code", "branch_code", "name_vi", "province_code", "active"));
    static final List<String> ORDER = List.of("COUNTRY", "ADMIN_UNIT", "ADMIN_UNIT_MAPPING", "BANK", "BANK_BRANCH");

    private MasterDataExcel() {
    }

    static byte[] template() {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String name : ORDER) {
                Row h = wb.createSheet(name).createRow(0);
                List<String> cols = SHEETS.get(name);
                for (int i = 0; i < cols.size(); i++) {
                    h.createCell(i).setCellValue(cols.get(i));
                }
            }
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static MasterDataReleaseService.Content parse(byte[] file) {
        try (Workbook wb = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            List<Country> countries = rows(wb, "COUNTRY", r -> new Country(r.s("code"), r.s("iso3"), r.s("name_vi"),
                    r.s("name_en"), r.s("nationality_vi"), r.s("nationality_en"), r.bool("active")));
            List<AdminUnit> units = rows(wb, "ADMIN_UNIT", r -> new AdminUnit(r.s("code"), upper(r.s("level")),
                    r.s("name_vi"), r.s("name_en"), r.s("parent_code"), r.date("valid_from"), r.date("valid_to"),
                    r.s("replaced_by_code"), r.s("source_decision")));
            List<AdminUnitMapping> mappings = rows(wb, "ADMIN_UNIT_MAPPING", r -> new AdminUnitMapping(
                    r.s("old_code"), r.s("new_code"), r.date("effective_date"), upper(r.s("mapping_type")),
                    r.s("share_note")));
            List<Bank> banks = rows(wb, "BANK", r -> new Bank(r.s("bank_code"), r.s("bin"), r.s("swift_code"),
                    r.s("short_name"), r.s("name_vi"), r.s("name_en"), r.bool("active")));
            List<BankBranch> branches = rows(wb, "BANK_BRANCH", r -> new BankBranch(r.s("bank_code"),
                    r.s("branch_code"), r.s("name_vi"), r.s("province_code"), r.bool("active")));
            return new MasterDataReleaseService.Content(countries, units, mappings, banks, branches);
        } catch (IOException | RuntimeException e) {
            if (e instanceof ApiException api) {
                throw api;
            }
            throw ApiException.unprocessable("invalid-workbook", "The file is not a readable .xlsx workbook: "
                    + e.getMessage());
        }
    }

    private static String upper(String s) {
        return s == null ? null : s.toUpperCase(Locale.ROOT);
    }

    /** One data row by column key. */
    static final class R {
        private final Map<String, String> v;
        private final String sheet;
        private final int rowNo;

        R(Map<String, String> v, String sheet, int rowNo) {
            this.v = v;
            this.sheet = sheet;
            this.rowNo = rowNo;
        }

        String s(String key) {
            String x = v.get(key);
            return x == null || x.isBlank() ? null : x.strip();
        }

        boolean bool(String key) {
            String x = s(key);
            return x == null || "TRUE".equalsIgnoreCase(x) || "1".equals(x) || "X".equalsIgnoreCase(x);
        }

        LocalDate date(String key) {
            String x = s(key);
            if (x == null) {
                return null;
            }
            try {
                return LocalDate.parse(x);
            } catch (DateTimeParseException e) {
                throw ApiException.unprocessable("invalid-date", sheet + " row " + rowNo + ": " + key + " '" + x
                        + "' is not a date (yyyy-MM-dd)");
            }
        }
    }

    private static <T> List<T> rows(Workbook wb, String name, Function<R, T> map) {
        Sheet sheet = wb.getSheet(name);
        List<T> out = new ArrayList<>();
        if (sheet == null || sheet.getRow(0) == null) {
            return out;
        }
        DataFormatter fmt = new DataFormatter();
        Row header = sheet.getRow(0);
        Map<Integer, String> keys = new HashMap<>();
        for (Cell c : header) {
            String k = fmt.formatCellValue(c).strip().toLowerCase(Locale.ROOT);
            if (SHEETS.get(name).contains(k)) {
                keys.put(c.getColumnIndex(), k);
            }
        }
        for (int i = 1; i <= sheet.getLastRowNum(); i++) {
            Row row = sheet.getRow(i);
            if (row == null) {
                continue;
            }
            Map<String, String> values = new HashMap<>();
            boolean any = false;
            for (Map.Entry<Integer, String> k : keys.entrySet()) {
                Cell c = row.getCell(k.getKey());
                String text = cell(c, fmt);
                if (text != null && !text.isBlank()) {
                    any = true;
                }
                values.put(k.getValue(), text);
            }
            if (any) {
                out.add(map.apply(new R(values, name, i + 1)));
            }
        }
        return out;
    }

    private static String cell(Cell c, DataFormatter fmt) {
        if (c == null) {
            return null;
        }
        if (c.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(c)) {
            return c.getLocalDateTimeCellValue().toLocalDate().toString();
        }
        if (c.getCellType() == CellType.BOOLEAN) {
            return c.getBooleanCellValue() ? "TRUE" : "FALSE";
        }
        return fmt.formatCellValue(c);
    }
}
