package vn.yourhrm.payroll.internal.application.pit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.pit.Pit05Qtt;
import vn.yourhrm.shared.common.error.ApiException;

class Pit05QttXmlTest {

    static List<Pit05QttXml.Indicator> indicators(int upTo) {
        List<Pit05QttXml.Indicator> l = new ArrayList<>();
        for (String n : Pit05Qtt.ORDER.subList(0, upTo)) {
            boolean count = Pit05Qtt.COUNTS.contains(n);
            l.add(new Pit05QttXml.Indicator(Pit05Qtt.DEFAULT_CODES.get(n),
                    count ? BigDecimal.valueOf(3) : new BigDecimal("1250000.0000"), count));
        }
        return l;
    }

    static Pit05QttXml.Header header(boolean supplementary, String taxCode) {
        return new Pit05QttXml.Header("864", "2.6.0", supplementary, supplementary ? 1 : 0, 2027, "10101", taxCode,
                "Công ty TNHH Ví Dụ", LocalDate.of(2028, 3, 15));
    }

    static byte[] sample(boolean supplementary, String taxCode, int indicators) {
        BigDecimal m = new BigDecimal("120000000");
        BigDecimal z = BigDecimal.ZERO;
        return Pit05QttXml.write(header(supplementary, taxCode), indicators(indicators),
                List.of(new Pit05QttXml.Resident("Nguyễn Văn A", "0100109106", "001090012345", true, m, 12, 12,
                                new BigDecimal("132000000"), z, z, z, new BigDecimal("650000"), z, z,
                                new BigDecimal("650000")),
                        new Pit05QttXml.Resident("Trần Thị B", null, null, false, m, 12, 0,
                                new BigDecimal("132000000"), z, z, z, z, null, null, null)),
                List.of(new Pit05QttXml.Flat("John Smith", null, "C1234567", true, new BigDecimal("10000000"),
                        new BigDecimal("2000000"))),
                List.of(new Pit05QttXml.Dependant("Nguyễn Văn A", "0100109106", null, null, null, null, "CHILD",
                        "2027-03", "2027-12")));
    }

    @Test
    void anOriginalReturnWithItsAnnexesMatchesTheSchema() {
        byte[] xml = sample(false, "0101234567", Pit05Qtt.ORDER.size());
        Pit05QttXml.validate(xml, null);
        String s = new String(xml, StandardCharsets.UTF_8);
        assertThat(s).contains("<maTKhai>864</maTKhai>", "<tenTKhai>05/QTT-TNCN</tenTKhai>",
                "<loaiTKhai>C</loaiTKhai>", "<kieuKy>Y</kieuKy>", "<kyKKhai>2027</kyKKhai>",
                "<kyKKhaiDenNgay>31/12/2027</kyKKhaiDenNgay>", "<ct21>3</ct21>", "<ct40>1250000</ct40>",
                "<uyQuyenQT>1</uyQuyenQT>", "<thueHoanTra>650000</thueHoanTra>", "<khongCuTru>1</khongCuTru>",
                "<soGTTT>C1234567</soGTTT>", "<tuThang>03/2027</tuThang>", "<quanHe>CHILD</quanHe>");
        // the second resident did not authorise: no annual tax columns
        String second = s.substring(s.indexOf("Trần Thị B"));
        assertThat(second.substring(0, second.indexOf("</CTiet>"))).doesNotContain("thuePhaiNop");
    }

    @Test
    void aSupplementaryReturn() {
        byte[] xml = sample(true, "0101234567-001", Pit05Qtt.ORDER.size());
        Pit05QttXml.validate(xml, null);
        assertThat(new String(xml, StandardCharsets.UTF_8)).contains("<loaiTKhai>B</loaiTKhai>", "<soLan>1</soLan>");
    }

    @Test
    void anInvalidReturnIsRefused() {
        assertThatThrownBy(() -> Pit05QttXml.validate(sample(false, "12345", Pit05Qtt.ORDER.size()), null))
                .isInstanceOf(ApiException.class).hasMessageContaining("05/QTT-TNCN");
        assertThatThrownBy(() -> Pit05QttXml.validate(sample(false, "0101234567", 10), null))
                .isInstanceOf(ApiException.class);
    }
}
