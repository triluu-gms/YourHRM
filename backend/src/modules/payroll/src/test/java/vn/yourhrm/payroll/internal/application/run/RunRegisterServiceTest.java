package vn.yourhrm.payroll.internal.application.run;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.Amounts;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.BaseRun;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.Register;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.RegisterColumn;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.RegisterRow;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.Signature;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.SummaryRow;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.Variance;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.VarianceEmployee;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.VarianceLine;
import vn.yourhrm.payroll.internal.infra.run.RunRegisterStore.Column;

/** The register / variance rules and workbooks of US-PAY-035 without a database. */
class RunRegisterServiceTest {

    static final UUID LE = UUID.fromString("01900000-0000-7000-8000-0000000000a1");
    static final UUID OU1 = UUID.fromString("01900000-0000-7000-8000-0000000000b1");
    static final UUID OU2 = UUID.fromString("01900000-0000-7000-8000-0000000000b2");
    static final UUID CC1 = UUID.fromString("01900000-0000-7000-8000-0000000000c1");

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    static Amounts amounts(String gross, String net) {
        return new Amounts(d(gross), d(gross), d("0"), d("0"), d("0"), d("0"), d(net), d(gross));
    }

    static RegisterRow row(String no, UUID ou, UUID cc, String base, String gross, String net) {
        Map<String, BigDecimal> c = new LinkedHashMap<>();
        c.put("BASE", d(base));
        c.put("MEAL", d("730000"));
        return new RegisterRow(UUID.randomUUID(), no, "NV " + no, LE, ou, null, null, cc, null, null, "OK",
                "GROSS", c, amounts(gross, net));
    }

    @Test
    void varianceIsFlaggedAboveThePercentageOfThePreviousAmount() {
        assertThat(RunRegisterService.exceeds(d("100"), d("1000"), d("10"))).isFalse();   // exactly 10%
        assertThat(RunRegisterService.exceeds(d("101"), d("1000"), d("10"))).isTrue();
        assertThat(RunRegisterService.exceeds(d("-150"), d("1000"), d("10"))).isTrue();    // a drop counts too
        assertThat(RunRegisterService.exceeds(d("5"), null, d("10"))).isTrue();             // nothing before
        assertThat(RunRegisterService.exceeds(d("0"), d("0"), d("10"))).isFalse();
        assertThat(RunRegisterService.exceeds(d("1"), d("1000"), d("0"))).isTrue();         // 0% = every change
        assertThat(RunRegisterService.pct(d("-150"), d("1000"))).isEqualByComparingTo("-15.00");
        assertThat(RunRegisterService.pct(d("1"), d("3"))).isEqualByComparingTo("33.33");
        assertThat(RunRegisterService.pct(d("1"), null)).isNull();
    }

    @Test
    void columnsDefaultToTheRunOrderAndCanBeChosen() {
        List<Column> run = List.of(new Column("BASE", "Lương cơ bản", "EARNING"),
                new Column("MEAL", "Phụ cấp ăn trưa", "EARNING"), new Column("SI_EE", "BHXH NLĐ", "DEDUCTION"));
        assertThat(RunRegisterService.columns(run, null)).extracting(RegisterColumn::code)
                .containsExactly("BASE", "MEAL", "SI_EE");
        assertThat(RunRegisterService.columns(run, List.of(" ", ""))).hasSize(3);
        assertThat(RunRegisterService.columns(run, List.of("SI_EE", "UNKNOWN", "BASE", "SI_EE")))
                .extracting(RegisterColumn::code).containsExactly("SI_EE", "BASE");
    }

    @Test
    void summariesGroupByTheKeyWithTheUnsetGroupLast() {
        List<RegisterColumn> cols = List.of(new RegisterColumn("BASE", "Lương cơ bản", "EARNING"),
                new RegisterColumn("MEAL", "Phụ cấp ăn trưa", "EARNING"));
        List<RegisterRow> rows = List.of(row("A1", null, CC1, "10000000", "10730000", "9000000"),
                row("A2", OU1, CC1, "20000000", "20730000", "18000000"),
                row("A3", OU2, null, "5000000", "5730000", "5000000"),
                row("A4", OU1, null, "1000000", "1730000", "1500000"));
        List<SummaryRow> byOu = RunRegisterService.summarise("ORG_UNIT", rows, RegisterRow::orgUnitId, cols);
        assertThat(byOu).extracting(SummaryRow::id).containsExactly(OU1, OU2, null);
        assertThat(byOu.getFirst().headcount()).isEqualTo(2);
        assertThat(byOu.getFirst().components().get("BASE")).isEqualByComparingTo("21000000");
        assertThat(byOu.getFirst().components().get("MEAL")).isEqualByComparingTo("1460000");
        assertThat(byOu.getFirst().amounts().net()).isEqualByComparingTo("19500000");
        SummaryRow total = RunRegisterService.summarise("TOTAL", rows, r -> null, cols).getFirst();
        assertThat(total.headcount()).isEqualTo(4);
        assertThat(total.amounts().gross()).isEqualByComparingTo("38920000");
        assertThat(RunRegisterService.summarise("TOTAL", List.of(), r -> null, cols).getFirst().headcount())
                .isZero();
    }

