package vn.yourhrm.saas.internal.application.reporting;

import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.util.List;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.streaming.SXSSFSheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import vn.yourhrm.saas.api.ReportDefinition.ColumnType;
import vn.yourhrm.saas.internal.domain.reporting.Cells;

/**
 * Streaming xlsx (SXSSF, 500 rows in memory, the rest flushed to a temporary file): title lines in bold, a frozen
 * grey header row, then the data. Numbers stay exact: they are written as numeric formula literals ({@code =18450000})
 * that Excel evaluates on open (the workbook forces recalculation), because POI's numeric cell API takes a double and
 * SaaS never uses floating point (ArchitectureTest). Dates are {@code dd/MM/yyyy} text, the statutory display format.
 */
final class XlsxTableWriter implements TableWriter {

    /** Excel's limit for one cell. */
    private static final int MAX_CELL = 32_767;

    private final boolean english;
    private final SXSSFWorkbook wb = new SXSSFWorkbook(500);
    private SXSSFSheet sheet;
    private List<Header> headers = List.of();
    private CellStyle moneyStyle;
    private int next;

    XlsxTableWriter(boolean english) {
        this.english = english;
    }

    @Override
    public void begin(List<String> titleLines, List<Header> headers) {
        this.headers = headers;
        sheet = wb.createSheet(english ? "Report" : "Bao cao");
        Font bold = wb.createFont();
        bold.setBold(true);
        CellStyle title = wb.createCellStyle();
        title.setFont(bold);
        CellStyle head = wb.createCellStyle();
        head.setFont(bold);
        head.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        head.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        head.setBorderBottom(BorderStyle.THIN);
        moneyStyle = wb.createCellStyle();
        moneyStyle.setDataFormat(wb.createDataFormat().getFormat("#,##0"));
        for (String line : titleLines) {
            Cell c = sheet.createRow(next++).createCell(0);
            c.setCellValue(line);
            c.setCellStyle(title);
        }
        if (!titleLines.isEmpty()) {
            next++;
        }
        Row h = sheet.createRow(next);
        for (int i = 0; i < headers.size(); i++) {
            Cell c = h.createCell(i);
            c.setCellValue(headers.get(i).label());
            c.setCellStyle(head);
            sheet.setColumnWidth(i, Math.clamp(headers.get(i).label().length() + 6L, 12, 60) * 256);
        }
        sheet.createFreezePane(0, next + 1);
        next++;
    }

    @Override
    public void row(List<Object> values) {
        Row row = sheet.createRow(next++);
        for (int i = 0; i < values.size(); i++) {
            Object v = values.get(i);
            if (v == null) {
                continue;
            }
            ColumnType type = headers.get(i).type();
            BigDecimal n = Cells.number(v);
            Cell c = row.createCell(i);
            if (n != null && type != ColumnType.TEXT) {
                c.setCellFormula(n.toPlainString());
                if (type == ColumnType.MONEY) {
                    c.setCellStyle(moneyStyle);
                }
            } else {
                String s = Cells.text(v, type, english, false);
                c.setCellValue(s.length() > MAX_CELL ? s.substring(0, MAX_CELL) : s);
            }
        }
    }

    @Override
    public void finish(OutputStream out) throws IOException {
        wb.setForceFormulaRecalculation(true);
        wb.write(out);
    }

    @Override
    public void close() {
        wb.dispose();
        try {
            wb.close();
        } catch (IOException ignored) {
            // temporary files are already disposed
        }
    }

    @Override
    public String mediaType() {
        return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    }

    @Override
    public String extension() {
        return "xlsx";
    }
}
