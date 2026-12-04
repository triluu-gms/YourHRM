package vn.yourhrm.payroll.internal.application.bankfile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.application.bankfile.BankFileRenderer.RenderedFile;
import vn.yourhrm.payroll.internal.domain.bankfile.BankAccountMask;
import vn.yourhrm.payroll.internal.domain.bankfile.BankFileData;
import vn.yourhrm.payroll.internal.domain.bankfile.BankFileLayout;
import vn.yourhrm.shared.common.error.ApiException;

/** US-PAY-099: CSV / fixed-width / XLSX / XML bank files on the sample data, padding, encodings and diacritics. */
class BankFileRendererTest {

    static Map<String, Object> f(String name, String source, Object... more) {
        java.util.LinkedHashMap<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("name", name);
        m.put("source", source);
        for (int i = 0; i < more.length; i += 2) {
            m.put((String) more[i], more[i + 1]);
        }
        return m;
    }

    static String text(RenderedFile r, Charset cs) {
        return new String(r.content(), cs);
    }

    static final BankFileData SAMPLE = BankFileTemplateService.sample();

    @Test
    void csvWithQuotingColumnHeaderAndDiacritics() {
        BankFileLayout l = BankFileLayout.of("CSV", "UTF-8", Map.of("detail", List.of(f("STT", "LINE_NO"),
                f("Ten", "PAYEE_NAME"), f("SoTK", "ACCOUNT_NO"), f("SoTien", "AMOUNT"),
                f("NoiDung", "DESCRIPTION"), f("Ngay", "PAYMENT_DATE", "format", "dd/MM/yyyy")),
                "footer", List.of(f("Tong", "TOTAL_AMOUNT"), f("SoDong", "LINE_COUNT"))));
        RenderedFile r = BankFileRenderer.render(l, SAMPLE);
        assertThat(text(r, StandardCharsets.UTF_8)).isEqualTo("""
                STT,Ten,SoTK,SoTien,NoiDung,Ngay\r
                1,Nguyễn Thị Ánh Tuyết,1903456789012,18450000,Lương tháng 01/2027,05/02/2027\r
                2,Đặng Văn Đức,0071000123456,9720500,Lương tháng 01/2027,05/02/2027\r
                28170500,2\r
                """);
        assertThat(r.lineCount()).isEqualTo(2);
        assertThat(r.total()).isEqualByComparingTo("28170500");
        assertThat(r.contentType()).isEqualTo("text/csv");

        BankFileLayout semicolon = BankFileLayout.of("CSV", "UTF-8-BOM", Map.of("delimiter", ";", "diacritics",
                false, "upperCase", true, "columnHeader", false, "lineEnding", "LF", "amountScale", 2,
                "decimalSeparator", ",", "detail", List.of(f("Ten", "PAYEE_NAME"), f("SoTien", "AMOUNT"),
                        f("GhiChu", "CONSTANT", "value", "a;b"))));
        RenderedFile s = BankFileRenderer.render(semicolon, SAMPLE);
        assertThat(s.content()[0]).isEqualTo((byte) 0xEF);
        assertThat(new String(s.content(), 3, s.content().length - 3, StandardCharsets.UTF_8)).isEqualTo("""
                NGUYEN THI ANH TUYET;18450000,00;"A;B"
                DANG VAN DUC;9720500,00;"A;B"
                """);
    }

