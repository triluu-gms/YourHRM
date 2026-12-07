package vn.yourhrm.payroll.internal.application.bankfile;

import java.io.ByteArrayInputStream;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import vn.yourhrm.payroll.internal.domain.bankfile.BankFileLayout;
import vn.yourhrm.payroll.internal.domain.bankfile.BankFileLayout.Field;

/**
 * Checks a rendered bank file against the template version it was rendered with (US-PAY-121, BR-PAY-110): the file
 * is read back the way the bank reads it (charset, BOM, delimiter and quoting, fixed widths, XML elements, sheet
 * rows) and every record must give back exactly the fields of the template, in order, with the values rendered; a
 * fixed-width record must be exactly as long as the template's widths in the file's characters (for a single-byte
 * charset: bytes). Template versions live in {@code pay.bank_file_template} (configured per bank without a
 * release). Messages name records and fields, never the values (account numbers, names).
 */
final class BankFileConformance {

    private BankFileConformance() {
    }

    /**
     * @param header the header record as rendered (empty list: none)
     * @param detail the detail records as rendered
     * @param footer the footer record as rendered (empty list: none)
     */
    static List<String> check(BankFileLayout layout, List<String> header, List<List<String>> detail,
            List<String> footer, byte[] file) {
        List<String> errors = new ArrayList<>();
        try {
            switch (layout.fileFormat()) {
                case "CSV" -> csv(layout, expected(layout, header, detail, footer, true), text(layout, file), errors);
                case "FIXED_WIDTH" -> fixed(layout, header, detail, footer, text(layout, file), errors);
                case "XML" -> xml(layout, header, detail, footer, file, errors);
                case "XLSX" -> xlsx(layout, expected(layout, header, detail, footer, true), file, errors);
                default -> errors.add("unknown file format " + layout.fileFormat());
            }
        } catch (Exception e) {
            errors.add("the file cannot be read back as " + layout.fileFormat() + " (" + e.getClass().getSimpleName()
                    + ")");
        }
        return errors;
    }

    private static List<List<String>> expected(BankFileLayout layout, List<String> header, List<List<String>> detail,
            List<String> footer, boolean columnHeader) {
        List<List<String>> rows = new ArrayList<>();
        if (!header.isEmpty()) {
            rows.add(header);
        }
        if (columnHeader && layout.columnHeader()) {
            rows.add(layout.detail().stream().map(Field::name).map(n -> BankFileRenderer.textOf(layout, n)).toList());
        }
        rows.addAll(detail);
        if (!footer.isEmpty()) {
            rows.add(footer);
        }
        return rows;
    }

    private static String text(BankFileLayout layout, byte[] file) {
        int skip = 0;
        if (layout.bom()) {
            if (file.length < 3 || file[0] != (byte) 0xEF || file[1] != (byte) 0xBB || file[2] != (byte) 0xBF) {
                throw new IllegalStateException("BOM missing");
            }
            skip = 3;
        }
        return new String(file, skip, file.length - skip, layout.charset());
    }

