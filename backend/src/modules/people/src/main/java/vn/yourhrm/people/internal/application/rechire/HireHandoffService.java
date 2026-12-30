package vn.yourhrm.people.internal.application.rechire;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.MasterData;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.people.api.HireHandoffProcessed;
import vn.yourhrm.people.api.HireHandoffSource;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.assignment.AssignmentService;
import vn.yourhrm.people.internal.application.bank.BankAccountService;
import vn.yourhrm.people.internal.application.contract.ContractTerms;
import vn.yourhrm.people.internal.application.employment.HireService;
import vn.yourhrm.people.internal.application.employment.HireService.HireRequest;
import vn.yourhrm.people.internal.application.employment.HireService.HireResult;
import vn.yourhrm.people.internal.application.employment.HireService.Origin;
import vn.yourhrm.people.internal.application.employment.HireService.PersonInput;
import vn.yourhrm.people.internal.application.person.PersonKeys;
import vn.yourhrm.people.internal.application.person.PersonService;
import vn.yourhrm.people.internal.application.salary.SalaryService;
import vn.yourhrm.people.internal.application.salary.SalaryService.SalaryTerms;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrJson;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * People side of the Recruitment hand-off (P2C, BR-PPL-050..053, BR-REC-050, IN-11, GAP-019).
 * <ol>
 *   <li>{@code rec.CandidateHired} / {@code rec.InternalTransferAccepted} are recorded in {@code hr.hire_handoff}
 *       (RECEIVED, the "hồ sơ chờ nhận việc"), idempotent by {@code hire_id}; only the thin non-P3 payload (D7).</li>
 *   <li>{@code rec.HireAmended} updates the assignment group of a RECEIVED hand-off (in {@code amend_seq} order); after
 *       processing it only flags {@code needs_review}: HR applies the change through People's own flows.</li>
 *   <li>{@code rec.HireWithdrawn}: RECEIVED → WITHDRAWN; after processing it flags {@code needs_review} (HR cancels
 *       the pre-hire, which publishes {@code people.HireCancelled}).</li>
 *   <li>HR accepts a hand-off: the P3 identifiers and the compensation are pulled from Recruitment by
 *       {@code hire_id} ({@link HireHandoffSource}), the hire runs through {@link HireService#hire} with source
 *       {@code REC_HANDOFF} (person, PRE_HIRE employment with {@code rec_hire_id}, assignment, draft contract, salary,
 *       {@code hr.HIRE} approval), and {@code people.HireHandoffProcessed} ACCEPTED is published. Rejecting publishes
 *       REJECTED. Internal transfers are handled as an assignment change by HR (GAP-021): they can only be
 *       acknowledged (rejected with a reason or closed manually), not hired.</li>
 * </ol>
 */
@Service
public class HireHandoffService {

    private static final Logger log = LoggerFactory.getLogger(HireHandoffService.class);

    /** A hand-off as listed / shown to HR (no P3). */
    public record Handoff(UUID hireId, String handoffType, UUID legalEntityId, UUID applicationId, UUID offerId,
            Integer offerVersion, UUID matchedPersonId, UUID matchedEmploymentId, String familyName,
            String middleName, String givenName, String fullName, LocalDate birthDate, String genderCode,
            String nationalityCode, LocalDate startDate, Map<String, Object> assignment, boolean workPermitRequired,
            List<String> availableGroups, String sourceChannel, int amendSeq, boolean needsReview, String reviewNote,
            String status, UUID personId, UUID employmentId, String rejectCode, String rejectReason,
            Instant receivedAt, Instant processedAt, int version, String reviewResolution,
            Instant reviewResolvedAt, UUID transferRequestId, UUID assignmentId) {
    }

    /** What arrived in the event (parsed by the consumer from the JSON payload, never Recruitment's classes). */
    public record Received(UUID hireId, String handoffType, UUID legalEntityId, UUID applicationId,
            UUID candidateId, UUID offerId, Integer offerVersion, UUID requisitionId, UUID matchedPersonId,
            UUID matchedEmploymentId, String familyName, String middleName, String givenName, String fullName,
            LocalDate birthDate, String genderCode, String nationalityCode, LocalDate startDate,
            String assignmentJson, boolean workPermitRequired, List<String> availableGroups,
            List<UUID> consentRefIds, String sourceChannel) {
    }

    /**
     * HR's completion of the hire. Every part is optional and defaults from the hand-off and the pulled package;
     * {@code contractTypeCode} defaults to the offer's, {@code workerCategoryCode} to EMPLOYEE. {@code genderCode} /
     * {@code nationalityCode} override the hand-off's codes for a new person (PPL-P2C-12): an invalid code of the
     * hand-off is refused with 422 {@code unknown-code} naming the field ({@code person.genderCode}), and HR sends
     * the accept again with the right code.
     */
    public record Accept(String workerCategoryCode, String employeeCategoryCode, String workingRegimeCode,
            LocalDate hireDate, AssignmentService.Attributes assignment, ContractTerms contract, SalaryTerms salary,
            String nationalIdType, String nationalId, String taxCode, String siNumber, boolean acknowledgeWarnings,
            String signatoryName, String signatoryTitle, String genderCode, String nationalityCode) {
    }

    /**
     * A non-blocking finding of the accept: {@code handoff-bank-skipped} (PPL-P2C-13, {@code reason} = the
     * validation code; HR enters the account by hand) or a warning of the bank account service. Never the account
     * number.
     */
    public record Warning(String code, String reason, String message) {
    }

    /**
     * PPL-P2C-10: HR's job change of the existing employment for an INTERNAL_TRANSFER hand-off; every part defaults
     * from the hand-off (reason TRANSFER, effective date = start date, the assignment group). {@code salary}: the new
     * agreed salary, requested as a TRANSFER salary change on the same date (its own approval).
     */
    public record Transfer(String reasonCode, LocalDate effectiveDate, AssignmentService.Attributes assignment,
            SalaryTerms salary, String signatoryName, String signatoryTitle, String comment) {
    }

    /** The prefill of the "create transfer" form; {@code compensation} only with {@code hr.compensation.view}. */
    public record TransferPrefill(UUID employmentId, String reasonCode, LocalDate effectiveDate,
            AssignmentService.Attributes assignment, HireHandoffSource.Compensation compensation) {
    }

    public record Transferred(Handoff handoff, AssignmentService.ChangeResult assignment,
            SalaryService.ChangeResult salary) {
    }

    public record Accepted(Handoff handoff, HireResult hire, boolean packagePulled, boolean bankCreated,
            List<Warning> warnings) {
    }

    private final HrDb db;
    private final HrJson json;
    private final HrOutbox outbox;
    private final HireService hires;
    private final AssignmentService assignments;
    private final SalaryService salaries;
    private final BankAccountService banks;
    private final HireHandoffSource source;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final MasterData masterData;
    private final Notifications notifications;
    private final BusinessClock clock;

    public HireHandoffService(HrDb db, HrJson json, HrOutbox outbox, HireService hires, AssignmentService assignments,
            SalaryService salaries, BankAccountService banks,
            ObjectProvider<HireHandoffSource> source, AuthorizationService authz, AuditLog audit,
            MasterData masterData, Notifications notifications, BusinessClock clock) {
        this.db = db;
        this.json = json;
        this.outbox = outbox;
        this.hires = hires;
        this.assignments = assignments;
        this.salaries = salaries;
        this.banks = banks;
        this.source = source.getIfAvailable(() -> HireHandoffSource.NONE);
        this.authz = authz;
        this.audit = audit;
        this.masterData = masterData;
        this.notifications = notifications;
        this.clock = clock;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    // ------------------------------------------------------------------------------------------------ intake

    /** {@code rec.CandidateHired} / {@code rec.InternalTransferAccepted}; false when the hire id is already known. */
    public boolean received(Received r) {
        int n = db.jdbc().sql("""
                        insert into hr.hire_handoff (tenant_id, id, handoff_type, legal_entity_id, application_id,
                               candidate_id, offer_id, offer_version, requisition_id, matched_person_id,
                               matched_employment_id, family_name, middle_name, given_name, full_name, birth_date,
                               gender_code, nationality_code, start_date, assignment, work_permit_required,
                               available_groups, consent_ref_ids, source_channel)
                        values (:t, :id, :type, :le, :app, :cand, :offer, :ov, :req, :mp, :me, :fn, :mn, :gn, :full,
                                :bd, :g, :nat, :sd, cast(:asg as jsonb), :wp, :groups, :consents, :ch)
                        on conflict (tenant_id, id) do nothing""")
                .param("t", tenant()).param("id", r.hireId()).param("type", r.handoffType())
                .param("le", r.legalEntityId()).param("app", r.applicationId()).param("cand", r.candidateId())
                .param("offer", r.offerId()).param("ov", r.offerVersion()).param("req", r.requisitionId())
                .param("mp", r.matchedPersonId()).param("me", r.matchedEmploymentId()).param("fn", r.familyName())
                .param("mn", r.middleName()).param("gn", r.givenName()).param("full", r.fullName())
                .param("bd", r.birthDate()).param("g", r.genderCode()).param("nat", r.nationalityCode())
                .param("sd", r.startDate()).param("asg", r.assignmentJson() == null ? "{}" : r.assignmentJson())
                .param("wp", r.workPermitRequired()).param("groups", r.availableGroups().toArray(String[]::new))
                .param("consents", r.consentRefIds().toArray(UUID[]::new)).param("ch", r.sourceChannel())
                .update();
        return n > 0;
    }

    /** {@code rec.HireAmended}: false when unknown or already applied (older {@code amendSeq}). */
    public boolean amended(UUID hireId, int amendSeq, Integer offerVersion, LocalDate startDate,
            String assignmentJson, List<String> changedGroups) {
        Optional<Handoff> h = find(hireId);
        if (h.isEmpty() || amendSeq <= h.get().amendSeq()) {
            return false;
        }
        if ("RECEIVED".equals(h.get().status())) {
            db.jdbc().sql("""
                            update hr.hire_handoff set amend_seq = :seq, offer_version = coalesce(:ov, offer_version),
                                   start_date = coalesce(:sd, start_date),
                                   assignment = coalesce(cast(:asg as jsonb), assignment), version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("seq", amendSeq).param("ov", offerVersion).param("sd", startDate)
                    .param("asg", assignmentJson).param("t", tenant()).param("id", hireId).update();
        } else {
            flag(h.get(), amendSeq, "AMENDED", "Recruitment amended the hire after it was processed (" + changedGroups
                    + "): apply the change in People");
        }
        return true;
    }

    /** {@code rec.HireWithdrawn}: false when unknown or already closed. */
    public boolean withdrawn(UUID hireId, String reasonCode) {
        Optional<Handoff> h = find(hireId);
        if (h.isEmpty()) {
            return false;
        }
        return switch (h.get().status()) {
            case "RECEIVED" -> db.jdbc().sql("""
                            update hr.hire_handoff set status = 'WITHDRAWN', reject_code = :rc, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("rc", reasonCode).param("t", tenant()).param("id", hireId).update() > 0;
            case "PROCESSED" -> {
                flag(h.get(), h.get().amendSeq(), "WITHDRAWN", "Recruitment withdrew the hire (" + reasonCode
                        + "): cancel the pre-hire in People");
                yield true;
            }
            default -> false;
        };
    }

    /**
     * PPL-P2C-09: never cancels nor applies by itself; flags the hand-off and notifies the holders of
     * {@code hr.employment.create} on its legal entity ({@code hr.HireHandoffNeedsReview}, in-app + e-mail, no
     * personal data in the payload).
     */
    private void flag(Handoff h, int amendSeq, String changeType, String note) {
        db.jdbc().sql("""
                        update hr.hire_handoff set needs_review = true, review_note = :note, amend_seq = :seq,
                               version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("note", note).param("seq", amendSeq).param("t", tenant()).param("id", h.hireId()).update();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("changeType", changeType);
        payload.put("startDate", h.startDate() == null ? "" : h.startDate().toString());
        try {
            notifications.send(new SendRequest(HireHandoffNotificationTemplates.EVENT_NEEDS_REVIEW, "hr",
                    new Recipients(null, List.of(Audience.permission(PeoplePermissions.EMPLOYMENT_CREATE,
                            new AuthorizationTarget.LegalEntity(h.legalEntityId())))),
                    payload, "hire_handoff", h.hireId(), "/people/hire-handoffs?review=" + h.hireId(),
                    "hire-handoff-review:" + h.hireId() + ":" + changeType + ":" + amendSeq, null));
        } catch (RuntimeException e) {
            log.warn("Review notification of hire hand-off {} failed: {}", h.hireId(), e.getMessage());
        }
    }

    // ------------------------------------------------------------------------------------------------ HR side

    @HrTransactional(readOnly = true)
    public List<Handoff> list(String status) {
        LocalDate today = clock.today();
        boolean tenantWide = authz.hasTenantWidePermission(PeoplePermissions.EMPLOYMENT_CREATE);
        return db.jdbc().sql("""
                        select * from hr.hire_handoff where tenant_id = :t and (:s::text is null or status = :s)
                         order by status = 'RECEIVED' desc, start_date nulls last, received_at""")
                .param("t", tenant()).param("s", status).query(this::map).list().stream()
                .filter(h -> tenantWide || authz.can(PeoplePermissions.EMPLOYMENT_CREATE,
                        new AuthorizationTarget.LegalEntity(h.legalEntityId()), today))
                .toList();
    }

    @HrTransactional(readOnly = true)
    public Handoff get(UUID hireId) {
        Handoff h = find(hireId).orElseThrow(() -> ApiException.notFound("Hire hand-off", hireId));
        requireScope(h);
        return h;
    }

    @HrTransactional
    public Accepted accept(UUID hireId, Accept a) {
        Handoff h = lock(hireId);
        requireScope(h);
        if (!"RECEIVED".equals(h.status())) {
            throw ApiException.conflict("handoff-not-open", "The hand-off is " + h.status());
        }
        if (!"NEW_HIRE".equals(h.handoffType())) {
            throw ApiException.unprocessable("handoff-internal-transfer", "An internal transfer is applied as an "
                    + "assignment change of the existing employment, not as a hire (GAP-021)");
        }
        Optional<HireHandoffSource.Package> pkg = source.pull(hireId);
        Map<String, Object> asg = h.assignment();
        LocalDate hireDate = a.hireDate() != null ? a.hireDate() : h.startDate();
        AssignmentService.Attributes attributes = a.assignment() != null ? a.assignment()
                : new AssignmentService.Attributes(uuid(asg, "orgUnitId"), uuid(asg, "positionId"),
                        uuid(asg, "jobTitleId"), uuid(asg, "gradeId"), uuid(asg, "managerEmploymentId"),
                        uuid(asg, "workLocationId"), null, null, decimal(asg, "fte"));
        ContractTerms contract = a.contract() != null ? a.contract() : offerContract(asg, hireDate, a);
        SalaryTerms salary = a.salary() != null ? a.salary()
                : pkg.map(HireHandoffSource.Package::compensation).map(HireHandoffService::salary).orElse(null);
        PersonInput person = null;
        if (h.matchedPersonId() == null) {
            String idType = a.nationalIdType() != null ? a.nationalIdType()
                    : pkg.map(HireHandoffSource.Package::idDocType).orElse(null);
            String idNo = a.nationalId() != null ? a.nationalId()
                    : pkg.map(HireHandoffSource.Package::idDocNumber).orElse(null);
            String tax = a.taxCode() != null ? a.taxCode() : pkg.map(HireHandoffSource.Package::taxCode).orElse(null);
            String si = a.siNumber() != null ? a.siNumber() : pkg.map(HireHandoffSource.Package::siNumber).orElse(null);
            String gender = handoffGender(a.genderCode() != null ? a.genderCode() : h.genderCode());
            String nationality = handoffNationality(a.nationalityCode() != null ? a.nationalityCode()
                    : h.nationalityCode());
            person = new PersonInput(new PersonService.PersonData(h.familyName(), h.middleName(), h.givenName(),
                    null, null, h.birthDate(), gender, nationality, null, null),
                    new PersonService.Identifiers(idType, idNo, tax, null, si, null, null, null),
                    a.acknowledgeWarnings());
        }
        HireResult result = hires.hire(new HireRequest(h.matchedPersonId(), person, null, h.legalEntityId(),
                hireDate, null, null, date(asg, "probationEndDate"),
                a.workerCategoryCode() != null ? a.workerCategoryCode() : "EMPLOYEE", a.employeeCategoryCode(),
                a.workingRegimeCode(), attributes, contract, salary, a.signatoryName(), a.signatoryTitle()),
                Origin.recruitment(hireId));
        db.jdbc().sql("""
                        update hr.hire_handoff set status = 'PROCESSED', person_id = :p, employment_id = :e,
                               processed_at = now(), processed_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("p", result.personId()).param("e", result.employmentId())
                .param("u", TenantContext.current().userAccountId()).param("t", tenant()).param("id", hireId)
                .update();
        outbox.publish(new HireHandoffProcessed(tenant(), h.legalEntityId(), hireId, HireHandoffProcessed.ACCEPTED,
                result.personId(), result.employmentId(), result.assignmentId(), result.contractId(), null, null,
                hireDate), "hire_handoff", hireId);
        List<Warning> warnings = new ArrayList<>();
        boolean bankCreated = bank(h, pkg, result.personId(), hireDate, warnings);
        audit.record(new BusinessAction("ACCEPT_HIRE_HANDOFF", "hr", "hire_handoff", hireId, h.legalEntityId(),
                details("employmentId", result.employmentId(), "packagePulled", pkg.isPresent(),
                        "bankCreated", bankCreated)));
        return new Accepted(find(hireId).orElseThrow(), result, pkg.isPresent(), bankCreated, warnings);
    }

    // ------------------------------------------------------------------------------------------------ transfer

    @HrTransactional(readOnly = true)
    public TransferPrefill transferPrefill(UUID hireId) {
        Handoff h = get(hireId);
        requireTransfer(h);
        HireHandoffSource.Compensation c = null;
        if (authz.hasTenantWidePermission(PeoplePermissions.COMPENSATION_VIEW)
                || authz.can(PeoplePermissions.COMPENSATION_VIEW,
                        new AuthorizationTarget.LegalEntity(h.legalEntityId()), clock.today())) {
            c = source.pull(hireId).map(HireHandoffSource.Package::compensation).orElse(null);
        }
        return new TransferPrefill(h.matchedEmploymentId(), "TRANSFER", h.startDate(), attributes(h.assignment()), c);
    }

    /**
     * PPL-P2C-10: applies an INTERNAL_TRANSFER as a job change of the existing employment through the assignment
     * flow (its approval and decision, BR-PPL-130), plus an optional salary change. Applied / scheduled now → the
     * hand-off is PROCESSED with {@code people.HireHandoffProcessed} ACCEPTED (assignment id); waiting for approval →
     * it stays RECEIVED with the request id and is completed by {@link #transferResolved}.
     */
    @HrTransactional
    public Transferred transfer(UUID hireId, Transfer t) {
        Handoff h = lock(hireId);
        requireScope(h);
        requireTransfer(h);
        if (h.transferRequestId() != null) {
            throw ApiException.conflict("handoff-transfer-pending",
                    "A job change of this hand-off is already waiting for approval");
        }
        String status = db.jdbc().sql("select status from hr.employment where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", h.matchedEmploymentId()).query(String.class).optional()
                .orElse(null);
        if (!"ACTIVE".equals(status)) {
            throw ApiException.unprocessable("employment-not-active", "The employment of the internal transfer is "
                    + status + ": the transfer needs an ACTIVE employment", Map.of("status", String.valueOf(status)));
        }
        LocalDate effective = t.effectiveDate() != null ? t.effectiveDate() : h.startDate();
        if (effective == null) {
            throw ApiException.unprocessable("hire-data-required", "Give the effective date of the transfer",
                    Map.of("fields", List.of("effectiveDate")));
        }
        AssignmentService.Attributes attrs = t.assignment() != null ? t.assignment() : attributes(h.assignment());
        AssignmentService.ChangeResult change = assignments.requestChange(h.matchedEmploymentId(),
                new AssignmentService.ChangeRequest(t.reasonCode() != null ? t.reasonCode() : "TRANSFER", effective,
                        null, attrs, null, null, null, t.signatoryName(), t.signatoryTitle(),
                        t.comment() != null ? t.comment() : "Recruitment internal transfer " + hireId));
        SalaryService.ChangeResult salary = t.salary() == null ? null
                : salaries.requestChange(h.matchedEmploymentId(), new SalaryService.ChangeRequest("TRANSFER", null,
                        effective, t.salary(), null, null, null, null, t.signatoryName(), t.signatoryTitle()));
        if (change.assignment() != null) {
            completeTransfer(h, change.assignment().id(), effective);
        } else {
            db.jdbc().sql("""
                            update hr.hire_handoff set transfer_request_id = :r, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("r", change.requestId()).param("t", tenant()).param("id", hireId).update();
        }
        audit.record(new BusinessAction("TRANSFER_HIRE_HANDOFF", "hr", "hire_handoff", hireId, h.legalEntityId(),
                details("employmentId", h.matchedEmploymentId(), "requestId", change.requestId(),
                        "status", change.status(), "salaryRequestId", salary == null ? null : salary.requestId())));
        return new Transferred(find(hireId).orElseThrow(), change, salary);
    }

    /**
     * The job change of a pending internal transfer completed its workflow (called by the assignment approvals in
     * the People transaction): applied → PROCESSED + ACCEPTED; closed (rejected) → the request is cleared.
     */
    @HrTransactional
    public void transferResolved(UUID proposalId, UUID assignmentId) {
        Optional<Handoff> h = db.jdbc().sql("""
                        select * from hr.hire_handoff where tenant_id = :t and transfer_request_id = :r
                           and status = 'RECEIVED' for update""")
                .param("t", tenant()).param("r", proposalId).query(this::map).optional();
        if (h.isEmpty()) {
            return;
        }
        if (assignmentId == null) {
            db.jdbc().sql("""
                            update hr.hire_handoff set transfer_request_id = null, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("t", tenant()).param("id", h.get().hireId()).update();
            return;
        }
        LocalDate effective = db.jdbc().sql("select valid_from from hr.assignment where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", assignmentId).query(LocalDate.class).optional()
                .orElse(h.get().startDate());
        completeTransfer(h.get(), assignmentId, effective);
    }

    private void completeTransfer(Handoff h, UUID assignmentId, LocalDate effective) {
        UUID person = db.jdbc().sql("select person_id from hr.employment where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", h.matchedEmploymentId()).query(UUID.class).optional()
                .orElse(h.matchedPersonId());
        db.jdbc().sql("""
                        update hr.hire_handoff set status = 'PROCESSED', person_id = :p, employment_id = :e,
                               assignment_id = :a, transfer_request_id = null, processed_at = now(),
                               processed_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("p", person).param("e", h.matchedEmploymentId()).param("a", assignmentId)
                .param("u", TenantContext.current().userAccountId()).param("t", tenant()).param("id", h.hireId())
                .update();
        outbox.publish(new HireHandoffProcessed(tenant(), h.legalEntityId(), h.hireId(), HireHandoffProcessed.ACCEPTED,
                person, h.matchedEmploymentId(), assignmentId, null, null, null, effective), "hire_handoff",
                h.hireId());
    }

    private static void requireTransfer(Handoff h) {
        if (!"INTERNAL_TRANSFER".equals(h.handoffType())) {
            throw ApiException.unprocessable("handoff-not-internal-transfer",
                    "Only an internal transfer is applied as a job change");
        }
        if (!"RECEIVED".equals(h.status())) {
            throw ApiException.conflict("handoff-not-open", "The hand-off is " + h.status());
        }
        if (h.matchedEmploymentId() == null) {
            throw ApiException.unprocessable("employment-not-active",
                    "The internal transfer names no existing employment");
        }
    }

    private static AssignmentService.Attributes attributes(Map<String, Object> asg) {
        return new AssignmentService.Attributes(uuid(asg, "orgUnitId"), uuid(asg, "positionId"),
                uuid(asg, "jobTitleId"), uuid(asg, "gradeId"), uuid(asg, "managerEmploymentId"),
                uuid(asg, "workLocationId"), null, null, decimal(asg, "fte"));
    }

    @HrTransactional
    public Handoff reject(UUID hireId, String reasonCode, String reason) {
        Handoff h = lock(hireId);
        requireScope(h);
        if (!"RECEIVED".equals(h.status())) {
            throw ApiException.conflict("handoff-not-open", "The hand-off is " + h.status());
        }
        db.jdbc().sql("""
                        update hr.hire_handoff set status = 'REJECTED', reject_code = :rc, reject_reason = :r,
                               processed_at = now(), processed_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("rc", reasonCode).param("r", reason).param("u", TenantContext.current().userAccountId())
                .param("t", tenant()).param("id", hireId).update();
        outbox.publish(new HireHandoffProcessed(tenant(), h.legalEntityId(), hireId, HireHandoffProcessed.REJECTED,
                h.matchedPersonId(), h.matchedEmploymentId(), null, null, reasonCode, reason, h.startDate()),
                "hire_handoff", hireId);
        audit.record(new BusinessAction("REJECT_HIRE_HANDOFF", "hr", "hire_handoff", hireId, h.legalEntityId(),
                details("reasonCode", reasonCode)));
        return find(hireId).orElseThrow();
    }

    /**
     * HR has handled an amendment / withdrawal flagged after processing (PPL-P2C-09): cancelled the pre-hire, started
     * a separation, or applied the change through assignment / contract / salary. The note of what was done is
     * mandatory (1..500) and audited ({@code RESOLVE_HIRE_HANDOFF_REVIEW}).
     */
    @HrTransactional
    public Handoff resolveReview(UUID hireId, String resolution) {
        String note = resolution == null ? "" : resolution.strip();
        if (note.isEmpty() || note.length() > 500) {
            throw ApiException.unprocessable("resolution-note-required",
                    "Write what was done to resolve the review (1..500 characters)",
                    Map.of("fields", List.of("resolution")));
        }
        Handoff h = lock(hireId);
        requireScope(h);
        if (!h.needsReview()) {
            throw ApiException.conflict("handoff-no-review", "The hand-off has no open review");
        }
        db.jdbc().sql("""
                        update hr.hire_handoff set needs_review = false, review_resolution = :r,
                               review_resolved_at = now(), review_resolved_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("r", note).param("u", TenantContext.current().userAccountId()).param("t", tenant())
                .param("id", hireId).update();
        audit.record(new BusinessAction("RESOLVE_HIRE_HANDOFF_REVIEW", "hr", "hire_handoff", hireId,
                h.legalEntityId(), details("reviewNote", h.reviewNote(), "resolution", note,
                        "employmentId", h.employmentId())));
        return find(hireId).orElseThrow();
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /**
     * PPL-P2C-13: the primary salary account from the pulled Bank group, from the hire date. A validation failure or
     * missing data never fails the accept: the account is skipped with {@code handoff-bank-skipped}.
     */
    private boolean bank(Handoff h, Optional<HireHandoffSource.Package> pkg, UUID personId, LocalDate hireDate,
            List<Warning> warnings) {
        if (pkg.isEmpty()) {
            return false;
        }
        HireHandoffSource.Bank b = pkg.get().bank();
        if (b == null) {
            if (h.availableGroups().contains("BANK")) {
                warnings.add(new Warning("handoff-bank-skipped", "missing",
                        "The hand-off lists a bank account but Recruitment returned none: enter it by hand"));
            }
            return false;
        }
        BankAccountService.HandoffBank r = banks.createFromHireHandoff(personId, b.bankCode(), b.accountNumber(),
                b.holderName(), hireDate);
        if (!r.created()) {
            warnings.add(new Warning("handoff-bank-skipped", r.skipCode(), "primary-exists".equals(r.skipCode())
                    ? "The person already has a primary bank account; it was kept"
                    : "The bank account of the hand-off failed validation (" + r.skipCode()
                            + "): enter it by hand"));
        }
        r.warnings().forEach(w -> warnings.add(new Warning(w.code(), null, w.message())));
        return r.created();
    }

    /** PPL-P2C-12: the gender code against Core's {@code GENDER} list, the error names the field. */
    private String handoffGender(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.strip();
        if (!masterData.isValidCode(PersonKeys.CL_GENDER, v, clock.today())) {
            throw unknownCode("person.genderCode", PersonKeys.CL_GENDER, v);
        }
        return v;
    }

    /** PPL-P2C-12: the nationality against Core's {@code core.country} (ISO 3166-1 alpha-2). */
    private String handoffNationality(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.strip().toUpperCase(java.util.Locale.ROOT);
        Map<String, MasterData.Label> countries = masterData.nationalities();
        if (!v.matches("[A-Z]{2}") || (!countries.isEmpty() && !countries.containsKey(v))) {
            throw unknownCode("person.nationalityCode", "COUNTRY", v);
        }
        return v;
    }

    private static ApiException unknownCode(String field, String list, String value) {
        return ApiException.unprocessable("unknown-code", "Code " + value + " of " + field + " is not an active "
                + "value of list " + list + ": choose the right code and accept again",
                Map.of("list", list, "value", value, "field", field, "fields", List.of(field)));
    }

    private void requireScope(Handoff h) {
        if (!authz.hasTenantWidePermission(PeoplePermissions.EMPLOYMENT_CREATE)
                && !authz.can(PeoplePermissions.EMPLOYMENT_CREATE,
                        new AuthorizationTarget.LegalEntity(h.legalEntityId()), clock.today())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "out-of-scope",
                    "The hand-off's legal entity is outside your data scope");
        }
    }

    private static ContractTerms offerContract(Map<String, Object> asg, LocalDate start, Accept a) {
        String type = (String) asg.get("contractTypeCode");
        if (type == null) {
            throw ApiException.unprocessable("hire-data-required",
                    "The offer has no contract type: give the contract terms", Map.of("fields", List.of("contract")));
        }
        Object months = asg.get("contractTermMonths");
        LocalDate end = months instanceof Number m && m.intValue() > 0 && start != null
                ? start.plusMonths(m.intValue()).minusDays(1) : null;
        Object probation = asg.get("probationDays");
        return new ContractTerms(type, start, end, probation instanceof Number p ? p.intValue() : null,
                a.signatoryName(), a.signatoryTitle(), (String) asg.get("jobLevelCode"), null,
                uuid(asg, "jobTitleId"), null, null);
    }

    private static SalaryTerms salary(HireHandoffSource.Compensation c) {
        if (c.baseSalaryAmount() == null) {
            return null;
        }
        String basis = "NET".equals(c.salaryBasis()) ? "NET" : "GROSS";
        return new SalaryTerms(basis, null, c.baseSalaryAmount(), "NET".equals(basis) ? c.agreedNetAmount() : null,
                null, null, c.currencyCode(), null, null, c.probationPct(), List.of());
    }

    private Optional<Handoff> find(UUID hireId) {
        return db.jdbc().sql("select * from hr.hire_handoff where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", hireId).query(this::map).optional();
    }

    private Handoff lock(UUID hireId) {
        return db.jdbc().sql("select * from hr.hire_handoff where tenant_id = :t and id = :id for update")
                .param("t", tenant()).param("id", hireId).query(this::map).optional()
                .orElseThrow(() -> ApiException.notFound("Hire hand-off", hireId));
    }

    private Handoff map(ResultSet rs, int n) throws SQLException {
        Array groups = rs.getArray("available_groups");
        List<String> g = groups == null ? List.of() : List.of((String[]) groups.getArray());
        return new Handoff(rs.getObject("id", UUID.class), rs.getString("handoff_type"),
                rs.getObject("legal_entity_id", UUID.class), rs.getObject("application_id", UUID.class),
                rs.getObject("offer_id", UUID.class), (Integer) rs.getObject("offer_version"),
                rs.getObject("matched_person_id", UUID.class), rs.getObject("matched_employment_id", UUID.class),
                rs.getString("family_name"), rs.getString("middle_name"), rs.getString("given_name"),
                rs.getString("full_name"), rs.getObject("birth_date", LocalDate.class), rs.getString("gender_code"),
                rs.getString("nationality_code"), rs.getObject("start_date", LocalDate.class),
                json.map(rs.getString("assignment")), rs.getBoolean("work_permit_required"), g,
                rs.getString("source_channel"), rs.getInt("amend_seq"), rs.getBoolean("needs_review"),
                rs.getString("review_note"), rs.getString("status"), rs.getObject("person_id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getString("reject_code"),
                rs.getString("reject_reason"), rs.getTimestamp("received_at").toInstant(),
                rs.getTimestamp("processed_at") == null ? null : rs.getTimestamp("processed_at").toInstant(),
                rs.getInt("version"), rs.getString("review_resolution"),
                rs.getTimestamp("review_resolved_at") == null ? null : rs.getTimestamp("review_resolved_at").toInstant(),
                rs.getObject("transfer_request_id", UUID.class), rs.getObject("assignment_id", UUID.class));
    }

    private static UUID uuid(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? null : UUID.fromString(v.toString());
    }

    private static BigDecimal decimal(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? null : new BigDecimal(v.toString());
    }

    private static LocalDate date(Map<String, Object> m, String key) {
        Object v = m.get(key);
        return v == null ? null : LocalDate.parse(v.toString());
    }

    private static Map<String, String> details(Object... kv) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                out.put(kv[i].toString(), kv[i + 1].toString());
            }
        }
        return out;
    }
}
