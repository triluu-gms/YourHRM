package vn.yourhrm.people.internal.application.documents;

import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Codes of the phase-2 documents stream (Dev2 ppl-p2): employee document repository (BR-PPL-133, NFR-PPL-012),
 * e-signature (BR-PPL-058 / 134), HR letters (BR-PPL-132) and retention purge (BR-PPL-154).
 */
public final class DocumentKeys {

    private DocumentKeys() {
    }

    // ------------------------------------------------------------------ repository

    /** Core document type of files uploaded to the employee repository; owner = the person. */
    public static final String DOC_EMPLOYEE = "HR_EMPLOYEE_DOCUMENT";
    public static final String OWNER_EMPLOYEE_DOCUMENT = "hr.employee_document";
    /** Category of a generated HR letter in the repository. */
    public static final String CATEGORY_LETTER = "HR_LETTER";
    /** Category of a signed e-contract / e-signed decision in the repository. */
    public static final String CATEGORY_ESIGNED = "ESIGNED_DOCUMENT";
    public static final Set<String> CONFIDENTIALITY = Set.of("INTERNAL", "CONFIDENTIAL", "RESTRICTED");
    public static final Set<String> ANCHORS = Set.of("EMPLOYMENT_END", "UPLOAD");

    // ------------------------------------------------------------------ e-signature

    public static final Set<String> SUBJECT_TYPES = Set.of("CONTRACT", "APPENDIX", "DECISION", "LETTER");
    public static final List<String> OPEN_ENVELOPE = List.of("DRAFT", "SENT", "EMPLOYEE_SIGNED", "EMPLOYER_SIGNED");
    /** Days an envelope stays open at the provider (tenant setting). */
    public static final String SETTING_ESIGN_EXPIRY_DAYS = "hr.esign.expiry_days";
    /** Register completed e-contracts on the national e-labour-contract platform (tenant setting, SaaS Q6). */
    public static final String SETTING_NATIONAL_PLATFORM = "hr.esign.national_platform";
    public static final String EVENT_ESIGN_DONE = "hr.ESignatureFinished";

    // ------------------------------------------------------------------ letters

    public static final List<String> LETTER_TYPES = List.of("EMPLOYMENT_CONFIRMATION", "INCOME_CONFIRMATION",
            "VISA_SUPPORT", "WORK_EXPERIENCE");
    public static final String PROCESS_LETTER = "hr.LETTER_REQUEST";
    public static final String SUBJECT_LETTER = "hr.letter_request";
    public static final String OWNER_LETTER = "hr.letter_request";
    public static final String DOC_LETTER = "HR_LETTER";
    /** Core template code of a letter type: {@code HR_LETTER_<TYPE>}. */
    public static final String TEMPLATE_PREFIX = "HR_LETTER_";
    /** Letter types issued without approval (tenant setting; default none). */
    public static final String SETTING_LETTER_DIRECT_TYPES = "hr.letter.direct_types";
    public static final String EVENT_LETTER_DECIDED = "hr.LetterRequestDecided";

    // ------------------------------------------------------------------ retention

    /** Legal floor of statutory categories and of the person purge (years after the last employment ended). */
    public static final String LP_RETENTION_YEARS = "privacy.retention.labour_records_years";

    /** 403 {@code permission-required}. */
    public static ApiException forbidden(String message) {
        return new ApiException(HttpStatus.FORBIDDEN, "permission-required", message);
    }
}
