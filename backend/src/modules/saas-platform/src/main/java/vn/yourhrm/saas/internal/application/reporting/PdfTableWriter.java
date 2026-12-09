package vn.yourhrm.saas.internal.application.reporting;

import com.openhtmltopdf.outputdevice.helper.BaseRendererBuilder.FontStyle;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import vn.yourhrm.saas.api.ReportDefinition.ColumnType;
import vn.yourhrm.saas.internal.domain.reporting.Cells;

/**
 * PDF: an A4 landscape table with a repeated header row, rendered from XHTML by openhtmltopdf with the Noto Sans
 * font embedded (subset), so Vietnamese diacritics print correctly whatever the reader has installed
 * (NFR-SAAS-013). The font files are the ones Core ships for its document templates ({@code /fonts/} on the
 * application class path). Amounts use the Vietnamese grouping ({@code 18.450.000}). The page is built in memory, so
 * PDF exports have their own, lower row limit.
 */
final class PdfTableWriter implements TableWriter {

    private final boolean english;
    private final StringBuilder html = new StringBuilder(64 * 1024);
    private List<Header> headers = List.of();

    PdfTableWriter(boolean english) {
        this.english = english;
    }

    @Override
    public void begin(List<String> titleLines, List<Header> headers) {
        this.headers = headers;
        html.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\"><head>")
                .append("<style>@page { size: A4 landscape; margin: 12mm; }")
                .append(" body { font-family: 'Noto Sans'; font-size: 8pt; }")
                .append(" h1 { font-size: 12pt; margin: 0 0 2mm 0; } p.t { margin: 0; }")
                .append(" table { border-collapse: collapse; width: 100%; margin-top: 3mm; -fs-table-paginate: paginate; }")
                .append(" th { background: #e6e6e6; font-weight: bold; }")
                .append(" th, td { border: 0.5px solid #999; padding: 1mm; text-align: left; vertical-align: top; }")
                .append(" td.n { text-align: right; }")
                .append("</style></head><body>");
        for (int i = 0; i < titleLines.size(); i++) {
            html.append(i == 0 ? "<h1>" : "<p class=\"t\">").append(escape(titleLines.get(i)))
                    .append(i == 0 ? "</h1>" : "</p>");
        }
        html.append("<table><thead><tr>");
        for (Header h : headers) {
            html.append("<th>").append(escape(h.label())).append("</th>");
        }
        html.append("</tr></thead><tbody>");
    }

    @Override
    public void row(List<Object> values) {
        html.append("<tr>");
        for (int i = 0; i < values.size(); i++) {
            ColumnType type = headers.get(i).type();
            boolean numeric = type == ColumnType.MONEY || type == ColumnType.INTEGER || type == ColumnType.DECIMAL;
            html.append(numeric ? "<td class=\"n\">" : "<td>")
                    .append(escape(Cells.text(values.get(i), type, english, numeric))).append("</td>");
        }
        html.append("</tr>");
    }

    @Override
    public void finish(OutputStream out) throws IOException {
        html.append("</tbody></table></body></html>");
        PdfRendererBuilder b = new PdfRendererBuilder();
        b.useFastMode();
        b.useFont(() -> font("NotoSans-Regular.ttf"), "Noto Sans", 400, FontStyle.NORMAL, true);
        b.useFont(() -> font("NotoSans-Bold.ttf"), "Noto Sans", 700, FontStyle.NORMAL, true);
        b.withHtmlContent(html.toString(), "/");
        b.toStream(out);
        b.run();
    }

    private static InputStream font(String file) {
        InputStream in = PdfTableWriter.class.getResourceAsStream("/fonts/" + file);
        if (in == null) {
            throw new IllegalStateException("Font " + file + " is missing from the class path");
        }
        return in;
    }

    static String escape(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '&' -> sb.append("&amp;");
                case '"' -> sb.append("&quot;");
                default -> {
                    if (c >= 0x20 || c == '\n' || c == '\t') {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    @Override
    public void close() {
        html.setLength(0);
    }

    @Override
    public String mediaType() {
        return "application/pdf";
    }

    @Override
    public String extension() {
        return "pdf";
    }
}
