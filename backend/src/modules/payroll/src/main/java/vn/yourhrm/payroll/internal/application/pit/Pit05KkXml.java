package vn.yourhrm.payroll.internal.application.pit;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLOutputFactory;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import javax.xml.transform.Source;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import org.xml.sax.SAXException;
import vn.yourhrm.payroll.internal.infra.pit.PitDeclarationStore.Declaration;
import vn.yourhrm.payroll.internal.infra.pit.PitDeclarationStore.Line;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Writes and validates the 05/KK-TNCN XML (US-PAY-078, NFR-PAY-010): the HTKK / eTax envelope with the return's
 * header (form, version, original or supplementary, period, tax authority, employer tax code and name) and the
 * indicator lines in their stored order. The XML is checked against an XSD: the legal pack's {@code PIT.05_KK.XSD}
 * text when defined, else the bundled {@code forms/05_KK-TNCN.xsd} ({@code [verify-legal]}: the GDT-published schema
 * replaces it). Holds no personal data: only the employer's identifiers and totals.
 */
final class Pit05KkXml {

    static final String NS = "http://kekhaithue.gdt.gov.vn/TKhaiThue";
    private static final String BUNDLED = "/vn/yourhrm/payroll/forms/05_KK-TNCN.xsd";
    private static final DateTimeFormatter VN = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /**
     * @param formId     the HTKK form id ({@code maTKhai})
     * @param payerName  the legal entity's registered name
     * @param createdOn  date of the return ({@code ngayLapTKhai})
     */
    static byte[] write(Declaration d, List<Line> lines, String formId, String payerName, LocalDate createdOn) {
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
            text(w, "maTKhai", formId);
            text(w, "tenTKhai", "05/KK-TNCN");
            text(w, "pbanTKhaiXML", d.formVersion());
            text(w, "loaiTKhai", d.supplementary() ? "B" : "C");
            text(w, "soLan", String.valueOf(d.supplementSeq()));
            boolean quarter = "QUARTER".equals(d.periodType());
            LocalDate from = d.periodStart();
            LocalDate to = from.plusMonths(quarter ? 3 : 1).minusDays(1);
            w.writeStartElement(NS, "KyKKhaiThue");
            text(w, "kieuKy", quarter ? "Q" : "M");
            text(w, "kyKKhai", (quarter ? (from.getMonthValue() - 1) / 3 + 1 : from.getMonthValue()) + "/"
                    + from.getYear());
            text(w, "kyKKhaiTuNgay", from.format(VN));
            text(w, "kyKKhaiDenNgay", to.format(VN));
            w.writeEndElement();
            text(w, "maCQTNoiNop", d.taxAuthorityCode());
            text(w, "ngayLapTKhai", createdOn.toString());
            w.writeEndElement();
            w.writeStartElement(NS, "NNT");
            text(w, "mst", d.leTaxCode());
            text(w, "tenNNT", payerName);
            w.writeEndElement();
            w.writeEndElement(); // TTinTKhaiThue
            w.writeEndElement(); // TTinChung
            w.writeStartElement(NS, "CTieuTKhaiChinh");
            for (Line l : lines) {
                text(w, l.indicatorCode(), l.count() != null ? String.valueOf(l.count()) : vnd(l.amount()));
            }
            w.writeEndElement();
            w.writeEndElement();
            w.writeEndElement();
            w.writeEndDocument();
            w.close();
        } catch (XMLStreamException e) {
            throw new IllegalStateException("05/KK-TNCN XML could not be written", e);
        }
        return out.toByteArray();
    }

    /** Validates the XML; a failure is a 422 naming the first schema error. */
    static void validate(byte[] xml, String xsdText) {
        try {
            SchemaFactory f = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            f.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            Schema schema;
            if (xsdText != null && !xsdText.isBlank()) {
                schema = f.newSchema(new StreamSource(new StringReader(xsdText)));
            } else {
                try (InputStream in = Pit05KkXml.class.getResourceAsStream(BUNDLED)) {
                    if (in == null) {
                        throw new IllegalStateException("Bundled schema " + BUNDLED + " is missing");
                    }
                    schema = f.newSchema(new StreamSource(in));
                }
            }
            Validator v = schema.newValidator();
            v.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            v.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            Source src = new StreamSource(new ByteArrayInputStream(xml));
            v.validate(src);
        } catch (SAXException e) {
            throw ApiException.unprocessable("declaration-xml-invalid",
                    "The 05/KK-TNCN XML does not match the form schema: " + e.getMessage());
        } catch (IOException e) {
            throw new IllegalStateException("05/KK-TNCN schema could not be read", e);
        }
    }

    private static void text(XMLStreamWriter w, String name, String value) throws XMLStreamException {
        w.writeStartElement(NS, name);
        w.writeCharacters(value == null ? "" : value);
        w.writeEndElement();
    }

    private static String vnd(BigDecimal amount) {
        return (amount == null ? BigDecimal.ZERO : amount).setScale(0, RoundingMode.HALF_UP).toPlainString();
    }
}
