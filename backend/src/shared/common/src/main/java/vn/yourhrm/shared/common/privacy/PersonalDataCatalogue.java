package vn.yourhrm.shared.common.privacy;

import java.util.List;
import java.util.Objects;

/**
 * SPI of the SaaS personal-data inventory (BR-SAAS-079, US-SAAS-038, CO-07 design-time half; PDPL 2025 / Decree
 * 13/2023 {@code [verify-legal]}): each module declares, in code, the categories of personal data it keeps and the
 * consent purposes it asks for. SaaS finds every implementation through this shared interface (it depends on no
 * module) and builds the single data map of the platform from them, joined with the retention register
 * ({@code saas.retention_policy}) on {@link Category#retentionCategory()}.
 */
public interface PersonalDataCatalogue {

    /** Basic personal data (Decree 13/2023 Art. 2(3)). */
    String BASIC = "BASIC";
    /** Sensitive personal data (Decree 13/2023 Art. 2(4)): health, ethnicity, religion, political, financial ... */
    String SENSITIVE = "SENSITIVE";

    /** Lawful bases (PDPL 2025 / Decree 13/2023 Art. 17 {@code [verify-legal]}). */
    String LEGAL_OBLIGATION = "LEGAL_OBLIGATION";
    String CONTRACT = "CONTRACT";
    String CONSENT = "CONSENT";
    String LEGITIMATE_INTEREST = "LEGITIMATE_INTEREST";

    /**
     * One category of personal data a module keeps.
     *
     * @param code              stable code, unique in the module, e.g. {@code IDENTIFIER}
     * @param module            owner module (schema name: {@code hr}, {@code pay}, {@code att} ...)
     * @param classification    {@link #BASIC} or {@link #SENSITIVE}
     * @param piiClass          highest PII class of the fields (P0..P3)
     * @param lawfulBasis       {@link #LEGAL_OBLIGATION}, {@link #CONTRACT}, {@link #CONSENT} ...
     * @param purposeVi         why the data is processed (vi)
     * @param purposeEn         why the data is processed (en)
     * @param fields            {@code table.column} of the fields in the category (no values, never data)
     * @param retentionCategory {@code saas.retention_policy.data_category} that governs it (may be null: not yet
     *                          classified, shown as a gap)
     * @param consentPurpose    the consent purpose when {@code lawfulBasis} is {@link #CONSENT}, else null
     */
    record Category(String code, String module, String nameVi, String nameEn, String classification, String piiClass,
            String lawfulBasis, String purposeVi, String purposeEn, List<String> fields, String retentionCategory,
            String consentPurpose) {

        public Category {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(module, "module");
            fields = fields == null ? List.of() : List.copyOf(fields);
        }
    }

    /**
     * A purpose the module processes data for only with the data subject's consent (BR-SAAS-080). The tenant writes
     * the notice text for it (versioned, {@code saas.consent_notice}); the module asks {@link ConsentChecks} before
     * processing.
     *
     * @param code        e.g. {@code hr.religion}; starts with the module code
     * @param subjectType PERSON or CANDIDATE
     */
    record ConsentPurpose(String code, String module, String subjectType, String nameVi, String nameEn) {
    }

    /** Owner module code (schema name). */
    String module();

    List<Category> categories();

    default List<ConsentPurpose> consentPurposes() {
        return List.of();
    }
}
