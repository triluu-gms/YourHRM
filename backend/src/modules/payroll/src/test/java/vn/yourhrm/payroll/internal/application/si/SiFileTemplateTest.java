package vn.yourhrm.payroll.internal.application.si;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.Map;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.common.error.ApiException;

/** US-PAY-121: a VSS declaration file is checked against the template of its form version. */
class SiFileTemplateTest {

    static byte[] file(String formCell, List<String> titles, List<List<String>> rows) throws Exception {
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sh = wb.createSheet("D02_LT");
            Row meta = sh.createRow(0);
            meta.createCell(4).setCellValue("Mẫu");
            meta.createCell(5).setCellValue(formCell);
            Row h = sh.createRow(2);
            for (int i = 0; i < titles.size(); i++) {
                h.createCell(i).setCellValue(titles.get(i));
            }
            int r = 3;
            for (List<String> values : rows) {
                Row row = sh.createRow(r++);
                for (int i = 0; i < values.size(); i++) {
                    if (!values.get(i).isEmpty()) {
                        row.createCell(i).setCellValue(values.get(i));
                    }
                }
            }
            wb.write(out);
            return out.toByteArray();
        }
    }

    static final List<String> TITLES = SiFileTemplate.DEFAULT.columns().stream().map(SiFileTemplate.Column::title)
            .toList();

    static List<String> line(String no, String si, String plan, String from, String types) {
        return List.of(no, "Nguyễn Văn A", si, "1990-05-01", "M", "VN", "", "", "", plan, from, "", "", "20000000",
                types, "HIRE");
    }

    @Test
    void theGeneratedLayoutMatchesTheBuiltInTemplate() throws Exception {
        byte[] ok = file("D02_LT 1.0", TITLES, List.of(line("1", "0123456789", "TM", "2027-01", "SI,HI,UI"),
                line("2", "", "GH", "2027-02", "SI,HI,UI,OA_OD")));
        assertThat(SiFileTemplate.check(ok, SiFileTemplate.DEFAULT, "D02_LT", "1.0")).isEmpty();
    }

    @Test
    void differencesAreListedWithoutTheValues() throws Exception {
        List<String> titles = new java.util.ArrayList<>(TITLES);
        titles.set(9, "Phuong an");
        byte[] bad = file("D02_LT 1.1", titles, List.of(line("1", "12345", "", "01/2027", "SI,XX")));
        assertThat(SiFileTemplate.check(bad, SiFileTemplate.DEFAULT, "D02_LT", "1.0")).containsExactly(
                "row 1: the form cell does not name D02_LT 1.0",
                "row 3 column 10: title 'Phuong an', template 'Phương án'",
                "row 4 column 'Mã số BHXH': does not match the template format",
                "row 4 column 'Phương án': required",
                "row 4 column 'Từ tháng': does not match the template format",
                "row 4 column 'Loại bảo hiểm': does not match the template format");
    }

    @Test
    void aTemplateFromTheLegalPackIsBoundToItsFormVersion() throws Exception {
        SiFileTemplate.Template t = SiFileTemplate.parse(Map.of("version", "2.0", "headerRow", 3, "columns",
                List.of("STT", Map.of("title", "Họ và tên", "required", true))));
        assertThat(t.columns()).hasSize(2);
        byte[] f = file("D02_LT 1.0", List.of("STT", "Họ và tên"), List.of(List.of("1", "")));
        assertThat(SiFileTemplate.check(f, t, "D02_LT", "1.0")).containsExactly(
                "the template is for form version 2.0, the declaration uses 1.0");
        byte[] g = file("D02_LT 2.0", List.of("STT", "Họ và tên"), List.of(List.of("1", "")));
        assertThat(SiFileTemplate.check(g, t, "D02_LT", "2.0")).containsExactly(
                "row 4 column 'Họ và tên': required");
        assertThat(SiFileTemplate.parse(null)).isSameAs(SiFileTemplate.DEFAULT);
        assertThatThrownBy(() -> SiFileTemplate.parse(Map.of("columns", List.of())))
                .isInstanceOf(ApiException.class).hasMessageContaining("file template");
        assertThatThrownBy(() -> SiFileTemplate.parse(Map.of("columns", List.of(Map.of("title", "X", "pattern",
                "(")))) ).hasMessageContaining("regular expression");
    }
}