    @Test
    void fixedWidthPadsTruncatesTextAndNeverAnAccount() {
        BankFileLayout l = BankFileLayout.of("FIXED_WIDTH", "US-ASCII", Map.of("diacritics", false, "lineEnding", "LF",
                "header", List.of(f("H", "CONSTANT", "value", "H", "width", 1), f("Payer", "PAYER_ACCOUNT_NO",
                        "width", 15), f("Date", "PAYMENT_DATE", "width", 8)),
                "detail", List.of(f("D", "CONSTANT", "value", "D", "width", 1), f("Acc", "ACCOUNT_NO", "width", 14),
                        f("Name", "PAYEE_NAME", "width", 12), f("Amt", "AMOUNT", "width", 12)),
                "footer", List.of(f("T", "CONSTANT", "value", "T", "width", 1), f("N", "LINE_COUNT", "width", 5),
                        f("Sum", "TOTAL_AMOUNT", "width", 15))));
        RenderedFile r = BankFileRenderer.render(l, SAMPLE);
        assertThat(text(r, StandardCharsets.US_ASCII)).isEqualTo("""
                H0011004455667  20270205
                D1903456789012 Nguyen Thi A000018450000
                D0071000123456 Dang Van Duc000009720500
                T00002000000028170500
                """);
        assertThat(r.contentType()).isEqualTo("text/plain");

        BankFileLayout narrow = BankFileLayout.of("FIXED_WIDTH", "UTF-8", Map.of("detail", List.of(f("Acc",
                "ACCOUNT_NO", "width", 10))));
        assertThatThrownBy(() -> BankFileRenderer.render(narrow, SAMPLE)).isInstanceOf(ApiException.class)
                .hasMessageContaining("does not fit");
    }

    @Test
    void xmlIsEscapedAndXlsxKeepsAccountsAsText() throws Exception {
        BankFileLayout xml = BankFileLayout.of("XML", "UTF-8", Map.of("lineEnding", "LF", "xmlRoot", "Batch",
                "xmlRecord", "Txn", "header", List.of(f("Ref", "FILE_REFERENCE")), "detail", List.of(f("Acc",
                        "ACCOUNT_NO"), f("Name", "PAYEE_NAME"), f("Note", "CONSTANT", "value", "A&B <x>"))));
        String x = text(BankFileRenderer.render(xml, SAMPLE), StandardCharsets.UTF_8);
        assertThat(x).startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<Batch>\n  <Header>\n"
                + "    <Ref>PR-2027-01</Ref>\n  </Header>\n  <Txn>\n    <Acc>1903456789012</Acc>\n"
                + "    <Name>Nguyễn Thị Ánh Tuyết</Name>\n    <Note>A&amp;B &lt;x&gt;</Note>\n  </Txn>\n");
        assertThat(x).endsWith("</Batch>\n");

