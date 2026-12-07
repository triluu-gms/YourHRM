package vn.yourhrm.payroll.internal.application.pit;

import static vn.yourhrm.payroll.internal.application.pit.HtkkXml.optional;
import static vn.yourhrm.payroll.internal.application.pit.HtkkXml.vnd;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;

/**
 * The data XML of a PIT withholding certificate (BR-PAY-059, US-PAY-082): the certificate's template code (mẫu số),
 * symbol (ký hiệu) and number, the payer (legal entity name and tax code), the recipient (name, tax code, identity
 * document, residency), the income (kind, months, taxable income, compulsory insurance, tax withheld, income received)
 * and, for a replacement, the certificate it replaces. Signature status is always UNSIGNED in Phase 1 (R3-02): the
 * customer signs and issues it with the tax authority's tool or its own provider. Validated against the legal pack's
 * {@code PIT.CERTIFICATE.XSD} text when defined, else the bundled {@code forms/PIT_CERTIFICATE.xsd}.
 * {@code [verify-legal]}: the element names are YourHRM's structure modelled on the e-certificate content of
 * ND 123/2020 / ND 70/2025 / TT 32/2025; the format published by the tax authority replaces it.
 */
final class PitCertificateXml {

    static final String NS = "http://kekhaithue.gdt.gov.vn/CTuKhauTruTNCN";
    static final String BUNDLED = "/vn/yourhrm/payroll/forms/PIT_CERTIFICATE.xsd";
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");

    /**
     * @param number        the certificate number as printed (zero-padded)
     * @param incomeKind    SALARY (tiền lương, tiền công) or CASUAL (thu nhập vãng lai)
     * @param replacesNo    symbol / number of the replaced certificate, or null
     */
    record Data(String templateCode, String symbol, String number, LocalDate issueDate, String payerName,
            String payerTaxCode, String recipientName, String recipientTaxCode, String recipientIdNo,
            String nationalityCode, boolean nonResident, String incomeKind, LocalDate fromMonth, LocalDate toMonth,
            int taxYear, BigDecimal taxable, BigDecimal insurance, BigDecimal withheld, String replacesSymbol,
            String replacesNo) {
    }

    private PitCertificateXml() {
    }

    static String number(int certNo) {
        return String.format("%07d", certNo);
    }

    static byte[] write(Data d) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            XMLStreamWriter w = XMLOutputFactory.newFactory().createXMLStreamWriter(out, "UTF-8");
            w.writeStartDocument("UTF-8", "1.0");
            w.setDefaultNamespace(NS);
            w.writeStartElement(NS, "CTuKhauTruTNCN");
            w.writeDefaultNamespace(NS);
            w.writeStartElement(NS, "TTinChung");
            text(w, "mauSo", d.templateCode());
            text(w, "kyHieu", d.symbol());
            text(w, "so", d.number());
            text(w, "ngayLap", d.issueDate().toString());
            text(w, "trangThaiKy", "UNSIGNED");
            if (d.replacesNo() != null) {
                w.writeStartElement(NS, "CTuBiThayThe");
                text(w, "kyHieu", d.replacesSymbol());
                text(w, "so", d.replacesNo());
                w.writeEndElement();
            }
            w.writeEndElement();
            w.writeStartElement(NS, "TCTraTN");
            text(w, "ten", d.payerName());
            text(w, "mst", d.payerTaxCode());
            w.writeEndElement();
            w.writeStartElement(NS, "NNT");
            text(w, "hoTen", d.recipientName());
            text(w, "mst", d.recipientTaxCode());
            optional(w, NS, "soGTTT", d.recipientIdNo());
            optional(w, NS, "quocTich", d.nationalityCode());
            text(w, "cuTru", d.nonResident() ? "0" : "1");
            w.writeEndElement();
            w.writeStartElement(NS, "TTinTNhap");
            text(w, "khoanTN", "CASUAL".equals(d.incomeKind()) ? "Thu nhập vãng lai" : "Tiền lương, tiền công");
            text(w, "tuThang", d.fromMonth().format(MONTH));
            text(w, "denThang", d.toMonth().format(MONTH));
            text(w, "namTN", String.valueOf(d.taxYear()));
            text(w, "tongTNCT", vnd(d.taxable()));
            text(w, "baoHiem", vnd(d.insurance()));
            text(w, "thueDaKhauTru", vnd(d.withheld()));
            text(w, "tnConNhan", vnd(nz(d.taxable()).subtract(nz(d.withheld()))));
            w.writeEndElement();
            w.writeEndElement();
            w.writeEndDocument();
            w.close();
        } catch (XMLStreamException e) {
            throw new IllegalStateException("PIT certificate XML could not be written", e);
        }
        return out.toByteArray();
    }

    static void validate(byte[] xml, String xsdText) {
        HtkkXml.validate(xml, xsdText, BUNDLED, "PIT certificate");
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static void text(XMLStreamWriter w, String name, String value) throws XMLStreamException {
        HtkkXml.text(w, NS, name, value);
    }
}
