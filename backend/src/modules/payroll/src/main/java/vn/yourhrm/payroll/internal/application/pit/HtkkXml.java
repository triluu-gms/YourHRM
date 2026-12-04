package vn.yourhrm.payroll.internal.application.pit;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import javax.xml.XMLConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamWriter;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import org.xml.sax.SAXException;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Helpers of the tax-authority XML files (NFR-PAY-010): secure XSD validation against the legal pack's schema text
 * (when defined) or a bundled schema, and element writing. External DTDs and schemas are never fetched.
 */
final class HtkkXml {

    private HtkkXml() {
    }

    /**
     * The schema text configured for a form version (US-PAY-121): the legal-pack value of {@code key} is either one
     * schema text (any version) or a map of form version (or template code) to schema text, so a new form version
     * is configured with its schema without a release. Null when nothing is configured (the bundled schema applies);
     * a map without the version in use is a 422 {@code form-schema-missing}: never validate against another version.
     */
    static String schemaFor(Object configured, String version, String key) {
        if (configured == null) {
            return null;
        }
        if (configured instanceof java.util.Map<?, ?> byVersion) {
            Object x = version == null ? null : byVersion.get(version);
            if (x == null || x.toString().isBlank()) {
                throw ApiException.unprocessable("form-schema-missing", "Legal parameter " + key + " has no schema"
                        + " for form version " + version + " (configured: " + new java.util.TreeSet<>(byVersion
                        .keySet().stream().map(String::valueOf).toList()) + ")");
            }
            return x.toString();
        }
        return configured.toString();
    }

    /** Validates {@code xml}; a failure is a 422 {@code declaration-xml-invalid} naming the first schema error. */
    static void validate(byte[] xml, String xsdText, String bundled, String formName) {
        try {
            SchemaFactory f = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            f.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            Schema schema;
            if (xsdText != null && !xsdText.isBlank()) {
                schema = f.newSchema(new StreamSource(new StringReader(xsdText)));
            } else {
                try (InputStream in = HtkkXml.class.getResourceAsStream(bundled)) {
                    if (in == null) {
                        throw new IllegalStateException("Bundled schema " + bundled + " is missing");
                    }
                    schema = f.newSchema(new StreamSource(in));
                }
            }
            Validator v = schema.newValidator();
            v.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            v.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            v.validate(new StreamSource(new ByteArrayInputStream(xml)));
        } catch (SAXException e) {
            throw ApiException.unprocessable("declaration-xml-invalid",
                    "The " + formName + " XML does not match the form schema: " + e.getMessage());
        } catch (IOException e) {
            throw new IllegalStateException(formName + " schema could not be read", e);
        }
    }

    /** {@code <name>value</name>} in {@code ns}; null is written as an empty element. */
    static void text(XMLStreamWriter w, String ns, String name, String value) throws XMLStreamException {
        w.writeStartElement(ns, name);
        w.writeCharacters(value == null ? "" : value);
        w.writeEndElement();
    }

    /** Writes the element only when {@code value} is not blank. */
    static void optional(XMLStreamWriter w, String ns, String name, String value) throws XMLStreamException {
        if (value != null && !value.isBlank()) {
            text(w, ns, name, value);
        }
    }

    /** A VND amount without decimals. */
    static String vnd(BigDecimal amount) {
        return (amount == null ? BigDecimal.ZERO : amount).setScale(0, RoundingMode.HALF_UP).toPlainString();
    }
}
