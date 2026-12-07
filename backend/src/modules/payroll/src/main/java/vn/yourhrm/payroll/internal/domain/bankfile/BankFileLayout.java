package vn.yourhrm.payroll.internal.domain.bankfile;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The layout of a configurable bank payment file (US-PAY-099, BR-PAY-110, NFR-PAY-010/011): the stored
 * {@code pay.bank_file_template.layout} plus the template's format and encoding, validated. A new bank format is
 * configuration, not a release.
 *
 * <p>Layout JSON (every key optional but {@code detail}):
 * <pre>{@code
 * {"diacritics": false, "upperCase": false,             // Vietnamese diacritics kept or stripped (đ -> d)
 *  "delimiter": ",", "quote": "\"", "quoteAll": false,  // CSV
 *  "lineEnding": "CRLF", "columnHeader": true,           // CSV / XLSX: a row with the field names
 *  "dateFormat": "yyyyMMdd", "amountScale": 0, "decimalSeparator": ".",
 *  "xmlRoot": "Payments", "xmlRecord": "Payment", "sheetName": "Payments",
 *  "header": [field...], "detail": [field...], "footer": [field...]}
 * field = {"name": "Account", "source": "ACCOUNT_NO", "value": "const", "width": 20,
 *          "align": "LEFT|RIGHT", "padChar": " ", "format": "dd/MM/yyyy"}
 * }</pre>
 * Detail sources: {@link #DETAIL_SOURCES}; header / footer sources: {@link #FILE_SOURCES}. FIXED_WIDTH needs a width
 * on every field (text is padded and truncated; an account number, amount or count that does not fit is an error,
 * never truncated). Encodings: UTF-8, UTF-8-BOM, UTF-16LE, WINDOWS-1258, US-ASCII (US-ASCII needs diacritics off).
 */
public record BankFileLayout(String fileFormat, Charset charset, boolean bom, boolean diacritics, boolean upperCase,
        String delimiter, String quote, boolean quoteAll, String lineEnding, boolean columnHeader,
        DateTimeFormatter dateFormat, int amountScale, String decimalSeparator, String xmlRoot, String xmlRecord,
        String sheetName, List<Field> header, List<Field> detail, List<Field> footer) {

    public static final Set<String> FORMATS = Set.of("CSV", "XLSX", "FIXED_WIDTH", "XML");
    public static final Set<String> DETAIL_SOURCES = Set.of("LINE_NO", "EMPLOYEE_NO", "PAYEE_NAME", "ACCOUNT_NO",
            "BANK_CODE", "BRANCH_CODE", "AMOUNT", "CURRENCY", "TRANSFER_TYPE", "DESCRIPTION", "PAYMENT_DATE",
            "CONSTANT");
    public static final Set<String> FILE_SOURCES = Set.of("PAYER_ACCOUNT_NO", "PAYER_NAME", "PAYER_BANK_CODE",
            "PAYMENT_DATE", "FILE_REFERENCE", "LINE_COUNT", "TOTAL_AMOUNT", "CURRENCY", "CONSTANT");
    /** Values that are never truncated in a fixed-width file. */
    public static final Set<String> NEVER_TRUNCATED = Set.of("ACCOUNT_NO", "PAYER_ACCOUNT_NO", "AMOUNT", "TOTAL_AMOUNT",
            "LINE_COUNT", "LINE_NO");
    static final Map<String, Charset> ENCODINGS = Map.of("UTF-8", StandardCharsets.UTF_8, "UTF-8-BOM",
            StandardCharsets.UTF_8, "UTF-16LE", StandardCharsets.UTF_16LE, "WINDOWS-1258",
            Charset.forName("windows-1258"), "US-ASCII", StandardCharsets.US_ASCII);
    private static final Pattern XML_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_.-]{0,63}");

    /** One field of a record. */
    public record Field(String name, String source, String value, Integer width, String align, char padChar,
            DateTimeFormatter format) {
    }

    /**
     * Parses and validates a layout (422 {@code invalid-bank-file-layout} with the reason).
     *
     * @param fileFormat CSV, XLSX, FIXED_WIDTH or XML
     * @param encoding   one of the supported encodings (null = UTF-8)
     */
    public static BankFileLayout of(String fileFormat, String encoding, Map<String, Object> layout) {
        String fmt = upper(fileFormat);
        if (fmt == null || !FORMATS.contains(fmt)) {
            throw invalid("The file format is CSV, XLSX, FIXED_WIDTH or XML");
        }
        String enc = encoding == null ? "UTF-8" : upper(encoding);
        Charset cs = ENCODINGS.get(enc);
        if (cs == null) {
            throw invalid("The encoding is one of " + ENCODINGS.keySet());
        }
        Map<String, Object> l = layout == null ? Map.of() : layout;
        boolean diacritics = bool(l, "diacritics", true);
        if (cs == StandardCharsets.US_ASCII && diacritics) {
            throw invalid("US-ASCII cannot carry Vietnamese diacritics: set diacritics to false");
        }
        String delimiter = str(l, "delimiter", ",");
        String quote = str(l, "quote", "\"");
        if (delimiter.isEmpty() || quote.length() > 1) {
            throw invalid("The delimiter must not be empty and the quote is one character or empty");
        }
        String le = upper(str(l, "lineEnding", "CRLF"));
        String lineEnding = switch (le) {
            case "CRLF" -> "\r\n";
            case "LF" -> "\n";
            default -> throw invalid("The line ending is CRLF or LF");
        };
        DateTimeFormatter dateFormat = pattern(str(l, "dateFormat", "yyyyMMdd"));
        int scale = integer(l.get("amountScale"), 0);
        if (scale < 0 || scale > 4) {
            throw invalid("amountScale is between 0 and 4");
        }
        String decimalSeparator = str(l, "decimalSeparator", ".");
        String xmlRoot = str(l, "xmlRoot", "Payments");
        String xmlRecord = str(l, "xmlRecord", "Payment");
        List<Field> header = fields(l.get("header"), FILE_SOURCES, fmt, "header");
        List<Field> detail = fields(l.get("detail"), DETAIL_SOURCES, fmt, "detail");
        List<Field> footer = fields(l.get("footer"), FILE_SOURCES, fmt, "footer");
        if (detail.isEmpty()) {
            throw invalid("The detail record needs at least one field");
        }
        if ("XML".equals(fmt) && (!XML_NAME.matcher(xmlRoot).matches() || !XML_NAME.matcher(xmlRecord).matches())) {
            throw invalid("xmlRoot and xmlRecord must be XML element names");
        }
        return new BankFileLayout(fmt, cs, "UTF-8-BOM".equals(enc), diacritics, bool(l, "upperCase", false),
                delimiter, quote, bool(l, "quoteAll", false), lineEnding, bool(l, "columnHeader", true), dateFormat,
                scale, decimalSeparator, xmlRoot, xmlRecord, str(l, "sheetName", "Payments"), header, detail,
                footer);
    }

    private static List<Field> fields(Object raw, Set<String> sources, String fmt, String record) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw invalid(record + " must be a list of fields");
        }
        List<Field> out = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> m)) {
                throw invalid(record + " fields must be objects");
            }
            Map<String, Object> f = new LinkedHashMap<>();
            m.forEach((k, v) -> f.put(String.valueOf(k), v));
            String name = str(f, "name", null);
            String source = upper(str(f, "source", null));
            if (name == null || name.isBlank()) {
                throw invalid("Every " + record + " field needs a name");
            }
            if (source == null || !sources.contains(source)) {
                throw invalid(record + " field " + name + ": the source is one of " + sources);
            }
            String value = str(f, "value", null);
            if ("CONSTANT".equals(source) && value == null) {
                throw invalid(record + " field " + name + ": a CONSTANT needs a value");
            }
            Integer width = f.get("width") == null ? null : integer(f.get("width"), 0);
            if ("FIXED_WIDTH".equals(fmt) && (width == null || width <= 0)) {
                throw invalid(record + " field " + name + ": a fixed-width field needs a positive width");
            }
            if ("XML".equals(fmt) && !XML_NAME.matcher(name).matches()) {
                throw invalid(record + " field " + name + ": not an XML element name");
            }
            boolean numeric = Set.of("AMOUNT", "TOTAL_AMOUNT", "LINE_COUNT", "LINE_NO").contains(source);
            String align = upper(str(f, "align", numeric ? "RIGHT" : "LEFT"));
            if (!"LEFT".equals(align) && !"RIGHT".equals(align)) {
                throw invalid(record + " field " + name + ": align is LEFT or RIGHT");
            }
            String pad = str(f, "padChar", numeric ? "0" : " ");
            if (pad.length() != 1) {
                throw invalid(record + " field " + name + ": padChar is one character");
            }
            String format = str(f, "format", null);
            out.add(new Field(name, source, value, width, align, pad.charAt(0), format == null ? null
                    : pattern(format)));
        }
        return List.copyOf(out);
    }

    private static DateTimeFormatter pattern(String p) {
        try {
            return DateTimeFormatter.ofPattern(p, Locale.ROOT);
        } catch (IllegalArgumentException e) {
            throw invalid("Invalid date format " + p);
        }
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static String str(Map<String, Object> m, String key, String dflt) {
        Object v = m.get(key);
        return v == null ? dflt : String.valueOf(v);
    }

    private static boolean bool(Map<String, Object> m, String key, boolean dflt) {
        Object v = m.get(key);
        return v == null ? dflt : v instanceof Boolean b ? b : Boolean.parseBoolean(String.valueOf(v));
    }

    private static int integer(Object v, int dflt) {
        if (v == null) {
            return dflt;
        }
        try {
            return v instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(v).strip());
        } catch (NumberFormatException e) {
            throw invalid("Not a whole number: " + v);
        }
    }

    public static ApiException invalid(String message) {
        return ApiException.unprocessable("invalid-bank-file-layout", message);
    }
}
