package vn.yourhrm.recruitment.internal.hire;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.people.api.EmployeeDirectory;
import vn.yourhrm.recruitment.api.CandidateHired;
import vn.yourhrm.recruitment.api.HireAmended;
import vn.yourhrm.recruitment.api.HireEvent;
import vn.yourhrm.recruitment.api.HireWithdrawn;
import vn.yourhrm.recruitment.api.InternalTransferAccepted;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.hire.ApplicationLifecycle.AcceptedOffer;
import vn.yourhrm.recruitment.internal.hire.ApplicationLifecycle.ApplicationFacts;
import vn.yourhrm.recruitment.internal.hire.ApplicationLifecycle.CandidateFacts;
import vn.yourhrm.recruitment.internal.hire.HandoffStore.Handoff;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Hire hand-off (P-REC-10, BR-REC-050..054, NFR-REC-005). "Hire" inserts {@code rec.hire_handoff} (id = hire_id, the
 * idempotency key) and writes {@code rec.CandidateHired} v1 (or {@code rec.InternalTransferAccepted} for an internal
 * candidate) to the outbox in the same transaction, for People only. The payload carries no P3 and no salary (D7,
 * D-rec-dev4-01): People pulls them by hire_id ({@code HireHandoffs}). People's answer is tracked by
 * {@link HandoffResults}. Guards:
 * <ul>
 *   <li>pre-boarding READY (application READY_TO_HIRE), or an HR override with a reason and {@code rec.hire.override};</li>
 *   <li>BR-REC-051: one live hand-off per application and per (requisition, candidate) (DB unique indexes); blocked
 *       when People reports an active employment of the matched person in the same legal entity, unless overridden
 *       (tenant policy allowing a concurrent employment);</li>
 *   <li>BR-REC-054: a foreign national (or an offer flagged so) needs a work-permit status, or an override reason.</li>
 * </ul>
 * After the hand-off: re-send the same hire_id (retry dashboard), {@code rec.HireAmended} for a new accepted offer
 * version or start date, {@code rec.HireWithdrawn} when the candidate reneges.
 */
@Service("recHireService")
public class HireService {

    static final List<String> PULL_GROUPS = List.of("PERSON_P3", "STATUTORY", "BANK", "COMPENSATION", "DOCUMENTS",
            "CONSENTS");

    public record HireCommand(String overrideReason, String workPermitStatusCode) {
    }

    private final RecDb db;
    private final ApplicationLifecycle applications;
    private final HandoffStore store;
    private final PreboardingService preboarding;
    private final HireOutbox outbox;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final ObjectProvider<EmployeeDirectory> directory;
    private final BusinessClock clock;
    private final JsonMapper json;

    public HireService(RecDb db, ApplicationLifecycle applications, HandoffStore store, PreboardingService preboarding,
            HireOutbox outbox, AuthorizationService authz, AuditLog audit, ObjectProvider<EmployeeDirectory> directory,
            BusinessClock clock, JsonMapper json) {
        this.db = db;
        this.applications = applications;
        this.store = store;
        this.preboarding = preboarding;
        this.outbox = outbox;
        this.authz = authz;
        this.audit = audit;
        this.directory = directory;
        this.clock = clock;
        this.json = json;
    }

