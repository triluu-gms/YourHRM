package vn.yourhrm.recruitment.internal.hire;

import java.time.LocalDate;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.hire.HandoffStore.Handoff;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * People's answers to a hand-off (C15, BR-REC-050/052), applied inside the inbox transaction of the consumer that
 * received them:
 * <ul>
 *   <li>accepted: hand-off ACCEPTED with People's ids, application HIRED, requisition filled, portal links revoked;</li>
 *   <li>rejected: FAILED with People's reason (the recruiter resolves it and re-sends from the retry dashboard);</li>
 *   <li>cancelled (no-show, {@code people.HireCancelled}): CANCELLED, application WITHDRAWN (NO_SHOW), vacancy
 *       reopened;</li>
 *   <li>start date changed: the planned start follows People;</li>
 *   <li>started ({@code people.EmployeeHired}, final) and probation result ({@code people.ProbationCompleted}): kept for
 *       the referral qualification (BR-REC-057) and R-13.</li>
 * </ul>
 * Each publishes a {@link HiringOutcome} in-process. Every method returns false when it applied nothing.
 */
@Component
public class HandoffResults {

    private final HandoffStore store;
    private final ApplicationLifecycle applications;
    private final PortalTokens portal;
    private final ApplicationEventPublisher events;

    public HandoffResults(HandoffStore store, ApplicationLifecycle applications, PortalTokens portal,
            ApplicationEventPublisher events) {
        this.store = store;
        this.applications = applications;
        this.portal = portal;
        this.events = events;
    }

    public boolean accepted(UUID hireId, UUID personId, UUID employmentId, UUID assignmentId, UUID contractId) {
        Handoff h = store.get(hireId).orElse(null);
        if (h == null || !"PENDING".equals(h.peopleStatus()) && !"FAILED".equals(h.peopleStatus())) {
            return false;
        }
        if (personId == null || employmentId == null) {
            throw new IllegalArgumentException("An accepted hand-off needs person and employment ids");
        }
        store.accepted(hireId, personId, employmentId, assignmentId, contractId);
        applications.moveTo(h.applicationId(), "HIRED", "HANDOFF_ACCEPTED");
        applications.requisitionFilled(h.requisitionId());
        portal.revokeAll(TenantContext.current().tenantId(), h.candidateId());
        events.publishEvent(new HiringOutcome("ACCEPTED", hireId, h.applicationId(), employmentId, h.startDate()));
        return true;
    }

    public boolean rejected(UUID hireId, String reasonCode, String reason) {
        Handoff h = store.get(hireId).orElse(null);
        if (h == null || !"PENDING".equals(h.peopleStatus())) {
            return false;
        }
        store.status(hireId, "FAILED", reasonCode == null || reasonCode.isBlank() ? "REJECTED" : reasonCode,
                reason == null ? null : reason.length() > 500 ? reason.substring(0, 500) : reason);
        return true;
    }

    /** No-show / pre-hire cancelled by People ({@code people.HireCancelled}), found by People's employment id. */
    public boolean cancelled(UUID employmentId, String cancelKind, LocalDate date) {
        Handoff h = store.liveOfEmployment(employmentId).orElse(null);
        if (h == null || h.startedOn() != null && !"APPROVAL_REJECTED".equals(cancelKind)) {
            return false;
        }
        boolean wasAccepted = "ACCEPTED".equals(h.peopleStatus());
        store.status(h.id(), "CANCELLED", null, null);
        applications.moveTo(h.applicationId(), "WITHDRAWN", "NO_SHOW");
        if (wasAccepted) {
            applications.requisitionReopened(h.requisitionId());
        } else {
            applications.requisitionReservationReleased(h.requisitionId());
        }
        events.publishEvent(new HiringOutcome("CANCELLED", h.id(), h.applicationId(), employmentId, date));
        return true;
    }

    /** People moved the start date (by hire id, else by employment id). */
    public boolean startDateChanged(UUID hireId, UUID employmentId, LocalDate newStartDate) {
        Handoff h = (hireId != null ? store.get(hireId) : store.liveOfEmployment(employmentId)).orElse(null);
        if (h == null || newStartDate == null || newStartDate.equals(h.startDate())) {
            return false;
        }
        store.startDate(h.id(), newStartDate);
        return true;
    }

    /** The employee started (final {@code people.EmployeeHired}). */
    public boolean started(UUID employmentId, LocalDate hireDate) {
        Handoff h = store.liveOfEmployment(employmentId).orElse(null);
        if (h == null || h.startedOn() != null) {
            return false;
        }
        store.startedOn(h.id(), hireDate);
        events.publishEvent(new HiringOutcome("STARTED", h.id(), h.applicationId(), employmentId, hireDate));
        return true;
    }

    /** Probation result of the employment (PASS / FAIL). */
    public boolean probationCompleted(UUID employmentId, String result, LocalDate date) {
        Handoff h = store.liveOfEmployment(employmentId).orElse(null);
        if (h == null) {
            return false;
        }
        store.probation(h.id(), "PASS".equals(result) ? "PASS" : "FAIL", date);
        events.publishEvent(new HiringOutcome("PASS".equals(result) ? "PROBATION_PASSED" : "PROBATION_FAILED",
                h.id(), h.applicationId(), employmentId, date));
        return true;
    }

    /** The employee left ({@code people.EmployeeTerminated}): referral conditions not yet met can no longer be met. */
    public boolean terminated(UUID employmentId, LocalDate date) {
        Handoff h = store.liveOfEmployment(employmentId).orElse(null);
        if (h == null) {
            return false;
        }
        store.terminatedOn(h.id(), date);
        events.publishEvent(new HiringOutcome("TERMINATED", h.id(), h.applicationId(), employmentId, date));
        return true;
    }
}
