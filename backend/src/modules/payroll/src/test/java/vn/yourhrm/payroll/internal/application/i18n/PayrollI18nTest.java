package vn.yourhrm.payroll.internal.application.i18n;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.i18n.VietnameseText;
import vn.yourhrm.payroll.internal.domain.i18n.VndFormat;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** US-PAY-114 (NFR-PAY-011): VND formatting, the diacritics rule and the vi/en labels. */
class PayrollI18nTest {

    @Test
    void vndUsesDotThousandsAndNoDecimals() {
        assertThat(VndFormat.format(new BigDecimal("18450000"))).isEqualTo("18.450.000");
        assertThat(VndFormat.format(new BigDecimal("18450000.00"))).isEqualTo("18.450.000");
        assertThat(VndFormat.format(new BigDecimal("999"))).isEqualTo("999");
        assertThat(VndFormat.format(new BigDecimal("1000"))).isEqualTo("1.000");
        assertThat(VndFormat.format(new BigDecimal("1234567890123"))).isEqualTo("1.234.567.890.123");
        assertThat(VndFormat.format(new BigDecimal("-1500"))).isEqualTo("-1.500");
        assertThat(VndFormat.format(new BigDecimal("2499.5"))).isEqualTo("2.500");
        assertThat(VndFormat.format(new BigDecimal("0.4"))).isEqualTo("0");
        assertThat(VndFormat.format(BigDecimal.ZERO)).isEqualTo("0");
        assertThat(VndFormat.format(null)).isEmpty();
        assertThat(VndFormat.withCurrency(new BigDecimal("5000000"), "vi")).isEqualTo("5.000.000 ₫");
        assertThat(VndFormat.withCurrency(new BigDecimal("5000000"), "en")).isEqualTo("5.000.000 VND");
    }

    @Test
    void diacriticsAreKeptOrStrippedPerOutput() {
        assertThat(VietnameseText.strip("Nguyễn Văn Đức")).isEqualTo("Nguyen Van Duc");
        assertThat(VietnameseText.strip("Lương tháng 01/2027 – Trần Thị Ánh")).isEqualTo(
                "Luong thang 01/2027 – Tran Thi Anh");
        assertThat(VietnameseText.strip("ỨNG LƯƠNG đợt 2")).isEqualTo("UNG LUONG dot 2");
        assertThat(VietnameseText.forOutput("Đức", true)).isEqualTo("Đức");
        assertThat(VietnameseText.forOutput("Đức", false)).isEqualTo("Duc");
        assertThat(VietnameseText.strip(null)).isNull();
    }

    @Test
    void everyLabelHasVietnameseAndEnglish() {
        for (Map.Entry<String, String[]> e : PayrollLabels.raw().entrySet()) {
            assertThat(e.getValue()).as(e.getKey()).hasSize(2);
            assertThat(e.getValue()[0]).as(e.getKey() + " vi").isNotBlank();
            assertThat(e.getValue()[1]).as(e.getKey() + " en").isNotBlank();
        }
        assertThat(PayrollLabels.all("en")).containsEntry("run.status.APPROVED", "Approved");
        assertThat(PayrollLabels.all("vi")).containsEntry("run.status.APPROVED", "Đã duyệt");
        assertThat(PayrollLabels.glColumns("vi")).hasSize(PayrollLabels.GL_COLUMNS.size()).startsWith("Số bút toán");
        assertThat(PayrollLabels.bankDescription(LocalDate.of(2027, 1, 1), "vi")).isEqualTo("Lương tháng 01/2027");
        assertThat(PayrollLabels.bankDescription(LocalDate.of(2027, 1, 1), "en")).isEqualTo("Salary for 01/2027");
        assertThat(PayrollLabels.label("unknown.key", "en")).isEqualTo("unknown.key");
    }

    @Test
    void languageIsAskedThenUserThenVietnamese() {
        PayrollLabels labels = new PayrollLabels();
        assertThat(labels.language(null)).isEqualTo("vi");
        assertThat(labels.language("en-US")).isEqualTo("en");
        assertThat(labels.language("fr")).isEqualTo("vi");
        TenantContext.runWith(new TenantContext(java.util.UUID.randomUUID(), null, null, "r", "en"), () -> {
            assertThat(labels.language(null)).isEqualTo("en");
            assertThat(labels.language("vi")).isEqualTo("vi");
        });
    }
}
