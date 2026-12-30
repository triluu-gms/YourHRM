package vn.yourhrm.recruitment.internal.candidate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Port to a CV parser (BR-REC-022; NFR-REC-006: an external / foreign parser is a cross-border transfer the tenant opts
 * into per connector). The parser proposes fields with a confidence per field; the recruiter confirms before anything
 * is saved on the profile. Implementations never log the content.
 */
public interface CvParser {

    /**
     * Parsed fields (any may be null) with a confidence 0..1 per field name and overall.
     *
     * @param status PARSED, or FAILED with {@code failureCode} (e.g. {@code unsupported-format})
     */
    record ParsedCv(String status, String failureCode, String fullName, String email, String phone,
            LocalDate birthDate, List<String> skills, List<String> languages, Map<String, BigDecimal> confidence,
            BigDecimal overallConfidence) {
    }

    /** Short name of the adapter (shown to the recruiter, e.g. {@code stub}). */
    String name();

    /**
     * True when the parser processes the CV outside Vietnam (NFR-REC-006): it is called only for a tenant that opted in
     * ({@code rec.cv_parser_cross_border_opt_in}); otherwise the CV is stored unparsed.
     */
    default boolean crossBorder() {
        return false;
    }

    ParsedCv parse(String fileName, String mediaType, byte[] content);
}
