package vn.yourhrm.saas.internal.domain.reporting;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import vn.yourhrm.saas.api.StatutoryTemplates.Problem;

/**
 * Secure XSD validation of statutory XML (BR-SAAS-062, US-SAAS-051): secure processing on, external DTDs and schemas
 * never fetched, and EVERY schema error collected with its line, column and the element it names, so the user can
 * fix the data before the portal rejects the file.
 */
public final class XsdValidator {

    private static final Pattern ELEMENT = Pattern.compile("element '(?:\\{[^}]*\\}:?)?([^']+)'");
    private static final int MAX_PROBLEMS = 200;

    private XsdValidator() {
    }

    /** Compiles {@code xsd}; an invalid schema throws {@link IllegalArgumentException} with the reason. */
    public static Schema compile(String xsd) {
        try {
            SchemaFactory f = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            f.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            return f.newSchema(new StreamSource(new StringReader(xsd)));
        } catch (SAXException e) {
            throw new IllegalArgumentException("The XSD is not a valid schema: " + e.getMessage(), e);
        }
    }

    /** The problems of {@code xml} against {@code schema}; empty = valid. */
    public static List<Problem> validate(Schema schema, byte[] xml) {
        List<Problem> problems = new ArrayList<>();
        try {
            Validator v = schema.newValidator();
            v.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            v.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            v.setErrorHandler(new ErrorHandler() {
                @Override
                public void warning(SAXParseException e) {
                    // warnings do not block the portal
                }

                @Override
                public void error(SAXParseException e) throws SAXException {
                    add(problems, e);
                    if (problems.size() >= MAX_PROBLEMS) {
                        throw e;
                    }
                }

                @Override
                public void fatalError(SAXParseException e) throws SAXException {
                    add(problems, e);
                    throw e;
                }
            });
            v.validate(new StreamSource(new ByteArrayInputStream(xml)));
        } catch (SAXParseException e) {
            // already collected
        } catch (SAXException e) {
            problems.add(new Problem(null, null, null, null, e.getMessage()));
        } catch (IOException e) {
            problems.add(new Problem(null, null, null, null, "The XML could not be read: " + e.getMessage()));
        }
        return List.copyOf(problems);
    }

    private static void add(List<Problem> problems, SAXParseException e) {
        String message = e.getMessage();
        Matcher m = message == null ? null : ELEMENT.matcher(message);
        String field = m != null && m.find() ? m.group(1) : null;
        problems.add(new Problem(field, null, e.getLineNumber() < 0 ? null : e.getLineNumber(),
                e.getColumnNumber() < 0 ? null : e.getColumnNumber(), message));
    }
}
