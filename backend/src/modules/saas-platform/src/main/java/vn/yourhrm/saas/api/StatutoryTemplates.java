package vn.yourhrm.saas.api;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The statutory-template framework (BR-SAAS-052, US-SAAS-050 / 051), implemented by SaaS: versioned templates of
 * state forms (form code, version, validity, output format, field mapping, XSD), authored and published by the
 * platform's legal team through the four-eyes publication flow, without an application release. The version in force
 * is chosen by the reporting period. The form content itself (D02-LT, 05/KK, 05/QTT, labour reports) belongs to the
 * owning module, which fills the template through this interface.
 */
public interface StatutoryTemplates {

    /** The PUBLISHED version of {@code formCode} in force on {@code periodDate}. */
    Optional<Template> resolve(String formCode, LocalDate periodDate);

    /**
     * Validates {@code xml} against the XSD of the template version in force on {@code periodDate} (external
     * entities and schemas are never fetched). Empty problems = valid; {@link Validation#checked()} false when no
     * published version or no XSD exists (nothing to validate against).
     */
    Validation validateXml(String formCode, LocalDate periodDate, byte[] xml);

    /**
     * Fills an XLSX / PDF / CSV template from its field mapping: {@code header} holds the HEADER fields, {@code rows}
     * the ROW fields. Every field rule (required, type, length, pattern) is checked first; any problem is a 422
     * {@code statutory-form-invalid} listing every field error. The result carries its SHA-256.
     */
    Filled fill(String formCode, LocalDate periodDate, Map<String, Object> header, List<Map<String, Object>> rows,
            String lang);

    record Template(UUID id, String formCode, String version, String ownerModule, String titleVi, String titleEn,
            String outputFormat, LocalDate validFrom, LocalDate validTo, List<Field> fields, boolean hasXsd,
            String xsd, String contentSha256) {
    }

    /**
     * A mapped field. {@code section} HEADER (one value per form) or ROW (one per line); {@code type} TEXT, NUMBER or
     * DATE; {@code target} where the value goes in the official layout (XML path or Excel column), informative.
     */
    record Field(String key, String labelVi, String labelEn, String section, String type, boolean required,
            Integer maxLength, String pattern, String target) {
    }

    /** One problem: the field (XML element or mapped field key), its position when known and the message. */
    record Problem(String field, Integer row, Integer line, Integer column, String message) {
    }

    record Validation(boolean checked, String formCode, String version, List<Problem> problems) {

        public boolean valid() {
            return problems.isEmpty();
        }
    }

    record Filled(String formCode, String version, String fileName, String mediaType, byte[] content,
            String sha256) {
    }
}
