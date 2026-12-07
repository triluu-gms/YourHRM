package vn.yourhrm.payroll.internal.application.pit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.common.error.ApiException;

class PitCertificateXmlTest {

    static PitCertificateXml.Data data(String recipientTaxCode, String replaces) {
        return new PitCertificateXml.Data("CTT56", "AB/2027/E", PitCertificateXml.number(12),
                LocalDate.of(2028, 1, 15), "Công ty TNHH Ví Dụ", "0101234567", "Nguyễn Văn An", recipientTaxCode,
                "001090012345", "VN", false, "SALARY", LocalDate.of(2027, 1, 1), LocalDate.of(2027, 12, 1), 2027,
                new BigDecimal("240000000.0000"), new BigDecimal("25200000"), new BigDecimal("7800000"),
                replaces == null ? null : "AB/2027/E", replaces);
    }

    @Test
    void aCertificateMatchesTheSchema() {
        byte[] xml = PitCertificateXml.write(data("001090012345", null));
        PitCertificateXml.validate(xml, null);
        assertThat(new String(xml, StandardCharsets.UTF_8)).contains("<mauSo>CTT56</mauSo>",
                "<kyHieu>AB/2027/E</kyHieu>", "<so>0000012</so>", "<trangThaiKy>UNSIGNED</trangThaiKy>",
                "<mst>0101234567</mst>", "<cuTru>1</cuTru>", "<tuThang>01/2027</tuThang>",
                "<denThang>12/2027</denThang>", "<tongTNCT>240000000</tongTNCT>",
                "<thueDaKhauTru>7800000</thueDaKhauTru>", "<tnConNhan>232200000</tnConNhan>")
                .doesNotContain("CTuBiThayThe");
    }

    @Test
    void aReplacementNamesTheReplacedCertificate() {
        byte[] xml = PitCertificateXml.write(data("0100109106", "0000003"));
        PitCertificateXml.validate(xml, null);
        assertThat(new String(xml, StandardCharsets.UTF_8)).contains("<CTuBiThayThe><kyHieu>AB/2027/E</kyHieu>"
                + "<so>0000003</so></CTuBiThayThe>");
    }

    @Test
    void aCertificateWithoutAValidTaxCodeIsRefused() {
        assertThatThrownBy(() -> PitCertificateXml.validate(PitCertificateXml.write(data(null, null)), null))
                .isInstanceOf(ApiException.class).hasMessageContaining("PIT certificate");
    }
}
