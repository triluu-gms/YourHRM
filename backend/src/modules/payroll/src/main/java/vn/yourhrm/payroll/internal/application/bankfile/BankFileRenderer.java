package vn.yourhrm.payroll.internal.application.bankfile;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import vn.yourhrm.payroll.internal.domain.bankfile.BankFileData;
import vn.yourhrm.payroll.internal.domain.bankfile.BankFileData.Line;
import vn.yourhrm.payroll.internal.domain.bankfile.BankFileLayout;
import vn.yourhrm.payroll.internal.domain.bankfile.BankFileLayout.Field;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Renders a bank payment file from a validated {@link BankFileLayout} and the lines of a payment (US-PAY-099; the
 * file of an approved run, US-PAY-100, calls {@link #render} with the run's lines). Deterministic: the same layout and
 * data give the same bytes. Never logs a value (account numbers are P3).
 *
 * <ul>
 * <li>CSV: header record(s), an optional row of field names, the detail records, footer record(s); values quoted
 * when they contain the delimiter, the quote or a line break (or always with {@code quoteAll}).</li>
 * <li>FIXED_WIDTH: every field padded to its width ({@code align}, {@code padChar}); text is truncated, an account
 * number, amount or count that does not fit is an error ({@code bank-file-field-overflow}).</li>
 * <li>XLSX: one sheet, a row per record, every cell a text value (banks read account numbers as text).</li>
 * <li>XML: {@code <xmlRoot><Header>..</Header><xmlRecord>..</xmlRecord>..<Footer>..</Footer></xmlRoot>}, one element
 * per field.</li>
 * </ul>
 * Vietnamese diacritics are kept or stripped ({@code đ} → {@code d}) per bank; a character the encoding cannot carry
 * is an error ({@code bank-file-unencodable}), never a silent '?'.
 */
public final class BankFileRenderer {

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");

    /** The rendered file. */
    public record RenderedFile(byte[] content, String contentType, String extension, int lineCount,
            BigDecimal total) {
    }

    private BankFileRenderer() {
    }

    public static RenderedFile render(BankFileLayout layout, BankFileData data) {
        List<List<String>> header = List.of(values(layout, layout.header(), data, null));
        List<List<String>> detail = new ArrayList<>();
        for (Line l : data.lines()) {
            detail.add(values(layout, layout.detail(), data, l));
        }
        List<List<String>> footer = List.of(values(layout, layout.footer(), data, null));
        byte[] bytes = switch (layout.fileFormat()) {
            case "CSV" -> encode(layout, csv(layout, header, detail, footer));
            case "FIXED_WIDTH" -> encode(layout, fixed(layout, header, detail, footer));
            case "XML" -> encode(layout, xml(layout, header, detail, footer));
            case "XLSX" -> xlsx(layout, header, detail, footer);
            default -> throw new IllegalStateException(layout.fileFormat());
        };
        String[] type = switch (layout.fileFormat()) {
            case "CSV" -> new String[] {"text/csv", "csv"};
            case "FIXED_WIDTH" -> new String[] {"text/plain", "txt"};
            case "XML" -> new String[] {"application/xml", "xml"};
            default -> new String[] {"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx"};
        };
        // US-PAY-121: read the file back as the bank will and check it against the template version
        List<String> errors = BankFileConformance.check(layout, header.getFirst(), detail, footer.getFirst(), bytes);
        if (!errors.isEmpty()) {
            throw ApiException.unprocessable("bank-file-nonconforming", "The bank file does not match its template: "
                    + errors.getFirst(), java.util.Map.of("errors", errors));
        }
        return new RenderedFile(bytes, type[0], type[1], data.lines().size(), data.total());
    }

    /**
     * The text as the file's characters: in CP1258 a toned letter is two characters (base + tone mark), so widths
     * are counted (and padded) on that form, otherwise a record with Vietnamese names overflows its template width.
     */
    static String widthForm(BankFileLayout layout, String v) {
        return "windows-1258".equalsIgnoreCase(layout.charset().name()) ? cp1258Form(v) : v;
    }

    /** A text as the template writes it (diacritics, case). */
    static String textOf(BankFileLayout layout, String value) {
        String v = value == null ? "" : value;
        if (!layout.diacritics()) {
            v = stripDiacritics(v);
        }
        if (layout.upperCase()) {
            v = v.toUpperCase(java.util.Locale.ROOT);
        }
        return v;
    }

    // ------------------------------------------------------------------------------------------ values

    private static List<String> values(BankFileLayout layout, List<Field> fields, BankFileData d, Line l) {
        List<String> out = new ArrayList<>(fields.size());
        for (Field f : fields) {
            out.add(text(layout, f, raw(layout, f, d, l)));
        }
        return out;
    }

    private static String raw(BankFileLayout layout, Field f, BankFileData d, Line l) {
        var dates = f.format() != null ? f.format() : layout.dateFormat();
        return switch (f.source()) {
            case "CONSTANT" -> f.value();
            case "LINE_NO" -> String.valueOf(l.lineNo());
            case "EMPLOYEE_NO" -> l.employeeNo();
            case "PAYEE_NAME" -> l.payeeName();
            case "ACCOUNT_NO" -> l.accountNo().strip();
            case "BANK_CODE" -> l.bankCode();
            case "BRANCH_CODE" -> l.branchCode();
            case "AMOUNT" -> amount(layout, l.amount(), f);
            case "CURRENCY" -> l != null && l.currencyCode() != null ? l.currencyCode() : d.currencyCode();
            case "TRANSFER_TYPE" -> l.transferType();
            case "DESCRIPTION" -> l.description();
            case "PAYMENT_DATE" -> d.paymentDate().format(dates);
            case "PAYER_ACCOUNT_NO" -> d.payerAccountNo() == null ? null : d.payerAccountNo().strip();
            case "PAYER_NAME" -> d.payerName();
            case "PAYER_BANK_CODE" -> d.payerBankCode();
            case "FILE_REFERENCE" -> d.reference();
            case "LINE_COUNT" -> String.valueOf(d.lines().size());
            case "TOTAL_AMOUNT" -> amount(layout, d.total(), f);
            default -> throw new IllegalStateException(f.source());
        };
    }

    private static String amount(BankFileLayout layout, BigDecimal a, Field f) {
        BigDecimal v;
        try {
            v = a.setScale(layout.amountScale(), RoundingMode.UNNECESSARY);
        } catch (ArithmeticException e) {
            throw ApiException.unprocessable("bank-file-amount-scale", "Field " + f.name() + ": an amount has more"
                    + " decimals than the template allows (" + layout.amountScale() + ")");
        }
        String s = v.toPlainString();
        return ".".equals(layout.decimalSeparator()) ? s : s.replace(".", layout.decimalSeparator());
    }

    private static String text(BankFileLayout layout, Field f, String value) {
        String v = value == null ? "" : value;
        if (!layout.diacritics()) {
            v = stripDiacritics(v);
        }
        if (layout.upperCase()) {
            v = v.toUpperCase(java.util.Locale.ROOT);
        }
        return v;
    }

    /** Vietnamese without diacritics: tone and vowel marks removed, đ / Đ → d / D. */
    public static String stripDiacritics(String s) {
        String n = Normalizer.normalize(s.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD);
        return Normalizer.normalize(MARKS.matcher(n).replaceAll(""), Normalizer.Form.NFC);
    }

    // ------------------------------------------------------------------------------------------ formats

    private static String csv(BankFileLayout layout, List<List<String>> header, List<List<String>> detail,
            List<List<String>> footer) {
        StringBuilder sb = new StringBuilder();
        for (List<String> r : header) {
            if (!r.isEmpty()) {
                csvRow(layout, sb, r);
            }
        }
        if (layout.columnHeader()) {
            csvRow(layout, sb, layout.detail().stream().map(f -> text(layout, f, f.name())).toList());
        }
        detail.forEach(r -> csvRow(layout, sb, r));
        for (List<String> r : footer) {
            if (!r.isEmpty()) {
                csvRow(layout, sb, r);
            }
        }
        return sb.toString();
    }

    private static void csvRow(BankFileLayout layout, StringBuilder sb, List<String> values) {
        String q = layout.quote();
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                sb.append(layout.delimiter());
            }
            String v = values.get(i);
            boolean needs = !q.isEmpty() && (layout.quoteAll() || v.contains(layout.delimiter()) || v.contains(q)
                    || v.contains("\n") || v.contains("\r"));
            if (needs) {
                sb.append(q).append(v.replace(q, q + q)).append(q);
            } else if (q.isEmpty() && v.contains(layout.delimiter())) {
                throw ApiException.unprocessable("bank-file-delimiter-in-value", "A value contains the delimiter"
                        + " and the template has no quote character");
            } else {
                sb.append(v);
            }
        }
        sb.append(layout.lineEnding());
    }

    private static String fixed(BankFileLayout layout, List<List<String>> header, List<List<String>> detail,
            List<List<String>> footer) {
        StringBuilder sb = new StringBuilder();
        for (List<String> r : header) {
            if (!r.isEmpty()) {
                fixedRow(layout, sb, layout.header(), r);
            }
        }
        detail.forEach(r -> fixedRow(layout, sb, layout.detail(), r));
        for (List<String> r : footer) {
            if (!r.isEmpty()) {
                fixedRow(layout, sb, layout.footer(), r);
            }
        }
        return sb.toString();
    }

    private static void fixedRow(BankFileLayout layout, StringBuilder sb, List<Field> fields, List<String> values) {
        for (int i = 0; i < fields.size(); i++) {
            Field f = fields.get(i);
            String v = widthForm(layout, values.get(i).replace("\r", " ").replace("\n", " "));
            int w = f.width();
            if (v.length() > w) {
                if (BankFileLayout.NEVER_TRUNCATED.contains(f.source())) {
                    throw ApiException.unprocessable("bank-file-field-overflow", "Field " + f.name() + " ("
                            + f.source() + ") does not fit in " + w + " characters");
                }
                v = v.substring(0, w);
            }
            String pad = String.valueOf(f.padChar()).repeat(w - v.length());
            sb.append("RIGHT".equals(f.align()) ? pad + v : v + pad);
        }
        sb.append(layout.lineEnding());
    }

    private static String xml(BankFileLayout layout, List<List<String>> header, List<List<String>> detail,
            List<List<String>> footer) {
        String nl = layout.lineEnding();
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"")
                .append(layout.bom() ? "UTF-8" : layout.charset().name()).append("\"?>").append(nl);
        sb.append('<').append(layout.xmlRoot()).append('>').append(nl);
        xmlRecord(sb, "Header", layout.header(), header.getFirst(), nl);
        for (List<String> r : detail) {
            xmlRecord(sb, layout.xmlRecord(), layout.detail(), r, nl);
        }
        xmlRecord(sb, "Footer", layout.footer(), footer.getFirst(), nl);
        sb.append("</").append(layout.xmlRoot()).append('>').append(nl);
        return sb.toString();
    }

    private static void xmlRecord(StringBuilder sb, String element, List<Field> fields, List<String> values,
            String nl) {
        if (fields.isEmpty()) {
            return;
        }
        sb.append("  <").append(element).append('>').append(nl);
        for (int i = 0; i < fields.size(); i++) {
            String n = fields.get(i).name();
            sb.append("    <").append(n).append('>').append(escape(values.get(i))).append("</").append(n)
                    .append('>').append(nl);
        }
        sb.append("  </").append(element).append('>').append(nl);
    }

    private static String escape(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&apos;");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static byte[] xlsx(BankFileLayout layout, List<List<String>> header, List<List<String>> detail,
            List<List<String>> footer) {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet(layout.sheetName());
            int r = 0;
            for (List<String> h : header) {
                if (!h.isEmpty()) {
                    row(sheet.createRow(r++), h);
                }
            }
            if (layout.columnHeader()) {
                row(sheet.createRow(r++), layout.detail().stream().map(f -> text(layout, f, f.name())).toList());
            }
            for (List<String> d : detail) {
                row(sheet.createRow(r++), d);
            }
            for (List<String> f : footer) {
                if (!f.isEmpty()) {
                    row(sheet.createRow(r++), f);
                }
            }
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void row(Row row, List<String> values) {
        for (int i = 0; i < values.size(); i++) {
            row.createCell(i).setCellValue(values.get(i));
        }
    }

    /** Tone marks of Vietnamese (grave, acute, tilde, hook above, dot below), separate in CP1258. */
    private static final String TONES = "\u0300\u0301\u0303\u0309\u0323";

    /**
     * CP1258 has the base letters with circumflex, breve and horn precomposed (â ê ô ă ơ ư) but the five tone marks
     * only as combining characters: each letter becomes its precomposed base plus its tone mark.
     */
    static String cp1258Form(String s) {
        StringBuilder out = new StringBuilder(s.length() + 8);
        String nfc = Normalizer.normalize(s, Normalizer.Form.NFC);
        for (int i = 0; i < nfc.length(); i++) {
            String d = Normalizer.normalize(String.valueOf(nfc.charAt(i)), Normalizer.Form.NFD);
            StringBuilder base = new StringBuilder();
            StringBuilder tones = new StringBuilder();
            for (char c : d.toCharArray()) {
                (TONES.indexOf(c) >= 0 ? tones : base).append(c);
            }
            out.append(Normalizer.normalize(base, Normalizer.Form.NFC)).append(tones);
        }
        return out.toString();
    }

    private static byte[] encode(BankFileLayout layout, String text) {
        String t = text;
        if ("windows-1258".equalsIgnoreCase(layout.charset().name())) {
            t = cp1258Form(t);
        }
        CharsetEncoder enc = layout.charset().newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer buf;
        try {
            buf = enc.encode(CharBuffer.wrap(t));
        } catch (CharacterCodingException e) {
            throw ApiException.unprocessable("bank-file-unencodable", "A value has a character the encoding "
                    + layout.charset().name() + " cannot carry; turn diacritics off or change the encoding");
        }
        byte[] body = new byte[buf.remaining()];
        buf.get(body);
        if (!layout.bom()) {
            return body;
        }
        byte[] out = new byte[body.length + 3];
        out[0] = (byte) 0xEF;
        out[1] = (byte) 0xBB;
        out[2] = (byte) 0xBF;
        System.arraycopy(body, 0, out, 3, body.length);
        return out;
    }
}
