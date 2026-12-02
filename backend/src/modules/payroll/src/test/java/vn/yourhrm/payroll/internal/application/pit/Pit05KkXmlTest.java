package vn.yourhrm.payroll.internal.application.pit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.pit.Pit05Kk;
import vn.yourhrm.payroll.internal.infra.pit.PitDeclarationStore.Declaration;
import vn.yourhrm.payroll.internal.infra.pit.PitDeclarationStore.Line;
import vn.yourhrm.shared.common.error.ApiException;

class Pit05KkXmlTest {

    static Declaration declaration(String type, LocalDate start, int seq, String taxCode) {
        return new Declaration(UUID.randomUUID(), UUID.randomUUID(), taxCode, "10101", "05_KK", "2.5.3", type, start,
                seq > 0, seq, "GENERATED", 2, new BigDecimal("25000000"), new BigDecimal("750000"), null, null, null,
                null, 0);
    }

    static List<Line> lines() {
        List<Line> l = new ArrayList<>();
        for (String n : Pit05Kk.ORDER) {
            String code = Pit05Kk.DEFAULT_CODES.get(n);
            l.add(Pit05Kk.COUNTS.contains(n) ? new Line(code, null, 2)
                    : new Line(code, new BigDecimal("1250000.0000"), null));
        }
        return l;
    }

    @Test
    void aQuarterlySupplementaryReturnMatchesTheSchema() {
        byte[] xml = Pit05KkXml.write(declaration("QUARTER", LocalDate.of(2027, 4, 1), 1, "0100109106"), lines(),
                "953", "Công ty TNHH Ví Dụ", LocalDate.of(2027, 7, 15));
        Pit05KkXml.validate(xml, null);
        String s = new String(xml, StandardCharsets.UTF_8);
        assertThat(s).contains("<loaiTKhai>B</loaiTKhai>", "<soLan>1</soLan>", "<kieuKy>Q</kieuKy>",
                "<kyKKhai>2/2027</kyKKhai>", "<kyKKhaiTuNgay>01/04/2027</kyKKhaiTuNgay>",
                "<kyKKhaiDenNgay>30/06/2027</kyKKhaiDenNgay>", "<maCQTNoiNop>10101</maCQTNoiNop>",
                "<mst>0100109106</mst>", "<tenNNT>Công ty TNHH Ví Dụ</tenNNT>", "<ct21>2</ct21>",
                "<ct26>1250000</ct26>", "<ct36>1250000</ct36>");
    }

    @Test
    void aMonthlyOriginalReturn() {
        byte[] xml = Pit05KkXml.write(declaration("MONTH", LocalDate.of(2027, 2, 1), 0, "0100109106-001"), lines(),
                "953", "Chi nhánh", LocalDate.of(2027, 3, 10));
        Pit05KkXml.validate(xml, null);
        assertThat(new String(xml, StandardCharsets.UTF_8)).contains("<loaiTKhai>C</loaiTKhai>",
                "<kieuKy>M</kieuKy>", "<kyKKhai>2/2027</kyKKhai>", "<kyKKhaiDenNgay>28/02/2027</kyKKhaiDenNgay>");
    }

    @Test
    void anInvalidReturnIsRefused() {
        // a malformed employer tax code
        byte[] xml = Pit05KkXml.write(declaration("MONTH", LocalDate.of(2027, 2, 1), 0, "12345"), lines(), "953",
                "X", LocalDate.of(2027, 3, 10));
        assertThatThrownBy(() -> Pit05KkXml.validate(xml, null)).isInstanceOf(ApiException.class)
                .hasMessageContaining("schema");
        // a missing indicator
        byte[] partial = Pit05KkXml.write(declaration("MONTH", LocalDate.of(2027, 2, 1), 0, "0100109106"),
                lines().subList(0, 10), "953", "X", LocalDate.of(2027, 3, 10));
        assertThatThrownBy(() -> Pit05KkXml.validate(partial, null)).isInstanceOf(ApiException.class);
    }

    @Test
    void aSchemaFromTheLegalPackReplacesTheBundledOne() {
        String lax = """
                <xs:schema xmlns:xs="http://www.w3.org/2001/XMLSchema"
                           targetNamespace="http://kekhaithue.gdt.gov.vn/TKhaiThue" elementFormDefault="qualified">
                  <xs:element name="HSoThueDTu"><xs:complexType><xs:sequence>
                    <xs:any processContents="skip" minOccurs="0" maxOccurs="unbounded"/>
                  </xs:sequence></xs:complexType></xs:element>
                </xs:schema>""";
        byte[] xml = Pit05KkXml.write(declaration("MONTH", LocalDate.of(2027, 2, 1), 0, "12345"), lines(), "953",
                "X", LocalDate.of(2027, 3, 10));
        Pit05KkXml.validate(xml, lax);
    }
}