    @Test
    void theRegisterWorkbookHasTheRowsTotalsSignatureBlockAndSummaries() throws Exception {
        List<RegisterColumn> cols = List.of(new RegisterColumn("BASE", "Lương cơ bản", "EARNING"),
                new RegisterColumn("MEAL", "Phụ cấp ăn trưa", "EARNING"));
        List<RegisterRow> rows = List.of(row("A1", OU1, CC1, "10000000", "10730000", "9000000"),
                row("A2", OU2, CC1, "20000000", "20730000", "18000000"));
        SummaryRow total = RunRegisterService.summarise("TOTAL", rows, r -> null, cols).getFirst();
        Register r = new Register(UUID.randomUUID(), "PR-2027-01-001", "REGULAR", "APPROVED",
                LocalDate.of(2027, 1, 1), LE, "Công ty TNHH A", UUID.randomUUID(), "VP", "Văn phòng", cols, rows,
                total, RunRegisterService.summarise("LEGAL_ENTITY", rows, RegisterRow::legalEntityId, cols),
                RunRegisterService.summarise("ORG_UNIT", rows, RegisterRow::orgUnitId, cols),
                RunRegisterService.summarise("COST_CENTRE", rows, RegisterRow::costCentreId, cols),
                List.of(new Signature("PREPARED", Instant.parse("2027-01-28T03:00:00Z")),
                        new Signature("CHECKED", Instant.parse("2027-01-29T03:00:00Z")),
                        new Signature("APPROVED", null)));
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(RunRegisterWorkbook.register(r, null)))) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(2);
            Sheet s = wb.getSheet("Bảng lương");
            List<String> text = text(s);
            assertThat(text.getFirst()).isEqualTo("BẢNG THANH TOÁN TIỀN LƯƠNG THÁNG 01/2027");
            assertThat(text).anyMatch(l -> l.contains("Công ty TNHH A"));
            assertThat(text).anyMatch(l -> l.startsWith("STT|Mã NV|Họ và tên|Phòng ban|Trung tâm chi phí|Trạng thái"
                    + "|Lương cơ bản|Phụ cấp ăn trưa|Tổng thu nhập"));
            assertThat(text).anyMatch(l -> l.startsWith("1|A1|NV A1|||OK|10.000.000|730.000|10.730.000|"));
            assertThat(text).anyMatch(l -> l.contains("Tổng cộng (2)||||30.000.000|1.460.000|31.460.000|"));
            assertThat(text).anyMatch(l -> l.contains("NGƯỜI LẬP BIỂU") && l.contains("NGƯỜI KIỂM TRA")
                    && l.contains("NGƯỜI PHÊ DUYỆT"));
            assertThat(text).anyMatch(l -> l.contains("Ngày 28/01/2027") && l.contains("Ngày 29/01/2027")
                    && l.contains("Ngày ..... tháng ..... năm ....."));
            assertThat(text).anyMatch(l -> l.contains("(Ký, ghi rõ họ tên)"));
            List<String> sum = text(wb.getSheet("Tổng hợp"));
            assertThat(sum).contains("Theo pháp nhân", "Theo phòng ban", "Theo trung tâm chi phí");
        }
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(RunRegisterWorkbook.register(r, "en")))) {
            assertThat(text(wb.getSheet("Register")).getFirst()).isEqualTo("PAYROLL REGISTER 01/2027");
            assertThat(wb.getSheet("Summary")).isNotNull();
        }
    }

    @Test
    void theVarianceWorkbookListsEmployeesAndChangedComponents() throws Exception {
        UUID e1 = UUID.randomUUID();
        Variance v = new Variance(UUID.randomUUID(), "PR-2027-02-001", LocalDate.of(2027, 2, 1),
                new BaseRun(UUID.randomUUID(), "PR-2027-01-001", LocalDate.of(2027, 1, 1), "CLOSED"), d("10"), 1, 1,
                List.of(new VarianceEmployee(e1, "A1", "NV A1", "CHANGED", d("10000000"), d("12000000"),
                        d("9000000"), d("10800000"), d("1800000"), d("20.00"), true)),
                List.of(new VarianceLine(e1, "A1", "NV A1", "BASE", "Lương cơ bản", d("10000000"), d("12000000"),
                        d("2000000"), d("20.00"), "CHANGED", true)));
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(RunRegisterWorkbook.variance(v, null)))) {
            List<String> emp = text(wb.getSheetAt(0));
            assertThat(emp).anyMatch(l -> l.contains("So với kỳ chạy PR-2027-01-001 (01/2027)"));
            assertThat(emp).anyMatch(l -> l.contains("Ngưỡng tô sáng: 10%"));
            assertThat(emp).contains("A1|NV A1|Thay đổi|10.000.000|12.000.000|9.000.000|10.800.000|1.800.000|20%");
            assertThat(text(wb.getSheetAt(1)))
                    .contains("A1|NV A1|BASE|Lương cơ bản|Thay đổi|10.000.000|12.000.000|2.000.000|20%");
            // a flagged row is highlighted
            assertThat(wb.getSheetAt(0).getRow(5).getCell(7).getCellStyle().getFillForegroundColor())
                    .isEqualTo(IndexedColors.LIGHT_YELLOW.getIndex());
        }
    }

    static List<String> text(Sheet s) {
        DataFormatter f = new DataFormatter();
        List<String> out = new ArrayList<>();
        for (Row r : s) {
            StringBuilder sb = new StringBuilder();
            for (int c = 0; c < r.getLastCellNum(); c++) {
                if (c > 0) {
                    sb.append('|');
                }
                sb.append(r.getCell(c) == null ? "" : f.formatCellValue(r.getCell(c)));
            }
            out.add(sb.toString());
        }
        return out;
    }
}
