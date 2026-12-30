package vn.yourhrm.people.internal.application.profile;

import java.util.List;

/**
 * Keys of the People phase-2 profile stream (Dev2 ppl-p2): BR-PPL-012 VNeID, 018 emergency contacts, 019 certificates,
 * 022 ESS change requests. Settings and process types are registered by {@link ProfileCatalogues}.
 */
public final class ProfileKeys {

    private ProfileKeys() {
    }

    // ---- tenant settings -------------------------------------------------------------------------------------------
    /** Minimum emergency contacts of an employee with a live employment (BR-PPL-018: at least 1, configurable). */
    public static final String SETTING_EMERGENCY_MIN = "hr.emergency_contact_min_count";
    /** Days before a certificate / licence expires when HR and the employee are alerted (BR-PPL-019). */
    public static final String SETTING_CERT_ALERT_DAYS = "hr.certificate_expiry_alert_days";
    /**
     * Request types an employee may change directly in ESS without approval (BR-PPL-022: "configured fields update
     * directly"), JSON list of {@link #REQUEST_TYPES}. Default: CONTACT and EMERGENCY_CONTACT.
     */
    public static final String SETTING_ESS_DIRECT_TYPES = "hr.ess_direct_update_types";
    /** Request types that need a supporting document (JSON list). Default: NAME, IDENTITY, EDUCATION, CERTIFICATE. */
    public static final String SETTING_ESS_EVIDENCE_TYPES = "hr.ess_evidence_required_types";

    public static final List<String> REQUEST_TYPES = List.of("NAME", "IDENTITY", "ADDRESS", "CONTACT",
            "EMERGENCY_CONTACT", "EDUCATION", "CERTIFICATE");
    public static final List<String> DEFAULT_DIRECT_TYPES = List.of("CONTACT", "EMERGENCY_CONTACT");
    public static final List<String> DEFAULT_EVIDENCE_TYPES = List.of("NAME", "IDENTITY", "EDUCATION", "CERTIFICATE");

    // ---- code lists ------------------------------------------------------------------------------------------------
    public static final String CL_RELATIONSHIP = "RELATIONSHIP";
    /** Certificate / licence types, incl. the OSH training groups (BR-PPL-019 / 102). */
    public static final String CL_CERTIFICATE_TYPE = "CERTIFICATE_TYPE";

    // ---- workflow / documents / notifications ----------------------------------------------------------------------
    public static final String PROCESS_PERSONAL_CHANGE = "hr.PERSONAL_DATA_CHANGE";
    public static final String SUBJECT_PERSONAL_CHANGE = "hr.personal_change_request";

    public static final String DOC_CERTIFICATE_SCAN = "HR_CERTIFICATE_SCAN";
    public static final String DOC_CHANGE_EVIDENCE = "HR_PERSONAL_CHANGE_EVIDENCE";
    public static final String OWNER_CERTIFICATE = "hr.certificate";
    /** Evidence is uploaded against the person (the request does not exist yet when the file is attached). */
    public static final String OWNER_PERSON = "hr.person";

    public static final String EVENT_CERT_EXPIRING = "hr.CertificateExpiring";
    public static final String EVENT_CHANGE_DECIDED = "hr.PersonalChangeDecided";
}
