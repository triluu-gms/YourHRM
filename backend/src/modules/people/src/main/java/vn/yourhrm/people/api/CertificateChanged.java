package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.CertificateChanged} (BR-PPL-019 full, Dev2 ppl-p2): a certificate or practising licence of a person was
 * added, changed, revoked, removed or expired. Consumers: training (BR-PPL-102 mandatory OSH training), T&amp;A / Payroll
 * allowances keyed on a licence. Payload: no certificate number (P2), only the type, dates and the OSH flag.
 *
 * @param change ADDED, CHANGED, REVOKED, REMOVED or EXPIRED
 */
public record CertificateChanged(UUID tenantId, UUID personId, UUID certificateId, String certificateTypeCode,
        boolean safetyTraining, LocalDate issueDate, LocalDate expiryDate, String status, String change,
        LocalDate effectiveDate) implements PeopleEvent {

    public static final String ADDED = "ADDED";
    public static final String CHANGED = "CHANGED";
    public static final String REVOKED = "REVOKED";
    public static final String REMOVED = "REMOVED";
    public static final String EXPIRED = "EXPIRED";

    @Override
    public String eventType() {
        return "people.CertificateChanged";
    }

    @Override
    public UUID legalEntityId() {
        return null;
    }

    @Override
    public UUID employmentId() {
        return null;
    }
}