    private static String nfc(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFC);
    }

    private static List<String> records(BankFileLayout layout, String text, List<String> errors) {
        String nl = layout.lineEnding();
        if (!text.isEmpty() && !text.endsWith(nl)) {
            errors.add("the last record does not end with the template's line ending");
        }
        List<String> out = new ArrayList<>();
        int from = 0;
        while (from < text.length()) {
            int at = text.indexOf(nl, from);
            int end = at < 0 ? text.length() : at;
            out.add(text.substring(from, end));
            from = at < 0 ? text.length() : at + nl.length();
        }
        return out;
    }

    private static void compare(String where, List<Field> fields, List<String> expected, List<String> actual,
            List<String> errors) {
        if (actual.size() != expected.size()) {
            errors.add(where + ": " + actual.size() + " fields, template " + expected.size());
            return;
        }
        for (int i = 0; i < expected.size(); i++) {
            if (!nfc(expected.get(i)).equals(nfc(actual.get(i)))) {
                String name = fields != null && i < fields.size() ? fields.get(i).name() : "#" + (i + 1);
                errors.add(where + " field " + name + ": the value read back differs from the value rendered");
            }
        }
    }

    // ------------------------------------------------------------------------------------------ CSV

    private static void csv(BankFileLayout layout, List<List<String>> rows, String text, List<String> errors) {
        List<String> recs = records(layout, text, errors);
        if (recs.size() != rows.size()) {
            errors.add(recs.size() + " records, expected " + rows.size());
            return;
        }
        for (int r = 0; r < rows.size(); r++) {
            compare("record " + (r + 1), null, rows.get(r), split(layout, recs.get(r)), errors);
        }
    }

    /** One CSV record: fields separated by the delimiter, the quote character doubled inside a quoted field. */
    static List<String> split(BankFileLayout layout, String rec) {
        String d = layout.delimiter();
        String q = layout.quote();
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int i = 0;
        boolean quoted = false;
        while (i < rec.length()) {
            if (!q.isEmpty() && rec.startsWith(q, i)) {
                if (quoted && rec.startsWith(q + q, i)) {
                    cur.append(q);
                    i += 2 * q.length();
                    continue;
                }
                quoted = !quoted;
                i += q.length();
                continue;
            }
            if (!quoted && rec.startsWith(d, i)) {
                out.add(cur.toString());
                cur.setLength(0);
                i += d.length();
                continue;
            }
            cur.append(rec.charAt(i++));
        }
        out.add(cur.toString());
        return out;
    }

    // ------------------------------------------------------------------------------------------ fixed width

    private static void fixed(BankFileLayout layout, List<String> header, List<List<String>> detail,
            List<String> footer, String text, List<String> errors) {
        List<String> recs = records(layout, text, errors);
        List<List<Field>> fields = new ArrayList<>();
        List<List<String>> rows = new ArrayList<>();
        if (!header.isEmpty()) {
            fields.add(layout.header());
            rows.add(header);
        }
        for (List<String> d : detail) {
            fields.add(layout.detail());
            rows.add(d);
        }
        if (!footer.isEmpty()) {
            fields.add(layout.footer());
            rows.add(footer);
        }
        if (recs.size() != rows.size()) {
            errors.add(recs.size() + " records, expected " + rows.size());
            return;
        }
        for (int r = 0; r < rows.size(); r++) {
            List<Field> fs = fields.get(r);
            int width = fs.stream().mapToInt(Field::width).sum();
            String rec = recs.get(r);
            if (rec.length() != width) {
                errors.add("record " + (r + 1) + ": " + rec.length() + " characters, template " + width);
                continue;
            }
            int at = 0;
            List<String> actual = new ArrayList<>();
            List<String> expected = new ArrayList<>();
            for (int i = 0; i < fs.size(); i++) {
                Field f = fs.get(i);
                actual.add(rec.substring(at, at + f.width()));
                at += f.width();
                String v = BankFileRenderer.widthForm(layout, rows.get(r).get(i).replace("\r", " ")
                        .replace("\n", " "));
                if (v.length() > f.width()) {
                    v = v.substring(0, f.width());
                }
                String pad = String.valueOf(f.padChar()).repeat(f.width() - v.length());
                expected.add("RIGHT".equals(f.align()) ? pad + v : v + pad);
            }
            compare("record " + (r + 1), fs, expected, actual, errors);
        }
    }

    // ------------------------------------------------------------------------------------------ XML

    private static void xml(BankFileLayout layout, List<String> header, List<List<String>> detail,
            List<String> footer, byte[] file, List<String> errors) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setExpandEntityReferences(false);
        f.setNamespaceAware(false);
        Document doc = f.newDocumentBuilder().parse(new ByteArrayInputStream(file));
        Element root = doc.getDocumentElement();
        if (!root.getTagName().equals(layout.xmlRoot())) {
            errors.add("root element " + root.getTagName() + ", template " + layout.xmlRoot());
            return;
        }
        List<Element> recs = new ArrayList<>();
        Element head = null;
        Element foot = null;
        NodeList kids = root.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            if (kids.item(i) instanceof Element e) {
                if ("Header".equals(e.getTagName()) && head == null && recs.isEmpty()) {
                    head = e;
                } else if (e.getTagName().equals(layout.xmlRecord())) {
                    recs.add(e);
                } else if ("Footer".equals(e.getTagName())) {
                    foot = e;
                } else {
                    errors.add("element " + e.getTagName() + " is not in the template");
                }
            }
        }
        xmlRecord("Header", layout.header(), header, head, errors);
        if (recs.size() != detail.size()) {
            errors.add(recs.size() + " " + layout.xmlRecord() + " records, expected " + detail.size());
        } else {
            for (int r = 0; r < recs.size(); r++) {
                xmlRecord(layout.xmlRecord() + " " + (r + 1), layout.detail(), detail.get(r), recs.get(r), errors);
            }
        }
        xmlRecord("Footer", layout.footer(), footer, foot, errors);
    }

    private static void xmlRecord(String where, List<Field> fields, List<String> values, Element e,
            List<String> errors) {
        if (fields.isEmpty()) {
            if (e != null) {
                errors.add(where + " is not in the template");
            }
            return;
        }
        if (e == null) {
            errors.add(where + " is missing");
            return;
        }
        List<String> names = new ArrayList<>();
        List<String> actual = new ArrayList<>();
        NodeList kids = e.getChildNodes();
        for (int i = 0; i < kids.getLength(); i++) {
            Node n = kids.item(i);
            if (n instanceof Element c) {
                names.add(c.getTagName());
                actual.add(c.getTextContent());
            }
        }
        List<String> expectedNames = fields.stream().map(Field::name).toList();
        if (!names.equals(expectedNames)) {
            errors.add(where + ": elements " + names + ", template " + expectedNames);
            return;
        }
        compare(where, fields, values, actual, errors);
    }

    // ------------------------------------------------------------------------------------------ XLSX

    private static void xlsx(BankFileLayout layout, List<List<String>> rows, byte[] file, List<String> errors)
            throws Exception {
        DataFormatter fmt = new DataFormatter();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            Sheet sh = wb.getSheet(layout.sheetName());
            if (sh == null) {
                errors.add("no sheet " + layout.sheetName());
                return;
            }
            int n = sh.getPhysicalNumberOfRows();
            if (n != rows.size()) {
                errors.add(n + " rows, expected " + rows.size());
                return;
            }
            for (int r = 0; r < rows.size(); r++) {
                Row row = sh.getRow(r);
                List<String> actual = new ArrayList<>();
                for (int c = 0; row != null && c < row.getLastCellNum(); c++) {
                    actual.add(fmt.formatCellValue(row.getCell(c)));
                }
                compare("row " + (r + 1), null, rows.get(r), actual, errors);
            }
        }
    }
}
