package vn.yourhrm.payroll.internal.application.gl;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.JournalLine;
import vn.yourhrm.payroll.internal.domain.i18n.VndFormat;

/**
 * The GL journal file for the customer's ERP import (US-PAY-102): one row per journal line with the journal number,
 * posting date, account, debit, credit, cost centre, org unit, component and description. CSV is UTF-8 with a BOM
 * (Excel opens Vietnamese text correctly), comma separated, CRLF; amounts are plain numbers without thousands
 * separators (a machine format). XLSX: one sheet, amounts as text cells in plain notation (no floating point,
 * NFR-PAY-002). Deterministic.
 */
final class GlJournalFile {

    static final String CSV = "CSV";
    static final String XLSX = "XLSX";

    /** The Phase 1 columns; a further column is the project (BR-PAY-114), written only when headers name it. */
    static final int BASE_COLUMNS = 10;

    private GlJournalFile() {
    }

    static byte[] write(String format, List<String> headers, String journalNo, LocalDate postingDate,
            List<JournalLine> lines) {
        return write(format, headers, false, journalNo, postingDate, lines);
    }

    /** {@code human}: amounts as VND for people ({@code 18.450.000}, US-PAY-114), else plain machine numbers. */
    static byte[] write(String format, List<String> headers, boolean human, String journalNo, LocalDate postingDate,
            List<JournalLine> lines) {
        Function<BigDecimal, String> amount = human ? VndFormat::format : GlJournalFile::plain;
        return XLSX.equals(format) ? xlsx(headers, amount, journalNo, postingDate, lines)
                : csv(headers, amount, journalNo, postingDate, lines);
    }

    static byte[] csv(List<String> headers, Function<BigDecimal, String> amount, String journalNo,
            LocalDate postingDate, List<JournalLine> lines) {
        boolean project = headers.size() > BASE_COLUMNS;
        StringBuilder sb = new StringBuilder("﻿");
        sb.append(String.join(",", headers.stream().map(GlJournalFile::quote).toList())).append("\r\n");
        for (JournalLine l : lines) {
            sb.append(String.join(",", List.of(quote(journalNo), postingDate.toString(),
                    String.valueOf(l.lineNo()), quote(l.accountCode()), quote(amount.apply(nz(l.debit()))),
                    quote(amount.apply(nz(l.credit()))),
                    Objects.toString(l.costCentreId(), ""), Objects.toString(l.orgUnitId(), ""),
                    quote(Objects.toString(l.componentCode(), "")), quote(Objects.toString(l.description(), "")))));
            if (project) {
                sb.append(',').append(quote(Objects.toString(l.projectCode(), "")));
            }
            sb.append("\r\n");
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    static byte[] xlsx(List<String> headers, Function<BigDecimal, String> amount, String journalNo,
            LocalDate postingDate, List<JournalLine> lines) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet s = wb.createSheet("GL");
            Row h = s.createRow(0);
            for (int i = 0; i < headers.size(); i++) {
                h.createCell(i).setCellValue(headers.get(i));
            }
            int r = 1;
            for (JournalLine l : lines) {
                Row row = s.createRow(r++);
                row.createCell(0).setCellValue(journalNo);
                row.createCell(1).setCellValue(postingDate.toString());
                row.createCell(2).setCellValue(String.valueOf(l.lineNo()));
                row.createCell(3).setCellValue(l.accountCode());
                row.createCell(4).setCellValue(amount.apply(nz(l.debit())));
                row.createCell(5).setCellValue(amount.apply(nz(l.credit())));
                row.createCell(6).setCellValue(Objects.toString(l.costCentreId(), ""));
                row.createCell(7).setCellValue(Objects.toString(l.orgUnitId(), ""));
                row.createCell(8).setCellValue(Objects.toString(l.componentCode(), ""));
                row.createCell(9).setCellValue(Objects.toString(l.description(), ""));
                if (headers.size() > BASE_COLUMNS) {
                    row.createCell(10).setCellValue(Objects.toString(l.projectCode(), ""));
                }
            }
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String plain(BigDecimal v) {
        return v == null ? "0" : v.stripTrailingZeros().toPlainString();
    }

    private static String quote(String v) {
        if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }
}
