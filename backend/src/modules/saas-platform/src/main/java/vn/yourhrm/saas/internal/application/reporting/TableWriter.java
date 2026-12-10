package vn.yourhrm.saas.internal.application.reporting;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import vn.yourhrm.saas.api.ReportDefinition.ColumnType;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Writes one table (title lines, a header row, data rows) in an export format (US-SAAS-048): rows are written as
 * they come, so a large export never sits in memory as a list. Vietnamese text is Unicode end to end: xlsx is
 * Unicode by design, CSV is UTF-8 with a BOM, PDF embeds the Noto Sans font.
 */
interface TableWriter extends AutoCloseable {

    /** A column of the file: header text and value type. */
    record Header(String label, ColumnType type) {
    }

    void begin(List<String> titleLines, List<Header> headers) throws IOException;

    void row(List<Object> values) throws IOException;

    /** Completes the file on {@code out} (formats that buffer, such as PDF and xlsx, write here). */
    void finish(OutputStream out) throws IOException;

    @Override
    void close();

    String mediaType();

    String extension();

    enum Format {
        XLSX, CSV, PDF;

        static Format parse(String s) {
            if (s == null || s.isBlank()) {
                return XLSX;
            }
            try {
                return valueOf(s.strip().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw ApiException.unprocessable("invalid-format", "format is xlsx, csv or pdf");
            }
        }
    }

    static TableWriter of(Format f, boolean english, OutputStream csvTarget) {
        return switch (f) {
            case XLSX -> new XlsxTableWriter(english);
            case CSV -> new CsvTableWriter(english, csvTarget);
            case PDF -> new PdfTableWriter(english);
        };
    }
}
