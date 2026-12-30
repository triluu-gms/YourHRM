package vn.yourhrm.core.internal.application;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * What Core's data-subject-request handler does with every table of {@code core} and {@code audit} that keeps data on
 * a person (BR-SAAS-081, P2C Dev7). A table is "personal" when it has a subject key column (person, employment or user
 * account of the person) or a column / table classified {@code pii:P2} / {@code pii:P3}; the schema-driven test
 * {@code CoreDsrCoverageIT} fails when such a table is missing here, so a new table cannot silently escape a DSR.
 * Actor references ({@code created_by}, {@code updated_by}, {@code *_by}) point to the pseudonymous user id that the
 * erasure anonymises; they are not subject keys.
 */
public final class CoreDsrCoverage {

    /** Export: the rows of the subject are in the package. */
    public static final String EXPORTED = "EXPORTED";
    /** Export: only a count is in the package (append-only evidence, technical rows). */
    public static final String COUNTED = "COUNTED";
    /** Export: not in the package (no data of a person / exported by its owner). */
    public static final String NOT_EXPORTED = "NOT_EXPORTED";

    /** Erasure: rows deleted. */
    public static final String ERASED = "ERASED";
    /** Erasure: identifying values cleared / tokens revoked, the row stays. */
    public static final String ANONYMISED = "ANONYMISED";
    /** Erasure: kept because a law or a retention class requires it, until the date reported in the outcome. */
    public static final String RETAINED_LEGAL = "RETAINED_LEGAL";
    /** Erasure: kept, follows the owner record (the owner module's erasure / the subject key decides). */
    public static final String FOLLOWS_OWNER = "FOLLOWS_OWNER";
    /** Not data of a data subject (organisation data, aggregates). */
    public static final String NOT_PERSONAL = "NOT_PERSONAL";

    /** How one table is handled, with the reason shown to the DPO / in the report. */
    public record Treatment(String export, String erasure, String note) {
    }

    public static final Map<String, Treatment> TABLES;

    static {
        Map<String, Treatment> m = new LinkedHashMap<>();
        m.put("core.user_account", new Treatment(EXPORTED, ANONYMISED,
                "login / name / e-mail / mobile / identity link cleared, DEACTIVATED; REFUSED while an employment is"
                        + " active"));
        m.put("core.user_employment", new Treatment(EXPORTED, RETAINED_LEGAL,
                "user ↔ employment link (pseudonymous ids), access-control evidence"));
        m.put("core.role_assignment", new Treatment(EXPORTED, RETAINED_LEGAL,
                "access-control evidence incl. CUSTOM_RULE scopes (security audit retention)"));
        m.put("core.role_grant_request", new Treatment(EXPORTED, RETAINED_LEGAL,
                "time-bound grant requests and their decision (security audit retention)"));
        m.put("core.approval_delegation", new Treatment(EXPORTED, RETAINED_LEGAL,
                "delegation of approval rights: approval evidence (BR-CORE-061)"));
        m.put("core.notification", new Treatment(EXPORTED, ERASED, "in-app notifications to the person's users"));
        m.put("core.notification_delivery", new Treatment(NOT_EXPORTED, ERASED,
                "delivery attempts of those notifications (masked address only), deleted with them"));
        m.put("core.notification_preference", new Treatment(EXPORTED, ERASED, "channel / digest preferences"));
        m.put("core.notification_user_setting", new Treatment(EXPORTED, ERASED, "quiet hours, digest time"));
        m.put("core.workflow_instance", new Treatment(EXPORTED, RETAINED_LEGAL,
                "requests by or about the person: append-only approval evidence (BR-CORE-061)"));
        m.put("core.workflow_task", new Treatment(COUNTED, RETAINED_LEGAL,
                "approval tasks assigned to the person's users: approval evidence"));
        m.put("core.workflow_action_log", new Treatment(EXPORTED, RETAINED_LEGAL,
                "actions taken by the person's users (comment, channel, IP): append-only trail (BR-CORE-061)"));
        m.put("core.workflow_action_link", new Treatment(NOT_EXPORTED, ANONYMISED,
                "one-click approval links (hashed secret only): unused links revoked"));
        m.put("core.custom_field_value", new Treatment(EXPORTED, FOLLOWS_OWNER,
                "values on the person / their employments, P3 decrypted; kept with the owner record, P3 values are"
                        + " crypto-shredded when People destroys the person's subject key"));
        m.put("core.document", new Treatment(EXPORTED, RETAINED_LEGAL,
                "metadata of documents about the person; each follows its retention class and legal hold"
                        + " (BR-CORE-104), purged by the retention scheduler when due"));
        m.put("core.document_version", new Treatment(EXPORTED, RETAINED_LEGAL,
                "file name, type, size and malware-scan result of those documents (files via the owning module)"));
        m.put("core.reorg_mapping", new Treatment(EXPORTED, ANONYMISED,
                "employee moves of a reorganisation package; the display snapshot (name, employee no) of a decided"
                        + " mapping is cleared, the employment id stays (decision evidence)"));
        m.put("core.import_row", new Treatment(COUNTED, RETAINED_LEGAL,
                "staged import rows whose target is the person: go-live / import evidence until the job's purge date"));
        m.put("core.import_job", new Treatment(NOT_EXPORTED, NOT_PERSONAL,
                "job header: control totals are aggregates of the whole file, not of one person"));
        m.put("core.cost_centre", new Treatment(EXPORTED, RETAINED_LEGAL,
                "cost centres the person's user owns (organisation role, pseudonymous user id)"));
        m.put("core.org_unit_version", new Treatment(EXPORTED, RETAINED_LEGAL,
                "org unit versions the person's user manages (P1 manager link): effective-dated organisation"
                        + " history, pseudonymous user id"));
        m.put("core.import_reconciliation", new Treatment(NOT_EXPORTED, RETAINED_LEGAL,
                "go-live control totals per grain (may be per employee number, not per person id): payroll"
                        + " retention (10 y) [verify-legal]; not resolvable to the subject id"));
        m.put("core.legal_entity_bank_account", new Treatment(NOT_EXPORTED, NOT_PERSONAL,
                "the employer's own payer account (P3 because it is a bank number, not personal data)"));
        m.put("audit.audit_event", new Treatment(COUNTED, RETAINED_LEGAL,
                "never deleted row by row (BR-CORE-092, D9): kept for the audit retention of its category"
                        + " (BR-CORE-094); refers to the anonymised user id"));
        TABLES = java.util.Collections.unmodifiableMap(m);
    }

    private CoreDsrCoverage() {
    }
}