        BankFileLayout xlsx = BankFileLayout.of("XLSX", null, Map.of("detail", List.of(f("So TK", "ACCOUNT_NO"),
                f("So tien", "AMOUNT"))));
        RenderedFile r = BankFileRenderer.render(xlsx, SAMPLE);
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(r.content()))) {
            Sheet s = wb.getSheet("Payments");
            assertThat(s.getRow(0).getCell(0).getStringCellValue()).isEqualTo("So TK");
            assertThat(s.getRow(2).getCell(0).getStringCellValue()).isEqualTo("0071000123456");
            assertThat(s.getRow(2).getCell(1).getStringCellValue()).isEqualTo("9720500");
        }
    }

    @Test
    void encodingsAndInvalidLayouts() {
        BankFileLayout cp1258 = BankFileLayout.of("CSV", "WINDOWS-1258", Map.of("columnHeader", false, "detail",
                List.of(f("Ten", "PAYEE_NAME"))));
        String back = java.text.Normalizer.normalize(text(BankFileRenderer.render(cp1258, SAMPLE),
                Charset.forName("windows-1258")), java.text.Normalizer.Form.NFC);
        assertThat(back).startsWith("Nguyễn Thị Ánh Tuyết\r\n");

        assertThatThrownBy(() -> BankFileLayout.of("CSV", "US-ASCII", Map.of("detail", List.of(f("Ten",
                "PAYEE_NAME"))))).isInstanceOf(ApiException.class).hasMessageContaining("diacritics");
        assertThatThrownBy(() -> BankFileLayout.of("FIXED_WIDTH", "UTF-8", Map.of("detail", List.of(f("Ten",
                "PAYEE_NAME"))))).hasMessageContaining("width");
        assertThatThrownBy(() -> BankFileLayout.of("CSV", "UTF-8", Map.of("detail", List.of(f("X",
                "PAYER_NAME"))))).hasMessageContaining("source");
        assertThatThrownBy(() -> BankFileLayout.of("PDF", "UTF-8", Map.of())).hasMessageContaining("format");
        BankFileData fraction = new BankFileData("1", "P", "VCB", SAMPLE.paymentDate(), null, null, List.of(
                new BankFileData.Line(1, null, "A", "123", "VCB", null, new BigDecimal("10.5"), null, "SAME_BANK",
                        null)));
        assertThatThrownBy(() -> BankFileRenderer.render(BankFileLayout.of("CSV", "UTF-8", Map.of("detail",
                List.of(f("A", "AMOUNT")))), fraction)).hasMessageContaining("decimals");
    }

    @Test
    void accountNumbersAreMaskedOutsideTheFile() {
        assertThat(BankAccountMask.mask("1903456789012")).isEqualTo("****9012");
        assertThat(SAMPLE.toString()).doesNotContain("0011004455667");
        assertThat(SAMPLE.lines().getFirst().toString()).doesNotContain("1903456789012").contains("****9012");
    }

    @Test
    void cp1258FixedWidthRecordsKeepTheTemplateWidthInBytes() {
        // US-PAY-121: a toned letter is two bytes in CP1258 (base + tone mark); widths are counted on that form
        BankFileLayout l = BankFileLayout.of("FIXED_WIDTH", "WINDOWS-1258", Map.of("lineEnding", "LF",
                "detail", List.of(f("Acc", "ACCOUNT_NO", "width", 14), f("Name", "PAYEE_NAME", "width", 30),
                        f("Amt", "AMOUNT", "width", 12, "align", "RIGHT", "padChar", "0"))));
        RenderedFile r = BankFileRenderer.render(l, SAMPLE);
        String[] recs = new String(r.content(), Charset.forName("windows-1258")).split("\n");
        assertThat(recs).hasSize(2).allSatisfy(rec -> assertThat(rec).hasSize(56));
        assertThat(java.text.Normalizer.normalize(recs[0], java.text.Normalizer.Form.NFC))
                .startsWith("1903456789012 Nguyễn Thị Ánh Tuyết");
    }

    @Test
    void aFileThatDoesNotReadBackAsItsTemplateIsReported() {
        BankFileLayout l = BankFileLayout.of("CSV", "UTF-8", Map.of("columnHeader", false, "detail", List.of(
                f("Acc", "ACCOUNT_NO"), f("Amt", "AMOUNT"))));
        List<List<String>> detail = List.of(List.of("1903456789012", "18450000"), List.of("0071000123456", "9720500"));
        assertThat(BankFileConformance.check(l, List.of(), detail, List.of(),
                "1903456789012,18450000\r\n0071000123456,9720500\r\n".getBytes(StandardCharsets.UTF_8))).isEmpty();
        assertThat(BankFileConformance.check(l, List.of(), detail, List.of(),
                "1903456789012,18450000\r\n0071000123456,972050\r\n".getBytes(StandardCharsets.UTF_8)))
                .containsExactly("record 2 field #2: the value read back differs from the value rendered");
        assertThat(BankFileConformance.check(l, List.of(), detail, List.of(),
                "1903456789012,18450000,x\r\n".getBytes(StandardCharsets.UTF_8))).containsExactly(
                "1 records, expected 2");
        BankFileLayout fixed = BankFileLayout.of("FIXED_WIDTH", "US-ASCII", Map.of("diacritics", false, "lineEnding",
                "LF", "detail", List.of(f("Acc", "ACCOUNT_NO", "width", 14))));
        assertThat(BankFileConformance.check(fixed, List.of(), List.of(List.of("1903456789012")), List.of(),
                "1903456789012\n".getBytes(StandardCharsets.US_ASCII))).containsExactly(
                "record 1: 13 characters, template 14");
    }
}
