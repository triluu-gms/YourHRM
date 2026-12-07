package vn.yourhrm.payroll.internal.application.pit;

import static vn.yourhrm.payroll.internal.application.pit.HtkkXml.optional;
import static vn.yourhrm.payroll.internal.application.pit.HtkkXml.vnd;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;

/**
 * Writes and validates the 05/QTT-TNCN XML (US-PAY-081, NFR-PAY-010): the HTKK / eTax envelope with the return's header
 * (form, version, original or supplementary, tax year, tax authority, employer tax code and name), the main-form
 * indicators in their order and the annexes 05-1, 05-2 and 05-3/BK-QTT-TNCN ({@code PLuc}). The annex rows carry the
 * individuals' names and tax codes (P3, read from People at export and never stored or logged). The XML is checked
 * against the legal pack's {@code PIT.05_QTT.XSD} text when defined, else the bundled
 * {@code forms/05_QTT-TNCN.xsd}. {@code [verify-legal]}: the annex element names and columns are YourHRM's structure
 * modelled on TT 80/2021; the GDT-published schema replaces the bundled one.
 */
final class Pit05QttXml {

    static final String NS = Pit05KkXml.NS;
    static final String BUNDLED = "/vn/yourhrm/payroll/forms/05_QTT-TNCN.xsd";

    record Header(String formId, String formVersion, boolean supplementary, int supplementSeq, int taxYear,
            String taxAuthorityCode, String leTaxCode, String payerName, LocalDate createdOn) {
    }

    record Indicator(String code, BigDecimal value, boolean count) {
    }

    /** 05-1: residents taxed progressively; the last three amounts only for authorised individuals. */
    record Resident(String name, String taxCode, String idNo, boolean authorised, BigDecimal taxable, int selfMonths,
            int dependantMonths, BigDecimal familyDeduction, BigDecimal insurance, BigDecimal otherDeduction,
            BigDecimal assessable, BigDecimal withheld, BigDecimal due, BigDecimal payable, BigDecimal refund) {
    }

    /** 05-2: flat-rate income (10% / 20%, or not withheld under a commitment). */
    record Flat(String name, String taxCode, String idNo, boolean nonResident, BigDecimal taxable,
            BigDecimal withheld) {
    }

    /** 05-3: a dependant of an authorised individual; months as {@code yyyy-MM}. */
    record Dependant(String taxpayerName, String taxpayerTaxCode, String dependantName, String dependantBirthDate,
            String dependantTaxCode, String dependantIdNo, String relationshipCode, String fromMonth, String toMonth) {
    }

    private Pit05QttXml() {
    }

