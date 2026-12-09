package vn.yourhrm.saas.internal.application.privacy;

/**
 * Legal parameters of the privacy registers, all {@code [verify-legal]} (BRD Q5, PDPL 2025 / Decree 13/2023): read
 * from the Legal Parameter Service, never hard-coded. A missing value fails closed (422 {@code legal-parameter-missing}).
 */
public final class PrivacyKeys {

    private PrivacyKeys() {
    }

    /** Days the controller has to answer a data subject request, counted from receipt. */
    public static final String DSR_RESPONSE_DAYS = "PRIVACY.DSR.RESPONSE_DAYS";
    /** Days before the due date from which a request is flagged "due soon" (reminder). Optional: default none. */
    public static final String DSR_REMINDER_DAYS = "PRIVACY.DSR.REMINDER_DAYS";
    /** Hours from detection within which the authority (A05) must be notified (C4: 72 h). */
    public static final String BREACH_AUTHORITY_HOURS = "PRIVACY.BREACH.AUTHORITY_NOTICE_HOURS";
    /** Hours from confirmation within which affected tenants are notified (BR-SAAS-084: 24 h). */
    public static final String BREACH_TENANT_HOURS = "PRIVACY.BREACH.TENANT_NOTICE_HOURS";
}
