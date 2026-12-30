package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code people.PreboardingStatusChanged} (BR-PPL-061, Dev3 ppl-p2): the pre-hire portal of a direct hire was opened
 * (link issued), submitted by the new hire, completed (every mandatory item verified or waived), expired or
 * cancelled. Hires from Recruitment use Recruitment's own pre-boarding and never raise it. Consumers: the hire
 * readiness view (US-PPL-020 / {@code OnboardingReadinessChanged}). No item values (D7).
 *
 * @param status OPENED | SUBMITTED | COMPLETED | EXPIRED | CANCELLED
 */
public record PreboardingStatusChanged(UUID tenantId, UUID legalEntityId, UUID personId, UUID employmentId,
        LocalDate effectiveDate, UUID invitationId, String status, int mandatoryItems, int settledMandatoryItems)
        implements PeopleEvent {

    public static final String OPENED = "OPENED";
    public static final String SUBMITTED = "SUBMITTED";
    public static final String COMPLETED = "COMPLETED";
    public static final String EXPIRED = "EXPIRED";
    public static final String CANCELLED = "CANCELLED";

    @Override
    public String eventType() {
        return "people.PreboardingStatusChanged";
    }
}