    static byte[] write(Header h, List<Indicator> indicators, List<Resident> residents, List<Flat> flats,
            List<Dependant> dependants) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            XMLStreamWriter w = XMLOutputFactory.newFactory().createXMLStreamWriter(out, "UTF-8");
            w.writeStartDocument("UTF-8", "1.0");
            w.setDefaultNamespace(NS);
            w.writeStartElement(NS, "HSoThueDTu");
            w.writeDefaultNamespace(NS);
            w.writeStartElement(NS, "HSoKhaiThue");
            w.writeStartElement(NS, "TTinChung");
            w.writeStartElement(NS, "TTinDVu");
            text(w, "maDVu", "YOURHRM");
            text(w, "tenDVu", "YourHRM");
            w.writeEndElement();
            w.writeStartElement(NS, "TTinTKhaiThue");
            w.writeStartElement(NS, "TKhaiThue");
            text(w, "maTKhai", h.formId());
            text(w, "tenTKhai", "05/QTT-TNCN");
            text(w, "pbanTKhaiXML", h.formVersion());
            text(w, "loaiTKhai", h.supplementary() ? "B" : "C");
            text(w, "soLan", String.valueOf(h.supplementSeq()));
            w.writeStartElement(NS, "KyKKhaiThue");
            text(w, "kieuKy", "Y");
            text(w, "kyKKhai", String.valueOf(h.taxYear()));
            text(w, "kyKKhaiTuNgay", "01/01/" + h.taxYear());
            text(w, "kyKKhaiDenNgay", "31/12/" + h.taxYear());
            w.writeEndElement();
            text(w, "maCQTNoiNop", h.taxAuthorityCode());
            text(w, "ngayLapTKhai", h.createdOn().toString());
            w.writeEndElement();
            w.writeStartElement(NS, "NNT");
            text(w, "mst", h.leTaxCode());
            text(w, "tenNNT", h.payerName());
            w.writeEndElement();
            w.writeEndElement(); // TTinTKhaiThue
            w.writeEndElement(); // TTinChung
            w.writeStartElement(NS, "CTieuTKhaiChinh");
            for (Indicator i : indicators) {
                text(w, i.code(), i.count() ? String.valueOf(i.value().intValueExact()) : vnd(i.value()));
            }
            w.writeEndElement();
            w.writeStartElement(NS, "PLuc");
            w.writeStartElement(NS, "PL_05_1BK_QTT_TNCN");
            int n = 0;
            for (Resident r : residents) {
                w.writeStartElement(NS, "CTiet");
                text(w, "stt", String.valueOf(++n));
                text(w, "hoTen", r.name());
                optional(w, NS, "mst", r.taxCode());
                optional(w, NS, "soGTTT", r.idNo());
                text(w, "uyQuyenQT", r.authorised() ? "1" : "0");
                text(w, "tongTNCT", vnd(r.taxable()));
                text(w, "soThangGTBT", String.valueOf(r.selfMonths()));
                text(w, "soThangNPT", String.valueOf(r.dependantMonths()));
                text(w, "giamTruGiaCanh", vnd(r.familyDeduction()));
                text(w, "baoHiem", vnd(r.insurance()));
                text(w, "giamTruKhac", vnd(r.otherDeduction()));
                text(w, "tnTinhThue", vnd(r.assessable()));
                text(w, "thueDaKhauTru", vnd(r.withheld()));
                if (r.authorised()) {
                    text(w, "thuePhaiNop", vnd(r.due()));
                    text(w, "thueNopThem", vnd(r.payable()));
                    text(w, "thueHoanTra", vnd(r.refund()));
                }
                w.writeEndElement();
            }
            w.writeEndElement();
            w.writeStartElement(NS, "PL_05_2BK_QTT_TNCN");
            n = 0;
            for (Flat r : flats) {
                w.writeStartElement(NS, "CTiet");
                text(w, "stt", String.valueOf(++n));
                text(w, "hoTen", r.name());
                optional(w, NS, "mst", r.taxCode());
                optional(w, NS, "soGTTT", r.idNo());
                text(w, "khongCuTru", r.nonResident() ? "1" : "0");
                text(w, "tongTNCT", vnd(r.taxable()));
                text(w, "thueDaKhauTru", vnd(r.withheld()));
                w.writeEndElement();
            }
            w.writeEndElement();
            w.writeStartElement(NS, "PL_05_3BK_QTT_TNCN");
            n = 0;
            for (Dependant d : dependants) {
                w.writeStartElement(NS, "CTiet");
                text(w, "stt", String.valueOf(++n));
                text(w, "hoTenNNT", d.taxpayerName());
                optional(w, NS, "mstNNT", d.taxpayerTaxCode());
                optional(w, NS, "hoTenNPT", d.dependantName());
                optional(w, NS, "ngaySinhNPT", d.dependantBirthDate());
                optional(w, NS, "mstNPT", d.dependantTaxCode());
                optional(w, NS, "soGTTTNPT", d.dependantIdNo());
                optional(w, NS, "quanHe", d.relationshipCode());
                text(w, "tuThang", month(d.fromMonth()));
                text(w, "denThang", month(d.toMonth()));
                w.writeEndElement();
            }
            w.writeEndElement();
            w.writeEndElement(); // PLuc
            w.writeEndElement(); // HSoKhaiThue
            w.writeEndElement(); // HSoThueDTu
            w.writeEndDocument();
            w.close();
        } catch (XMLStreamException e) {
            throw new IllegalStateException("05/QTT-TNCN XML could not be written", e);
        }
        return out.toByteArray();
    }

    static void validate(byte[] xml, String xsdText) {
        HtkkXml.validate(xml, xsdText, BUNDLED, "05/QTT-TNCN");
    }

    /** {@code yyyy-MM} as {@code MM/yyyy}. */
    private static String month(String ym) {
        return ym == null || ym.length() < 7 ? "" : ym.substring(5, 7) + "/" + ym.substring(0, 4);
    }

    private static void text(XMLStreamWriter w, String name, String value) throws XMLStreamException {
        HtkkXml.text(w, NS, name, value);
    }
}