    /** Hire: idempotent per application (a second call returns the live hand-off). */
    @RecTransactional
    public Handoff hire(UUID applicationId, HireCommand cmd) {
        ApplicationFacts a = preboarding.application(applicationId, RecruitmentPermissions.HIRE_EXECUTE);
        var live = store.liveOfApplication(applicationId);
        if (live.isPresent()) {
            return live.get();
        }
        String override = blankToNull(cmd == null ? null : cmd.overrideReason());
        if (override != null && !authz.can(RecruitmentPermissions.HIRE_OVERRIDE,
                new AuthorizationTarget.OrgUnit(a.orgUnitId()))) {
            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "override-not-allowed",
                    "Forcing a hire needs " + RecruitmentPermissions.HIRE_OVERRIDE);
        }
        AcceptedOffer o = applications.acceptedOffer(applicationId)
                .orElseThrow(() -> ApiException.conflict("offer-not-accepted", "The candidate has no accepted offer"));
        if (!"READY_TO_HIRE".equals(a.status())) {
            if (!"OFFERED".equals(a.status()) || override == null) {
                throw ApiException.conflict("not-ready-to-hire",
                        "Pre-boarding is not complete; an HR override with a reason is required");
            }
        }
        CandidateFacts c = applications.candidate(a.candidateId()).orElseThrow();
        if (!"ACTIVE".equals(c.status())) {
            throw ApiException.conflict("candidate-not-active", "The candidate profile is " + c.status());
        }
        checkActiveEmployment(a, o, c, override);
        boolean foreign = c.nationalityCode() != null && !"VN".equals(c.nationalityCode());
        boolean permitRequired = o.workPermitRequired() || foreign;
        String permitStatus = blankToNull(cmd == null ? null : cmd.workPermitStatusCode());
        if (permitRequired && permitStatus == null && override == null) {
            throw ApiException.unprocessable("work-permit-status-required",
                    "A foreign national needs the work-permit status (or exemption) before the hire, or an HR "
                            + "override with a reason (BR-REC-054)");
        }
        UUID hireId = Ids.newId();
        String type = a.internal() ? "INTERNAL_TRANSFER" : "NEW_HIRE";
        HireEvent event = a.internal()
                ? new InternalTransferAccepted(tenant(), o.legalEntityId(), hireId, applicationId, a.candidateId(),
                        a.internalEmploymentId(), o.offerId(), o.offerVersion(), a.requisitionId(), assignment(o),
                        List.of("COMPENSATION", "DOCUMENTS"))
                : new CandidateHired(tenant(), o.legalEntityId(), hireId, applicationId, a.candidateId(), o.offerId(),
                        o.offerVersion(), a.requisitionId(), c.employeePersonId(), c.employeeEmploymentId(),
                        new CandidateHired.Person(c.familyName(), c.middleName(), c.givenName(), c.fullName(),
                                c.birthDate(), c.genderCode(), c.nationalityCode()),
                        assignment(o), permitRequired, permitStatus, override,
                        new CandidateHired.Context(a.sourceChannel(), a.referralId(), referrer(a.referralId()),
                                user(), clock.now(),
                                (int) Duration.between(a.appliedAt(), clock.now()).toDays()),
                        PULL_GROUPS, consentRefIds(a.candidateId()));
        try {
            store.insert(hireId, type, a, o, c.employeePersonId(), permitRequired, permitStatus, override,
                    event.eventType());
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("already-hired",
                    "The candidate already has a live hire for this requisition (BR-REC-051)");
        }
        send(hireId, event);
        Map<String, String> details = new LinkedHashMap<>();
        details.put("hireId", hireId.toString());
        details.put("type", type);
        if (override != null) {
            details.put("overrideReason", override);
        }
        audit.record(new BusinessAction("HIRE", "rec", "application", applicationId, o.legalEntityId(), details));
        return store.get(hireId).orElseThrow();
    }

    /** Re-sends the last event of a PENDING / FAILED hand-off with the same hire_id (NFR-REC-005). */
    @RecTransactional
    public Handoff resend(UUID hireId) {
        Handoff h = handoff(hireId, RecruitmentPermissions.HIRE_EXECUTE);
        if (!List.of("PENDING", "FAILED").contains(h.peopleStatus())) {
            throw ApiException.conflict("handoff-not-retryable", "Only a pending or failed hand-off can be re-sent");
        }
        ApplicationFacts a = applications.facts(h.applicationId()).orElseThrow();
        AcceptedOffer o = applications.acceptedOffer(h.applicationId())
                .orElseThrow(() -> ApiException.conflict("offer-not-accepted", "The offer is no longer accepted"));
        CandidateFacts c = applications.candidate(h.candidateId()).orElseThrow();
        HireEvent event = "INTERNAL_TRANSFER".equals(h.handoffType())
                ? new InternalTransferAccepted(tenant(), o.legalEntityId(), hireId, h.applicationId(),
                        h.candidateId(), a.internalEmploymentId(), o.offerId(), o.offerVersion(), h.requisitionId(),
                        assignment(o), List.of("COMPENSATION", "DOCUMENTS"))
                : new CandidateHired(tenant(), o.legalEntityId(), hireId, h.applicationId(), h.candidateId(),
                        o.offerId(), o.offerVersion(), h.requisitionId(), c.employeePersonId(),
                        c.employeeEmploymentId(), new CandidateHired.Person(c.familyName(), c.middleName(),
                                c.givenName(), c.fullName(), c.birthDate(), c.genderCode(), c.nationalityCode()),
                        assignment(o), h.workPermitRequired(), h.workPermitStatusCode(), h.hrOverrideReason(),
                        new CandidateHired.Context(a.sourceChannel(), a.referralId(), referrer(a.referralId()),
                                user(), clock.now(), (int) Duration.between(a.appliedAt(), clock.now()).toDays()),
                        PULL_GROUPS, consentRefIds(h.candidateId()));
        store.resent(hireId);
        send(hireId, event);
        audit.record(new BusinessAction("RESEND", "rec", "hire_handoff", hireId, h.legalEntityId(), Map.of()));
        return store.get(hireId).orElseThrow();
    }

    /**
     * After the hand-off, before the start: the accepted offer version or the start date changed (offer amendment,
     * P3). Sends {@code rec.HireAmended} with the current terms; People re-pulls the changed groups.
     */
    @RecTransactional
    public Handoff amend(UUID hireId, String reasonCode) {
        Handoff h = handoff(hireId, RecruitmentPermissions.HIRE_EXECUTE);
        requireBeforeStart(h);
        AcceptedOffer o = applications.acceptedOffer(h.applicationId())
                .orElseThrow(() -> ApiException.conflict("offer-not-accepted", "No accepted offer to amend with"));
        List<String> changed = new ArrayList<>();
        if (!o.offerId().equals(h.offerId())) {
            changed.add("ASSIGNMENT");
            changed.add("COMPENSATION");
        }
        if (!o.startDate().equals(h.startDate())) {
            changed.add("START_DATE");
        }
        if (changed.isEmpty()) {
            throw ApiException.conflict("nothing-to-amend", "The accepted offer and start date are unchanged");
        }
        store.amended(hireId, o.offerId(), o.offerVersion(), o.startDate());
        send(hireId, new HireAmended(tenant(), o.legalEntityId(), hireId, h.amendSeq() + 1, o.offerId(),
                o.offerVersion(), assignment(o), changed, blankToNull(reasonCode)));
        return store.get(hireId).orElseThrow();
    }

    /** The candidate reneged after the hand-off (P3): {@code rec.HireWithdrawn}; the vacancy reopens (BR-REC-052). */
    @RecTransactional
    public Handoff withdraw(UUID hireId, String reasonCode) {
        Handoff h = handoff(hireId, RecruitmentPermissions.HIRE_EXECUTE);
        requireBeforeStart(h);
        String reason = blankToNull(reasonCode);
        if (reason == null) {
            throw ApiException.unprocessable("reason-required", "A withdrawal needs a reason code");
        }
        boolean wasAccepted = "ACCEPTED".equals(h.peopleStatus());
        store.status(hireId, "WITHDRAWN", null, null);
        send(hireId, new HireWithdrawn(tenant(), h.legalEntityId(), hireId, h.employmentId(), reason,
                clock.today()));
        applications.moveTo(h.applicationId(), "WITHDRAWN", reason);
        if (wasAccepted) {
            applications.requisitionReopened(h.requisitionId());
        } else {
            applications.requisitionReservationReleased(h.requisitionId());
        }
        return store.get(hireId).orElseThrow();
    }

    @RecTransactional(readOnly = true)
    public Handoff get(UUID hireId) {
        return handoff(hireId, RecruitmentPermissions.HIRE_VIEW);
    }

    /** Retry dashboard (NFR-REC-005): hand-offs with the statuses, in the caller's scope, oldest first. */
    @RecTransactional(readOnly = true)
    public List<Handoff> list(List<String> statuses, int limit) {
        return store.list(statuses == null ? List.of() : statuses, limit).stream()
                .filter(h -> authz.can(RecruitmentPermissions.HIRE_VIEW, target(h))).toList();
    }

    // ------------------------------------------------------------------ internals

    private void checkActiveEmployment(ApplicationFacts a, AcceptedOffer o, CandidateFacts c, String override) {
        if (a.internal() || c.employeeEmploymentId() == null) {
            return;
        }
        EmployeeDirectory dir = directory.getIfAvailable();
        if (dir == null) {
            return;
        }
        dir.snapshot(c.employeeEmploymentId(), clock.today(), null).ifPresent(s -> {
            if (s.employment().activeOn() && o.legalEntityId().equals(s.employment().legalEntityId())
                    && override == null) {
                throw ApiException.conflict("active-employment-same-legal-entity",
                        "The person already has an active employment in this legal entity (BR-REC-051); use an "
                                + "internal transfer, or an HR override when the tenant allows a concurrent employment");
            }
        });
    }

    private void send(UUID hireId, HireEvent event) {
        UUID eventId = outbox.publish(event);
        store.sent(hireId, event.eventType(), eventId, sha256(json.writeValueAsString(event)));
    }

    private void requireBeforeStart(Handoff h) {
        if (!List.of("PENDING", "ACCEPTED").contains(h.peopleStatus()) || h.startedOn() != null) {
            throw ApiException.conflict("handoff-closed", "The hand-off is no longer live or the employee started");
        }
    }

    Handoff handoff(UUID hireId, String permission) {
        Handoff h = store.get(hireId).orElseThrow(() -> ApiException.notFound("Hire hand-off", hireId));
        if (!authz.can(permission, target(h))) {
            throw ApiException.notFound("Hire hand-off", hireId);
        }
        return h;
    }

    private static AuthorizationTarget target(Handoff h) {
        return h.orgUnitId() == null ? AuthorizationTarget.tenant() : new AuthorizationTarget.OrgUnit(h.orgUnitId());
    }

    static CandidateHired.Assignment assignment(AcceptedOffer o) {
        LocalDate probationEnd = o.probationDays() == null || o.probationDays() == 0 ? null
                : o.startDate().plusDays(o.probationDays() - 1L);
        return new CandidateHired.Assignment(o.orgUnitId(), o.positionId(), o.jobTitleId(), o.gradeId(),
                o.jobLevelCode(), o.workLocationId(), o.managerEmploymentId(), o.employmentType(), o.fte(),
                o.startDate(), o.contractTypeCode(), o.contractTermMonths(), o.probationDays(), probationEnd,
                o.postProbationContractTypeCode(), o.postProbationTermMonths());
    }

    private UUID referrer(UUID referralId) {
        if (referralId == null) {
            return null;
        }
        return db.jdbc().sql("select referrer_employment_id from rec.referral where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", referralId).query(UUID.class).optional().orElse(null);
    }

    private List<UUID> consentRefIds(UUID candidateId) {
        return db.jdbc().sql("select id from rec.candidate_consent_ref where tenant_id = :t and candidate_id = :c "
                        + "order by created_at").param("t", tenant()).param("c", candidateId).query(UUID.class).list();
    }

    private static String sha256(String s) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(s.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }
}
