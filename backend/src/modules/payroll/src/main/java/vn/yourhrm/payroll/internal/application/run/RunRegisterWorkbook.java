package vn.yourhrm.payroll.internal.application.run;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.Amounts;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.Register;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.RegisterColumn;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.RegisterRow;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.Signature;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.SummaryRow;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.Variance;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.VarianceEmployee;
import vn.yourhrm.payroll.internal.application.run.RunRegisterService.VarianceLine;
import vn.yourhrm.payroll.internal.domain.i18n.VndFormat;

/**
 * The Excel files of the payroll register and the variance report (US-PAY-035). Amounts are VND text for people
 * ({@code 18.450.000}, US-PAY-114): computed with {@code BigDecimal}, never floating point (NFR-PAY-002). Vietnamese by
 * default, English with {@code lang=en}. Deterministic for the same data.
 */
final class RunRegisterWorkbook {

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");

    private RunRegisterWorkbook() {
    }

    private record Text(boolean en) {
        String t(String vi, String english) {
            return en ? english : vi;
        }
    }

    private record Styles(CellStyle title, CellStyle head, CellStyle bold, CellStyle amount, CellStyle boldAmount,
            CellStyle flag, CellStyle center, CellStyle italicCenter) {
    }

    // ================================================================================================ register

    static byte[] register(Register r, String lang) {
        Text x = new Text("en".equalsIgnoreCase(lang));
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Styles st = styles(wb);
            Sheet s = wb.createSheet(x.t("Bảng lương", "Register"));
            List<String> head = new ArrayList<>(List.of(x.t("STT", "No."), x.t("Mã NV", "Employee no."),
                    x.t("Họ và tên", "Full name"), x.t("Phòng ban", "Department"),
                    x.t("Trung tâm chi phí", "Cost centre"), x.t("Trạng thái", "Status")));
            r.columns().forEach(c -> head.add(c.name() == null ? c.code() : c.name()));
            head.addAll(amountHeads(x));

            int n = 0;
            cell(s, n++, 0, x.t("BẢNG THANH TOÁN TIỀN LƯƠNG THÁNG ", "PAYROLL REGISTER ")
                    + MONTH.format(r.periodMonth()), st.title());
            cell(s, n++, 0, x.t("Pháp nhân: ", "Legal entity: ") + nn(r.legalEntityName()), null);
            cell(s, n++, 0, x.t("Nhóm trả lương: ", "Pay group: ") + nn(r.payGroupCode())
                    + (r.payGroupName() == null ? "" : " - " + r.payGroupName()), null);
            cell(s, n++, 0, x.t("Kỳ chạy: ", "Run: ") + r.runNo() + " (" + r.runType() + ", " + r.status() + ")",
                    null);
            n++;
            headRow(s, n++, head, st);
            int no = 1;
            for (RegisterRow row : r.rows()) {
                Row xr = s.createRow(n++);
                int c = 0;
                xr.createCell(c++).setCellValue(String.valueOf(no++));
                xr.createCell(c++).setCellValue(nn(row.employeeNo()));
                xr.createCell(c++).setCellValue(nn(row.fullName()));
                xr.createCell(c++).setCellValue(label(row.orgUnitCode(), row.orgUnitName()));
                xr.createCell(c++).setCellValue(label(row.costCentreCode(), row.costCentreName()));
                xr.createCell(c++).setCellValue(nn(row.status()));
                for (RegisterColumn col : r.columns()) {
                    amount(xr, c++, row.components().get(col.code()), st.amount());
                }
                amounts(xr, c, row.amounts(), st.amount());
            }
            Row total = s.createRow(n++);
            cell(total, 2, x.t("Tổng cộng", "Total") + " (" + r.total().headcount() + ")", st.bold());
            int c = 6;
            for (RegisterColumn col : r.columns()) {
                amount(total, c++, r.total().components().get(col.code()), st.boldAmount());
            }
            amounts(total, c, r.total().amounts(), st.boldAmount());

            signatureBlock(s, n + 1, head.size(), r.signatures(), x, st);
            widths(s, head.size());

            Sheet sum = wb.createSheet(x.t("Tổng hợp", "Summary"));
            int m = 0;
            cell(sum, m++, 0, x.t("TỔNG HỢP BẢNG LƯƠNG THÁNG ", "PAYROLL SUMMARY ") + MONTH.format(r.periodMonth())
                    + " - " + r.runNo(), st.title());
            m++;
            m = summary(sum, m, x.t("Theo pháp nhân", "By legal entity"), r.byLegalEntity(), r.columns(), x, st);
            m = summary(sum, m + 1, x.t("Theo phòng ban", "By department"), r.byOrgUnit(), r.columns(), x, st);
            summary(sum, m + 1, x.t("Theo trung tâm chi phí", "By cost centre"), r.byCostCentre(), r.columns(), x,
                    st);
            widths(sum, 3 + r.columns().size() + 8);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static int summary(Sheet s, int n, String title, List<SummaryRow> rows, List<RegisterColumn> columns,
            Text x, Styles st) {
        cell(s, n++, 0, title, st.bold());
        List<String> head = new ArrayList<>(List.of(x.t("Mã", "Code"), x.t("Tên", "Name"),
                x.t("Số người", "Headcount")));
        columns.forEach(c -> head.add(c.name() == null ? c.code() : c.name()));
        head.addAll(amountHeads(x));
        headRow(s, n++, head, st);
        int count = 0;
        Amounts sum = Amounts.ZERO;
        for (SummaryRow r : rows) {
            Row xr = s.createRow(n++);
            xr.createCell(0).setCellValue(r.id() == null ? x.t("(Chưa xác định)", "(Not set)") : nn(r.code()));
            xr.createCell(1).setCellValue(r.id() == null ? "" : r.name() == null ? r.id().toString() : r.name());
            xr.createCell(2).setCellValue(String.valueOf(r.headcount()));
            int c = 3;
            for (RegisterColumn col : columns) {
                amount(xr, c++, r.components().get(col.code()), st.amount());
            }
            amounts(xr, c, r.amounts(), st.amount());
            count += r.headcount();
            sum = sum.plus(r.amounts());
        }
        Row t = s.createRow(n++);
        cell(t, 1, x.t("Tổng cộng", "Total"), st.bold());
        cell(t, 2, String.valueOf(count), st.bold());
        amounts(t, 3 + columns.size(), sum, st.boldAmount());
        return n;
    }

    private static void signatureBlock(Sheet s, int n, int width, List<Signature> signatures, Text x, Styles st) {
        int[] at = {1, Math.max(2, width / 2 - 1), Math.max(3, width - 3)};
        String[] roles = {x.t("NGƯỜI LẬP BIỂU", "PREPARED BY"), x.t("NGƯỜI KIỂM TRA", "CHECKED BY"),
            x.t("NGƯỜI PHÊ DUYỆT", "APPROVED BY")};
        Row dates = s.createRow(n);
        Row titles = s.createRow(n + 1);
        Row hint = s.createRow(n + 2);
        for (int i = 0; i < roles.length; i++) {
            Instant when = i < signatures.size() ? signatures.get(i).at() : null;
            cell(dates, at[i], when == null ? x.t("Ngày ..... tháng ..... năm .....", "Date: ..................")
                    : x.t("Ngày ", "Date: ") + DATE.format(when.atZone(VN)), st.italicCenter());
            cell(titles, at[i], roles[i], st.center());
            cell(hint, at[i], x.t("(Ký, ghi rõ họ tên)", "(Signature and full name)"), st.italicCenter());
        }
    }

    // ================================================================================================ variance

    static byte[] variance(Variance v, String lang) {
        Text x = new Text("en".equalsIgnoreCase(lang));
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Styles st = styles(wb);
            Sheet s = wb.createSheet(x.t("Chênh lệch nhân viên", "By employee"));
            int n = 0;
            cell(s, n++, 0, x.t("BÁO CÁO CHÊNH LỆCH BẢNG LƯƠNG THÁNG ", "PAYROLL VARIANCE REPORT ")
                    + MONTH.format(v.periodMonth()) + " - " + v.runNo(), st.title());
            cell(s, n++, 0, v.previous() == null
                    ? x.t("Không có kỳ chạy đã duyệt trước đó của nhóm trả lương", "No previous approved run of the pay group")
                    : x.t("So với kỳ chạy ", "Compared with run ") + v.previous().runNo() + " ("
                            + MONTH.format(v.previous().periodMonth()) + ")", null);
            cell(s, n++, 0, x.t("Ngưỡng tô sáng: ", "Highlight threshold: ")
                    + v.thresholdPct().stripTrailingZeros().toPlainString() + "%", null);
            n++;
            headRow(s, n++, List.of(x.t("Mã NV", "Employee no."), x.t("Họ và tên", "Full name"),
                    x.t("Biến động", "Change"), x.t("Tổng thu nhập kỳ trước", "Previous gross"),
                    x.t("Tổng thu nhập kỳ này", "Current gross"), x.t("Thực nhận kỳ trước", "Previous net"),
                    x.t("Thực nhận kỳ này", "Current net"), x.t("Chênh lệch", "Difference"), "%"), st);
            for (VarianceEmployee e : v.employees()) {
                Row r = s.createRow(n++);
                CellStyle a = e.flagged() ? st.flag() : st.amount();
                cell(r, 0, nn(e.employeeNo()), e.flagged() ? st.flag() : null);
                cell(r, 1, nn(e.fullName()), e.flagged() ? st.flag() : null);
                cell(r, 2, change(e.change(), x), e.flagged() ? st.flag() : null);
                amount(r, 3, e.previousGross(), a);
                amount(r, 4, e.currentGross(), a);
                amount(r, 5, e.previousNet(), a);
                amount(r, 6, e.currentNet(), a);
                amount(r, 7, e.deltaNet(), a);
                cell(r, 8, pct(e.deltaNetPct()), a);
            }
            widths(s, 9);

            Sheet l = wb.createSheet(x.t("Chênh lệch khoản lương", "By component"));
            int m = 0;
            headRow(l, m++, List.of(x.t("Mã NV", "Employee no."), x.t("Họ và tên", "Full name"),
                    x.t("Mã khoản", "Component"), x.t("Tên khoản", "Name"), x.t("Biến động", "Change"),
                    x.t("Kỳ trước", "Previous"), x.t("Kỳ này", "Current"), x.t("Chênh lệch", "Difference"), "%"),
                    st);
            for (VarianceLine e : v.lines()) {
                Row r = l.createRow(m++);
                CellStyle a = e.flagged() ? st.flag() : st.amount();
                CellStyle t = e.flagged() ? st.flag() : null;
                cell(r, 0, nn(e.employeeNo()), t);
                cell(r, 1, nn(e.fullName()), t);
                cell(r, 2, e.componentCode(), t);
                cell(r, 3, nn(e.componentName()), t);
                cell(r, 4, change(e.change(), x), t);
                amount(r, 5, e.previous(), a);
                amount(r, 6, e.current(), a);
                amount(r, 7, e.delta(), a);
                cell(r, 8, pct(e.deltaPct()), a);
            }
            widths(l, 9);
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String change(String code, Text x) {
        return switch (code) {
            case "NEW" -> x.t("Mới", "New");
            case "LEFT" -> x.t("Không còn trong kỳ này", "Left");
            case "REMOVED" -> x.t("Bỏ", "Removed");
            case "CHANGED" -> x.t("Thay đổi", "Changed");
            case "UNCHANGED" -> x.t("Không đổi", "Unchanged");
            default -> code;
        };
    }

    // ================================================================================================ cells

    private static List<String> amountHeads(Text x) {
        return List.of(x.t("Tổng thu nhập", "Gross"), x.t("Thu nhập chịu thuế", "Taxable income"),
                x.t("BH bắt buộc NLĐ", "Employee insurance"), x.t("Thuế TNCN", "PIT"),
                x.t("Khấu trừ khác", "Other deductions"), x.t("Thực nhận", "Net pay"),
                x.t("BH bắt buộc NSDLĐ", "Employer insurance"), x.t("Tổng chi phí", "Employer cost"));
    }

    private static int amounts(Row r, int c, Amounts a, CellStyle style) {
        BigDecimal[] values = {a.gross(), a.taxable(), a.siEmployee(), a.pit(), a.deductions(), a.net(),
            a.siEmployer(), a.employerCost()};
        for (BigDecimal v : values) {
            amount(r, c++, v, style);
        }
        return c;
    }

    private static void amount(Row r, int c, BigDecimal v, CellStyle style) {
        cell(r, c, VndFormat.format(v), style);
    }

    private static String pct(BigDecimal p) {
        return p == null ? "" : p.stripTrailingZeros().toPlainString() + "%";
    }

    private static void headRow(Sheet s, int n, List<String> head, Styles st) {
        Row h = s.createRow(n);
        for (int i = 0; i < head.size(); i++) {
            cell(h, i, head.get(i), st.head());
        }
    }

    private static void cell(Sheet s, int row, int col, String v, CellStyle style) {
        Row r = s.getRow(row) == null ? s.createRow(row) : s.getRow(row);
        cell(r, col, v, style);
    }

    private static void cell(Row r, int col, String v, CellStyle style) {
        var c = r.createCell(col);
        c.setCellValue(v);
        if (style != null) {
            c.setCellStyle(style);
        }
    }

    private static void widths(Sheet s, int columns) {
        for (int i = 0; i < columns; i++) {
            s.setColumnWidth(i, i == 0 ? 8 * 256 : i == 2 ? 28 * 256 : 18 * 256);
        }
    }

    private static String nn(String v) {
        return v == null ? "" : v;
    }

    private static String label(String code, String name) {
        if (code == null && name == null) {
            return "";
        }
        return code == null ? name : name == null ? code : code + " - " + name;
    }

    private static Styles styles(XSSFWorkbook wb) {
        Font boldFont = wb.createFont();
        boldFont.setBold(true);
        Font titleFont = wb.createFont();
        titleFont.setBold(true);
        titleFont.setFontHeightInPoints((short) 14);
        Font italic = wb.createFont();
        italic.setItalic(true);

        CellStyle title = wb.createCellStyle();
        title.setFont(titleFont);
        CellStyle head = wb.createCellStyle();
        head.setFont(boldFont);
        head.setWrapText(true);
        head.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        head.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        CellStyle bold = wb.createCellStyle();
        bold.setFont(boldFont);
        CellStyle amount = wb.createCellStyle();
        amount.setAlignment(HorizontalAlignment.RIGHT);
        CellStyle boldAmount = wb.createCellStyle();
        boldAmount.setAlignment(HorizontalAlignment.RIGHT);
        boldAmount.setFont(boldFont);
        CellStyle flag = wb.createCellStyle();
        flag.setAlignment(HorizontalAlignment.RIGHT);
        flag.setFillForegroundColor(IndexedColors.LIGHT_YELLOW.getIndex());
        flag.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        CellStyle center = wb.createCellStyle();
        center.setAlignment(HorizontalAlignment.CENTER);
        center.setFont(boldFont);
        CellStyle italicCenter = wb.createCellStyle();
        italicCenter.setAlignment(HorizontalAlignment.CENTER);
        italicCenter.setFont(italic);
        return new Styles(title, head, bold, amount, boldAmount, flag, center, italicCenter);
    }
}
