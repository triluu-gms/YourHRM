package vn.yourhrm.people.internal.application.assignment;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.people.api.AssignmentEvents.AssignmentChangeCancelled;
import vn.yourhrm.people.api.AssignmentEvents.AssignmentChanged;
import vn.yourhrm.people.api.AssignmentEvents.CostShare;
import vn.yourhrm.people.api.AssignmentEvents.TemporaryTransferChanged;
import vn.yourhrm.people.api.AssignmentEvents.WageProtection;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.DecisionService;
import vn.yourhrm.people.internal.application.person.WorkPermitGuard;
import vn.yourhrm.people.internal.application.integration.HireApprovalGate;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.employment.EmploymentClassificationService;
import vn.yourhrm.people.internal.application.assignment.EmploymentFacts.Employment;
import vn.yourhrm.people.internal.application.assignment.RetroFlags.Retro;
import vn.yourhrm.people.internal.domain.assignment.ChangeReason;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.people.api.SecondmentChanged;
import vn.yourhrm.people.internal.infra.assignment.AssignmentLineStore;
import vn.yourhrm.people.internal.infra.assignment.AssignmentLineStore.LineRow;
import vn.yourhrm.people.internal.infra.assignment.AssignmentRow;
import vn.yourhrm.people.internal.infra.assignment.AssignmentStore;
import vn.yourhrm.people.internal.infra.assignment.ProcessedMarkers;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;

/**
 * Date-effective assignments (EP-PPL-04; BR-PPL-030/031/032/035/037, NFR-PPL-001). {@code hr.assignment} is
 * bi-temporal: a change closes the version in force by superseding it and inserting a copy that ends the day before
 * the change, then inserts the new version, so a line never has gaps or overlaps and history is never overwritten
 * (US-PPL-033). A job change is a request with a reason (US-PPL-035) that goes through the reason's Core workflow and
 * on approval creates the new version and the decision (US-PPL-036); future-dated changes take effect through the
 * daily job and can be cancelled before (US-PPL-038); dated events carry the retro flag (US-PPL-039); temporary
 * transfers follow Art. 29 (US-PPL-040). An assignment has no pay group and no work schedule (BR-PPL-031).
 *
 * <p>Every request is kept as a proposal row (see {@link AssignmentStore}); the version it creates has the id
 * {@link #appliedIdOf(UUID)} of the proposal, so the request (appendix, consent document, wage protection) stays
 * linked to the change it produced.
 */
@Service
public class AssignmentService {

    /** Consumer name of the workflow-outcome markers of job-change proposals. */
    static final String PROPOSAL_MARKER = "hr.assignment.proposal";

    /**
     * The attributes of an assignment version, PUT-style (every version carries the full set). {@code costSplit}
     * empty = 100 % on {@code costCentreId}; {@code managerEmploymentId} null with a position = derived from the
     * manager position's incumbent (US-PPL-034); {@code fte} null = 1.
     */
    public record Attributes(UUID orgUnitId, UUID positionId, UUID jobTitleId, UUID gradeId, UUID managerEmploymentId,
            UUID locationId, UUID costCentreId, List<CostShare> costSplit, BigDecimal fte) {
    }

    /** A version with its valid time ({@code validTo} exclusive) and transaction time (known from / to). */
    public record AssignmentView(UUID id, UUID assignmentKey, UUID employmentId, String assignmentType,
            UUID legalEntityId, UUID payingLegalEntityId, UUID orgUnitId, UUID positionId, UUID jobTitleId,
            UUID gradeId, UUID managerEmploymentId, UUID locationId, UUID costCentreId, List<CostShare> costSplit,
            BigDecimal fte, String actionCode, String reasonCode, UUID decisionId, String decisionNo,
            LocalDate validFrom, LocalDate validTo, Instant knownFrom, Instant knownTo, UUID supersededBy,
            String correctionReason, String source, UUID consentDocumentId) {
    }

    /**
     * A job-change request (US-PPL-036). {@code endDate} (inclusive) only for a temporary transfer;
     * {@code noticeDate} = when the employee was told (default today); {@code contractAppendixId} = the appendix that
     * carries changed contract terms (built by the contract stream).
     */
    public record ChangeRequest(String reasonCode, LocalDate effectiveDate, LocalDate endDate, Attributes attributes,
            UUID contractAppendixId, UUID consentDocumentId, LocalDate noticeDate, String signatoryName,
            String signatoryTitle, String comment) {
    }

    /** {@code status}: PENDING_APPROVAL, APPLIED (in force) or SCHEDULED (approved, effective in the future). */
    public record ChangeResult(UUID requestId, String status, UUID workflowInstanceId, AssignmentView assignment,
            UUID decisionId, String decisionNo, List<Warning> warnings) {
    }

    private final HrDb db;
    private final AssignmentStore store;
    private final ProcessedMarkers markers;
    private final EmploymentFacts employments;
    private final EmployeeAccess access;
    private final ChangeReasonCatalogue reasons;
    private final AssignmentReferences references;
    private final TemporaryTransferPolicy transfers;
    private final DecisionService decisions;
    private final WorkflowService workflow;
    private final HrOutbox outbox;
    private final RetroFlags retro;
    private final AuditLog audit;
    private final BusinessClock clock;
    /** Integration fix F1: holds the first events of a hire that is not approved yet. */
    private final HireApprovalGate hireGate;
    /** D3: the employee category / working regime in force on a version's start, carried by AssignmentChanged v2. */
    private final EmploymentClassificationService classifications;
    /** BR-PPL-020: a foreign worker's assignment may not start or end beyond the work-permit validity. */
    private final WorkPermitGuard permits;
    /** Dev1 ppl-p2: terms of concurrent / secondment lines (BR-PPL-033/034). */
    private final AssignmentLineStore lines;

    public AssignmentService(HrDb db, AssignmentStore store, ProcessedMarkers markers, EmploymentFacts employments,
            EmployeeAccess access, ChangeReasonCatalogue reasons, AssignmentReferences references,
            TemporaryTransferPolicy transfers, DecisionService decisions, WorkflowService workflow, HrOutbox outbox,
            RetroFlags retro, AuditLog audit, BusinessClock clock, HireApprovalGate hireGate,
            EmploymentClassificationService classifications, WorkPermitGuard permits, AssignmentLineStore lines) {
        this.lines = lines;
        this.permits = permits;
        this.classifications = classifications;
        this.hireGate = hireGate;
        this.db = db;
        this.store = store;
        this.markers = markers;
        this.employments = employments;
        this.access = access;
        this.reasons = reasons;
        this.references = references;
        this.transfers = transfers;
        this.decisions = decisions;
        this.workflow = workflow;
        this.outbox = outbox;
        this.retro = retro;
        this.audit = audit;
        this.clock = clock;
    }

    /** The id of the version created by proposal {@code proposalId} (and back): an involution keeping the UUID layout. */
    public static UUID appliedIdOf(UUID proposalId) {
        return new UUID(proposalId.getMostSignificantBits(), proposalId.getLeastSignificantBits() ^ 0x0000_5EED_0000_0001L);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Internal API for the hire and opening-balance streams

    /**
     * The first PRIMARY line of an employment from {@code validFrom} (hire, opening-balance import). Runs in the
     * caller's People transaction; no permission check (the caller authorised its own request). Publishes
     * {@code people.AssignmentChanged} (change kind HIRE, {@code initialLoad} for OPENING_LOAD) now when
     * {@code validFrom} has come, otherwise the daily job publishes it on that date.
     *
     * @param decisionId the hire decision, may be null (opening balance)
     * @param source     APP, OPENING_LOAD, REC_HANDOFF or IMPORT
     */
    @HrTransactional
    public AssignmentView createInitial(UUID employmentId, Attributes attributes, LocalDate validFrom, UUID decisionId,
            String source) {
        Employment emp = employments.require(employmentId);
        if (store.current(employmentId).stream().anyMatch(r -> "PRIMARY".equals(r.assignmentType()))) {
            throw ApiException.conflict("assignment-exists", "Employment " + emp.employeeNo()
                    + " already has a primary assignment; use a job change");
        }
        var resolved = references.resolve(emp, attributes, validFrom);
        AssignmentRow row = newRow(Ids.newId(), Ids.newId(), emp, "PRIMARY", resolved.attributes(), "HIRE", null,
                decisionId, validFrom, null, source == null ? "APP" : source);
        store.insert(row);
        // F1 (integration): a hire that still waits for approval is announced by HireService on approval /
        // activation (releaseHeldInitialEvents); the due marker makes every later publisher skip this version.
        if (!validFrom.isAfter(clock.today()) && !hireGate.pending(employmentId)) {
            publishChanged(emp, row, "HIRE", null, null, "OPENING_LOAD".equals(source));
            markers.mark(AssignmentDueJob.DUE_MARKER, row.id(), "people.AssignmentChanged", "PROCESSED");
        }
        return view(store.find(row.id()).orElseThrow());
    }

    /**
     * Integration fix F1: publishes the {@code AssignmentChanged} (and temporary-transfer) events of the current
     * versions of {@code employmentId} in force on or before {@code through} that were held while the hire waited for
     * approval. Called by the hire flow on approval / activation; idempotent through the daily-job markers (a version
     * the daily job or {@link #createInitial} already published is skipped). Runs in the caller's People transaction.
     *
     * @return number of versions published
     */
    @HrTransactional
    public int releaseHeldInitialEvents(UUID employmentId, LocalDate through) {
        Employment emp = employments.require(employmentId);
        if ("CANCELLED".equals(emp.status()) || hireGate.pending(employmentId)) {
            return 0;
        }
        int n = 0;
        for (AssignmentRow row : store.current(employmentId).stream()
                .filter(r -> !r.validFrom().isAfter(through))
                .sorted(java.util.Comparator.comparing(AssignmentRow::validFrom)).toList()) {
            markers.lock(AssignmentDueJob.DUE_MARKER, row.id());
            if (markers.exists(AssignmentDueJob.DUE_MARKER, row.id())) {
                continue;
            }
            publishDue(emp, row, false);
            markers.mark(AssignmentDueJob.DUE_MARKER, row.id(), "people.AssignmentChanged", "PROCESSED");
            n++;
        }
        return n;
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Job change (US-PPL-036/038/040)

    /**
     * Dev1 ppl-p2: the terms of a separate line (BR-PPL-033 kiêm nhiệm, BR-PPL-034 biệt phái) that a version has no
     * column for.
     *
     * @param assignmentKey          an existing CONCURRENT line to change (null = a new line)
     * @param hostLegalEntityId      SECONDMENT: the receiving legal entity (required, not the employer)
     * @param payingLegalEntityId    SECONDMENT: who pays, home (default) or host
     * @param costRecharge           SECONDMENT: the home legal entity re-charges the cost to the host
     * @param allowanceComponentCode CONCURRENT: optional concurrent-position allowance (pay component code)
     * @param allowanceAmount        CONCURRENT: its monthly amount (P2, needs {@code hr.compensation.update})
     */
    public record LineTerms(UUID assignmentKey, UUID hostLegalEntityId, UUID payingLegalEntityId, boolean costRecharge,
            String allowanceComponentCode, BigDecimal allowanceAmount) {

        public static final LineTerms NONE = new LineTerms(null, null, null, false, null, null);
    }

    /** What {@link #prepare} recorded: the proposal row and its warnings. */
    private record Prepared(UUID proposalId, AssignmentRow primary, Attributes attributes, List<Warning> warnings) {
    }

    @HrTransactional
    public ChangeResult requestChange(UUID employmentId, ChangeRequest req) {
        return requestChange(employmentId, req, LineTerms.NONE);
    }

    /** A job change, or (Dev1 ppl-p2) a new / changed concurrent line or a secondment, with its line terms. */
    @HrTransactional
    public ChangeResult requestChange(UUID employmentId, ChangeRequest req, LineTerms terms) {
        access.require(PeoplePermissions.ASSIGNMENT_UPDATE, employmentId, req.effectiveDate());
        if (terms != null && terms.allowanceAmount() != null) {
            access.require(PeoplePermissions.COMPENSATION_UPDATE, employmentId, req.effectiveDate());
        }
        return submit(employmentId, reasons.require(req.reasonCode(), clock.today()), req, terms);
    }

    /**
     * Dev1 ppl-p2 (BR-PPL-121): a change a line manager initiates from MSS. The caller has already checked that the
     * employment reports to the manager and that the reason is one managers may use; the change goes through the
     * reason's approval like any other request.
     */
    @HrTransactional
    public ChangeResult requestChangeAsManager(UUID employmentId, ChangeRequest req) {
        return submit(employmentId, reasons.require(req.reasonCode(), clock.today()), req, LineTerms.NONE);
    }

    /**
     * Dev1 ppl-p2 (BR-PPL-036/039): applies a change that was approved as part of a mass change (one workflow for the
     * whole batch) or a reorg package (approved in Core): same checks as a request, no workflow of its own, one
     * individual decision. No permission check (the batch flow authorised). Runs in the caller's People transaction.
     *
     * @param reason a usable reason, or REORG for the reorg mapping
     * @param source APP (mass change) or REORG
     */
    @HrTransactional
    public Applied applyPreApproved(UUID employmentId, ChangeReason reason, ChangeRequest req, String source,
            UUID workflowInstanceId) {
        Employment emp = employments.require(employmentId);
        Prepared p = prepare(emp, reason, req, LineTerms.NONE, source);
        Applied applied = apply(p.proposalId(), workflowInstanceId);
        markers.mark(PROPOSAL_MARKER, p.proposalId(), "hr.mass_change", "PROCESSED");
        return applied;
    }

    private ChangeResult submit(UUID employmentId, ChangeReason reason, ChangeRequest req, LineTerms terms) {
        Employment emp = employments.require(employmentId);
        Prepared p = prepare(emp, reason, req, terms == null ? LineTerms.NONE : terms, "APP");
        UUID proposalId = p.proposalId();
        List<Warning> warnings = p.warnings();
        if (reason.processTypeCode() == null) {
            Applied applied = apply(proposalId, null);
            return result(proposalId, applied, null, warnings);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("employeeNo", emp.employeeNo());
        summary.put("employeeName", emp.fullName());
        summary.put("reasonCode", reason.code());
        summary.put("assignmentType", reason.assignmentType());
        summary.put("effectiveDate", req.effectiveDate().toString());
        if (req.endDate() != null) {
            summary.put("endDate", req.endDate().toString());
        }
        summary.put("orgUnitId", p.attributes().orgUnitId().toString());
        AssignmentRow primary = p.primary();
        StartResult started = workflow.start(new StartRequest(reason.processTypeCode(), "hr.assignment", proposalId,
                null, "hr.assignment:" + proposalId, null, emp.personId(), emp.legalEntityId(), primary.orgUnitId(),
                primary.locationId(), null, summary,
                Map.of("reasonCode", reason.code(), "actionCode", reason.actionCode()), Map.of()));
        audit.record(new BusinessAction("REQUEST_JOB_CHANGE", "hr", "assignment", proposalId, emp.legalEntityId(),
                Map.of("employmentId", employmentId.toString(), "reasonCode", reason.code(),
                        "effectiveDate", req.effectiveDate().toString(),
                        "workflowInstanceId", started.instanceId().toString())));
        if ("APPROVED".equals(started.status())) {
            Optional<Applied> applied = resolveProposal(proposalId, started.instanceId(), "APPROVED");
            if (applied.isPresent()) {
                return result(proposalId, applied.get(), started.instanceId(), warnings);
            }
        }
        return new ChangeResult(proposalId, "PENDING_APPROVAL", started.instanceId(), null, null, null, warnings);
    }

    /** Validates a change and records it as a proposal row (plus the line terms of a new separate line). */
    private Prepared prepare(Employment emp, ChangeReason reason, ChangeRequest req, LineTerms terms, String source) {
        LocalDate today = clock.today();
        UUID employmentId = emp.id();
        if (!emp.live()) {
            throw ApiException.unprocessable("employment-not-live", "Employment " + emp.employeeNo() + " is "
                    + emp.status());
        }
        if (!emp.covers(req.effectiveDate())) {
            throw ApiException.unprocessable("outside-employment", "The effective date is outside the employment");
        }
        AssignmentRow primary = store.primaryOn(employmentId, req.effectiveDate()).orElseThrow(() ->
                ApiException.unprocessable("no-assignment-at-date", "Employment " + emp.employeeNo()
                        + " has no primary assignment on " + req.effectiveDate()));
        if ("APPENDIX".equals(reason.documentKind()) && req.contractAppendixId() == null) {
            throw ApiException.unprocessable("appendix-required", "Change reason " + reason.code()
                    + " is issued by a contract appendix: contractAppendixId is required");
        }
        if (req.contractAppendixId() != null) {
            requireAppendix(employmentId, req.contractAppendixId());
        }
        UUID le = emp.legalEntityId();
        UUID payingLe = le;
        if (reason.secondment()) {
            if (terms.hostLegalEntityId() == null || terms.hostLegalEntityId().equals(le)) {
                throw ApiException.unprocessable("host-legal-entity-required",
                        "A secondment needs a host legal entity other than the employer");
            }
            payingLe = terms.payingLegalEntityId() == null ? le : terms.payingLegalEntityId();
            if (!payingLe.equals(le) && !payingLe.equals(terms.hostLegalEntityId())) {
                throw ApiException.unprocessable("invalid-paying-legal-entity",
                        "The paying legal entity must be the home or the host legal entity");
            }
            le = terms.hostLegalEntityId();
        }
        var resolved = references.resolve(emp, req.attributes(), req.effectiveDate(), le);
        List<Warning> warnings = new ArrayList<>(resolved.warnings());
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reasonCode", reason.code());
        payload.put("documentKind", reason.documentKind());
        payload.put("decisionTypeCode", reason.decisionTypeCode());
        payload.put("processTypeCode", reason.processTypeCode());
        put(payload, "contractAppendixId", req.contractAppendixId());
        put(payload, "signatoryName", req.signatoryName());
        put(payload, "signatoryTitle", req.signatoryTitle());
        put(payload, "comment", req.comment());
        put(payload, "previousManagerEmploymentId", primary.managerEmploymentId());
        payload.put("managerDerived", resolved.managerDerived());

        UUID key;
        LocalDate validTo = null;
        if (reason.temporaryTransfer()) {
            LocalDate end = req.endDate();
            // an overlapping transfer is refused outright, before the yearly total (which would count the overlap
            // twice and ask for a consent that cannot help)
            if (end != null && !end.isBefore(req.effectiveDate())) {
                requireNoOtherTransfer(employmentId, req.effectiveDate(), end.plusDays(1));
            }
            var check = transfers.check(emp, resolved.attributes().locationId(), req.effectiveDate(), end,
                    req.noticeDate() == null ? today : req.noticeDate(), req.consentDocumentId());
            validTo = end.plusDays(1);
            key = Ids.newId();
            put(payload, "consentDocumentId", req.consentDocumentId());
            payload.put("workingDaysInYear", check.workingDaysInStartYear());
            payload.put("wageFloorPct", check.wageProtection().newWageMinPctOfPrevious());
            payload.put("previousWageWorkingDays", check.wageProtection().previousWageWorkingDays());
        } else if (reason.secondment()) {
            // Dev1 ppl-p2 BR-PPL-034: a dated line in the host legal entity; the home employment runs on
            LocalDate end = req.endDate();
            if (end == null || end.isBefore(req.effectiveDate())) {
                throw ApiException.unprocessable("secondment-end-required",
                        "A secondment needs an end date on or after its start");
            }
            if (!emp.covers(end)) {
                throw ApiException.unprocessable("outside-employment", "The secondment ends after the employment");
            }
            requireNoOverlap(employmentId, "SECONDMENT", req.effectiveDate(), end.plusDays(1));
            validTo = end.plusDays(1);
            key = Ids.newId();
            payload.put("hostLegalEntityId", le.toString());
            payload.put("payingLegalEntityId", payingLe.toString());
            payload.put("costRecharge", terms.costRecharge());
        } else if (reason.concurrent()) {
            // Dev1 ppl-p2 BR-PPL-033: kiêm nhiệm, a further line of the same employment with its own manager and FTE
            if (terms.assignmentKey() != null) {
                AssignmentRow v = store.line(terms.assignmentKey()).stream()
                        .filter(r -> r.employmentId().equals(employmentId) && "CONCURRENT".equals(r.assignmentType()))
                        .filter(r -> r.covers(req.effectiveDate())).findFirst()
                        .orElseThrow(() -> ApiException.unprocessable("unknown-assignment-line",
                                "No concurrent assignment line " + terms.assignmentKey() + " on "
                                        + req.effectiveDate()));
                if (req.endDate() != null) {
                    throw ApiException.unprocessable("invalid-period",
                            "End a concurrent line with its end action, not with a change");
                }
                if (v.validFrom().equals(req.effectiveDate())) {
                    throw ApiException.unprocessable("assignment-version-exists", "A version already starts on "
                            + req.effectiveDate() + "; correct it or cancel it instead");
                }
                key = v.assignmentKey();
            } else {
                if (req.endDate() != null && req.endDate().isBefore(req.effectiveDate())) {
                    throw ApiException.unprocessable("invalid-period", "The end date is before the start");
                }
                validTo = req.endDate() == null ? null : req.endDate().plusDays(1);
                key = Ids.newId();
                payload.put("newLine", true);
            }
            UUID pos = resolved.attributes().positionId();
            if (pos != null && pos.equals(primary.positionId())) {
                throw ApiException.unprocessable("concurrent-same-position",
                        "The concurrent position is the employee's primary position");
            }
        } else {
            if (req.endDate() != null) {
                throw ApiException.unprocessable("invalid-period", "endDate is only allowed for a temporary transfer");
            }
            if (primary.validFrom().equals(req.effectiveDate())) {
                throw ApiException.unprocessable("assignment-version-exists", "A version already starts on "
                        + req.effectiveDate() + "; correct it or cancel it instead");
            }
            key = primary.assignmentKey();
        }
        // US-PPL-011 (AC audit 2026-12-10): the guard existed but no flow called it. A temporary transfer must end,
        // any other change must start, within the foreign worker's permit unless a renewal is recorded.
        permits.requireCoverage(employmentId, req.endDate() != null ? req.endDate() : req.effectiveDate());
        UUID proposalId = Ids.newId();
        AssignmentRow proposal = newRow(proposalId, key, emp, reason.assignmentType(), resolved.attributes(),
                reason.actionCode(), reason.code(), null, req.effectiveDate(), validTo, source,
                reason.temporaryTransfer() ? req.consentDocumentId() : null, le, payingLe);
        store.insertProposal(proposal, payload);
        if ((reason.concurrent() && terms.assignmentKey() == null) || reason.secondment()) {
            lines.insert(new LineRow(Ids.newId(), key, employmentId, reason.assignmentType(), emp.legalEntityId(),
                    le, payingLe, reason.secondment() && terms.costRecharge(),
                    reason.concurrent() ? terms.allowanceComponentCode() : null,
                    reason.concurrent() ? terms.allowanceAmount() : null, "VND", proposalId));
        }
        return new Prepared(proposalId, primary, resolved.attributes(), warnings);
    }

    /**
     * Applies (APPROVED) or closes (any other outcome) a job-change proposal once its workflow completed; idempotent
     * per proposal. Runs in the People transaction of the caller (the workflow listener opens a new one).
     *
     * @return the change applied by THIS call (empty when already handled or not approved)
     */
    @HrTransactional
    public Optional<Applied> resolveProposal(UUID proposalId, UUID workflowInstanceId, String outcome) {
        markers.lock(PROPOSAL_MARKER, proposalId);
        if (markers.exists(PROPOSAL_MARKER, proposalId)) {
            return Optional.empty();
        }
        if (!"APPROVED".equals(outcome)) {
            store.find(proposalId).flatMap(store::proposalPayload).orElseThrow(() ->
                    ApiException.notFound("Assignment change request", proposalId));
            markers.mark(PROPOSAL_MARKER, proposalId, "core.WorkflowCompleted", "SKIPPED");
            return Optional.empty();
        }
        Applied applied = apply(proposalId, workflowInstanceId);
        markers.mark(PROPOSAL_MARKER, proposalId, "core.WorkflowCompleted", "PROCESSED");
        return Optional.of(applied);
    }

    /**
     * Integration fix F4 (BR-PPL-055, US-PPL-053): a signed contract appendix that changes assignment terms (org unit,
     * position, job title, work location; ids) creates the new PRIMARY version itself, linked to the appendix (document
     * kind APPENDIX: no decision, no workflow; the signed appendix is the agreement). Unchanged attributes are carried
     * over from the version in force; the reference checks of a job change apply ({@link AssignmentReferences}). The
     * reason is LOCATION_CHANGE (location only), TRANSFER (org unit) or JOB_TITLE_CHANGE. Runs in the caller's People
     * transaction, no permission check (the appendix flow authorised).
     */
    @HrTransactional
    public Applied applyFromAppendix(UUID employmentId, UUID appendixId, LocalDate effectiveDate, UUID orgUnitId,
            UUID positionId, UUID jobTitleId, UUID locationId) {
        Employment emp = employments.require(employmentId);
        if (!emp.live() || !emp.covers(effectiveDate)) {
            throw ApiException.unprocessable("outside-employment", "The appendix effective date is outside employment "
                    + emp.employeeNo());
        }
        AssignmentRow primary = store.primaryOn(employmentId, effectiveDate).orElseThrow(() ->
                ApiException.unprocessable("no-assignment-at-date", "Employment " + emp.employeeNo()
                        + " has no primary assignment on " + effectiveDate));
        if (primary.validFrom().equals(effectiveDate)) {
            throw ApiException.unprocessable("assignment-version-exists", "A version already starts on "
                    + effectiveDate + "; the appendix cannot add another one");
        }
        boolean positionChanged = positionId != null && !positionId.equals(primary.positionId());
        Attributes attributes = new Attributes(orgUnitId != null ? orgUnitId : primary.orgUnitId(),
                positionId != null ? positionId : primary.positionId(),
                jobTitleId != null ? jobTitleId : primary.jobTitleId(), primary.gradeId(),
                positionChanged ? null : primary.managerEmploymentId(),
                locationId != null ? locationId : primary.locationId(), primary.costCentreId(), primary.costSplit(),
                primary.fte());
        var resolved = references.resolve(emp, attributes, effectiveDate);
        String reasonCode = orgUnitId != null && !orgUnitId.equals(primary.orgUnitId()) ? "TRANSFER"
                : orgUnitId == null && positionId == null && jobTitleId == null ? "LOCATION_CHANGE" : "JOB_TITLE_CHANGE";
        String actionCode = ChangeReason.DEFAULTS.stream().filter(r -> r.code().equals(reasonCode))
                .map(ChangeReason::actionCode).findFirst().orElse(reasonCode);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reasonCode", reasonCode);
        payload.put("documentKind", "APPENDIX");
        payload.put("contractAppendixId", appendixId.toString());
        put(payload, "previousManagerEmploymentId", primary.managerEmploymentId());
        payload.put("managerDerived", resolved.managerDerived());
        UUID proposalId = Ids.newId();
        store.insertProposal(newRow(proposalId, primary.assignmentKey(), emp, "PRIMARY", resolved.attributes(),
                actionCode, reasonCode, null, effectiveDate, null, "APP"), payload);
        Applied applied = apply(proposalId, null);
        markers.mark(PROPOSAL_MARKER, proposalId, "people.ContractChanged", "PROCESSED");
        return applied;
    }

    /** What applying a proposal produced. */
    public record Applied(AssignmentRow row, Employment employment, UUID decisionId, String decisionNo,
            boolean inForce) {
    }

    private Applied apply(UUID proposalId, UUID workflowInstanceId) {
        AssignmentRow p = store.find(proposalId).orElseThrow(() ->
                ApiException.notFound("Assignment change request", proposalId));
        Map<String, Object> x = store.proposalPayload(p).orElseThrow(() ->
                ApiException.notFound("Assignment change request", proposalId));
        Employment emp = employments.require(p.employmentId());
        LocalDate d = p.validFrom();
        if (!emp.live() || !emp.covers(d)) {
            throw ApiException.unprocessable("outside-employment", "Employment " + emp.employeeNo()
                    + " no longer covers " + d + " (" + emp.status() + ")");
        }
        UUID decisionId = null;
        String decisionNo = null;
        String documentKind = (String) x.get("documentKind");
        if (documentKind != null && documentKind.startsWith("DECISION")) {
            var decision = decisions.issue(new DecisionService.Issue(emp.legalEntityId(),
                    (String) x.get("decisionTypeCode"), emp.id(), d, (String) x.get("signatoryName"),
                    (String) x.get("signatoryTitle"), workflowInstanceId));
            decisionId = decision.id();
            decisionNo = decision.decisionNo();
        }
        AssignmentRow row = new AssignmentRow(appliedIdOf(proposalId), p.assignmentKey(), p.employmentId(),
                p.assignmentType(), p.legalEntityId(), p.payingLegalEntityId(), p.positionId(), p.orgUnitId(),
                p.jobTitleId(), p.gradeId(), p.managerEmploymentId(), p.locationId(), p.costCentreId(), p.costSplit(),
                p.fte(), p.actionCode(), p.reasonCode(), decisionId, d, p.validTo(), p.source(), null, null, null,
                null, consentOf(p));
        boolean newConcurrentLine = "CONCURRENT".equals(p.assignmentType()) && store.line(p.assignmentKey()).isEmpty();
        if ("TEMP_TRANSFER".equals(p.assignmentType())) {
            requireNoOtherTransfer(emp.id(), d, p.validTo());
            store.insert(row);
        } else if ("SECONDMENT".equals(p.assignmentType())) {
            requireNoOverlap(emp.id(), "SECONDMENT", d, p.validTo());
            store.insert(row);
        } else if (newConcurrentLine) {
            store.insert(row);
        } else {
            List<AssignmentRow> line = store.line(p.assignmentKey());
            AssignmentRow v = line.stream().filter(r -> r.covers(d)).findFirst().orElseThrow(() ->
                    ApiException.unprocessable("no-assignment-at-date", "Employment " + emp.employeeNo()
                            + " has no primary assignment on " + d));
            if (v.validFrom().equals(d)) {
                throw ApiException.unprocessable("assignment-version-exists", "A version already starts on " + d);
            }
            store.replace(v.id(), null, v.withId(Ids.newId()).withPeriod(v.validFrom(), d));
            row = row.withPeriod(d, v.validTo());
            store.insert(row);
        }
        audit.record(new BusinessAction("APPLY_JOB_CHANGE", "hr", "assignment", row.id(), emp.legalEntityId(),
                details("employmentId", emp.id(), "requestId", proposalId, "reasonCode", p.reasonCode(),
                        "decisionNo", decisionNo, "workflowInstanceId", workflowInstanceId)));
        boolean inForce = !d.isAfter(clock.today());
        if (inForce) {
            publishDue(emp, row, false);
        }
        return new Applied(row, emp, decisionId, decisionNo, inForce);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Correction and cancellation (US-PPL-037/038)

    /**
     * Corrects a version (a data error, US-PPL-037): it is superseded with {@code reason} and replaced by a version
     * with the same validity and the corrected attributes. The superseded version stays queryable as known before.
     */
    @HrTransactional
    public AssignmentView correct(UUID employmentId, UUID assignmentId, String reason, Attributes attributes) {
        access.require(PeoplePermissions.ASSIGNMENT_UPDATE, employmentId, clock.today());
        AssignmentRow v = currentVersion(employmentId, assignmentId);
        requireReason(reason);
        Employment emp = employments.require(employmentId);
        var resolved = references.resolve(emp, attributes, v.validFrom());
        Attributes a = resolved.attributes();
        AssignmentRow replacement = new AssignmentRow(Ids.newId(), v.assignmentKey(), v.employmentId(),
                v.assignmentType(), v.legalEntityId(), v.payingLegalEntityId(), a.positionId(), a.orgUnitId(),
                a.jobTitleId(), a.gradeId(), a.managerEmploymentId(), a.locationId(), a.costCentreId(), a.costSplit(),
                a.fte(), v.actionCode(), v.reasonCode(), v.decisionId(), v.validFrom(), v.validTo(), v.source(), null,
                null, null, reason, consentForView(v));
        store.replace(v.id(), reason, replacement);
        audit.record(new BusinessAction("CORRECT", "hr", "assignment", replacement.id(), emp.legalEntityId(),
                details("employmentId", employmentId, "supersededId", v.id(), "reason", reason)));
        if (!v.validFrom().isAfter(clock.today())) {
            publishChanged(emp, replacement, "CORRECTION", v.managerEmploymentId(), null, false);
        }
        return view(store.find(replacement.id()).orElseThrow());
    }

    /**
     * Cancels an approved change before its effective date (US-PPL-038): the future version is superseded, the
     * version before it runs on, its decision is cancelled and {@code people.AssignmentChangeCancelled} is published.
     */
    @HrTransactional
    public AssignmentView cancelFutureChange(UUID employmentId, UUID assignmentId, String reason) {
        access.require(PeoplePermissions.ASSIGNMENT_UPDATE, employmentId, clock.today());
        AssignmentRow f = currentVersion(employmentId, assignmentId);
        requireReason(reason);
        if (!f.validFrom().isAfter(clock.today())) {
            throw ApiException.unprocessable("change-already-effective", "The change took effect on "
                    + f.validFrom() + "; correct it or make a new change instead");
        }
        Employment emp = employments.require(employmentId);
        List<AssignmentRow> line = store.line(f.assignmentKey());
        Optional<AssignmentRow> previous = line.stream().filter(r -> f.validFrom().equals(r.validTo())).findFirst();
        if (previous.isEmpty() && "PRIMARY".equals(f.assignmentType())) {
            throw ApiException.unprocessable("cannot-cancel-first-version",
                    "The first version of an employment's primary assignment is cancelled with the hire");
        }
        store.supersede(f.id(), "CANCELLED: " + reason);
        previous.ifPresent(p -> store.replace(p.id(), null, p.withId(Ids.newId()).withPeriod(p.validFrom(),
                f.validTo())));
        if (f.decisionId() != null) {
            decisions.find(f.decisionId()).filter(dd -> !"CANCELLED".equals(dd.status()))
                    .ifPresent(dd -> decisions.cancel(dd.id(), dd.version()));
        }
        TenantContext ctx = TenantContext.current();
        outbox.publish(new AssignmentChangeCancelled(ctx.tenantId(), emp.legalEntityId(), emp.personId(), emp.id(),
                f.validFrom(), f.id(), f.assignmentKey(), f.assignmentType(), f.reasonCode(), f.decisionId(), reason));
        if ("TEMP_TRANSFER".equals(f.assignmentType())) {
            Map<String, Object> x = proposalOf(f).orElse(Map.of());
            outbox.publish(transferEvent(emp, f, "CANCELLED", x, Retro.NO));
        }
        if ("SECONDMENT".equals(f.assignmentType()) && previous.isEmpty()) {
            outbox.publish(secondmentEvent(emp, f, "CANCELLED", Retro.NO));
        }
        audit.record(new BusinessAction("CANCEL_JOB_CHANGE", "hr", "assignment", f.id(), emp.legalEntityId(),
                details("employmentId", employmentId, "reason", reason)));
        return view(store.find(f.id()).orElseThrow());
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Queries (US-PPL-037; NFR-PPL-001)

    /**
     * Versions valid on {@code asOf}: as currently known, or as known just before {@code knownBefore} (exclusive).
     */
    @HrTransactional(readOnly = true)
    public List<AssignmentView> asOf(UUID employmentId, LocalDate asOf, Instant knownBefore) {
        access.require(PeoplePermissions.EMPLOYEE_VIEW, employmentId, asOf);
        return views(store.asOf(employmentId, asOf, knownBefore));
    }

    /** Every version ever recorded, corrections and superseded versions included, with known-from / known-to. */
    @HrTransactional(readOnly = true)
    public List<AssignmentView> history(UUID employmentId) {
        access.require(PeoplePermissions.EMPLOYEE_VIEW, employmentId, clock.today());
        return views(store.history(employmentId));
    }

    @HrTransactional(readOnly = true)
    public AssignmentView get(UUID employmentId, UUID assignmentId) {
        AssignmentRow r = store.find(assignmentId).filter(x -> x.employmentId().equals(employmentId))
                .filter(x -> store.proposalPayload(x).isEmpty())
                .orElseThrow(() -> ApiException.notFound("Assignment", assignmentId));
        access.require(PeoplePermissions.EMPLOYEE_VIEW, employmentId, r.validFrom());
        return view(r);
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Events (also used by the daily job)

    /**
     * Publishes the events of a version that is in force: {@code AssignmentChanged} and, for a temporary transfer,
     * {@code TemporaryTransferChanged} STARTED (and ENDED when it is already over).
     */
    void publishDue(Employment emp, AssignmentRow row, boolean fromJob) {
        Map<String, Object> x = proposalOf(row).orElse(Map.of());
        String kind = store.line(row.assignmentKey()).stream().anyMatch(r -> row.validFrom().equals(r.validTo()))
                || !"PRIMARY".equals(row.assignmentType()) ? "CHANGE" : "HIRE";
        UUID previousManager = x.get("previousManagerEmploymentId") == null ? null
                : UUID.fromString(x.get("previousManagerEmploymentId").toString());
        UUID appendix = x.get("contractAppendixId") == null ? null
                : UUID.fromString(x.get("contractAppendixId").toString());
        Retro r = publishChanged(emp, row, kind, previousManager, appendix, "OPENING_LOAD".equals(row.source()));
        if ("TEMP_TRANSFER".equals(row.assignmentType())) {
            outbox.publish(transferEvent(emp, row, "STARTED", x, r));
            if (!fromJob && row.validTo() != null && !row.validTo().isAfter(clock.today())) {
                outbox.publish(transferEvent(emp, row, "ENDED", x, retro.of(emp.legalEntityId(), row.validTo())));
                markers.mark(AssignmentDueJob.ENDED_MARKER, row.id(), "people.TemporaryTransferChanged", "PROCESSED");
            }
        }
        if ("SECONDMENT".equals(row.assignmentType()) && isFirstVersion(row)) {
            outbox.publish(secondmentEvent(emp, row, "STARTED", r));
            if (!fromJob && row.validTo() != null && !row.validTo().isAfter(clock.today())) {
                outbox.publish(secondmentEvent(emp, row, "ENDED", retro.of(emp.legalEntityId(), row.validTo())));
                markers.mark(AssignmentDueJob.ENDED_MARKER, row.id(), "people.SecondmentChanged", "PROCESSED");
            }
        }
    }

    void publishTransferEnded(Employment emp, AssignmentRow row) {
        Map<String, Object> x = proposalOf(row).orElse(Map.of());
        outbox.publish(transferEvent(emp, row, "ENDED", x, retro.of(emp.legalEntityId(), row.validTo())));
    }

    /**
     * Dev1 ppl-p2: the end event of a dated line whose last day has passed (daily job): TemporaryTransferChanged or
     * SecondmentChanged ENDED; nothing for other types.
     *
     * @return the event type published, or null
     */
    String publishLineEnded(Employment emp, AssignmentRow row) {
        if ("TEMP_TRANSFER".equals(row.assignmentType())) {
            publishTransferEnded(emp, row);
            return "people.TemporaryTransferChanged";
        }
        if ("SECONDMENT".equals(row.assignmentType())) {
            outbox.publish(secondmentEvent(emp, row, "ENDED", retro.of(emp.legalEntityId(), row.validTo())));
            return "people.SecondmentChanged";
        }
        return null;
    }

    /** Is {@code row} the first version of its line (no version ends where it starts)? */
    private boolean isFirstVersion(AssignmentRow row) {
        return store.line(row.assignmentKey()).stream().noneMatch(v -> row.validFrom().equals(v.validTo()));
    }

    private SecondmentChanged secondmentEvent(Employment emp, AssignmentRow row, String status, Retro r) {
        TenantContext ctx = TenantContext.current();
        boolean recharge = lines.find(row.assignmentKey()).map(LineRow::costRecharge).orElse(false);
        LocalDate effective = "ENDED".equals(status) ? row.validTo() : row.validFrom();
        return new SecondmentChanged(ctx.tenantId(), emp.legalEntityId(), emp.personId(), emp.id(), effective, status,
                row.id(), row.assignmentKey(), row.legalEntityId(), row.payingLegalEntityId(), recharge,
                row.validFrom(), row.validTo() == null ? null : row.validTo().minusDays(1), row.orgUnitId(),
                row.positionId(), row.jobTitleId(), row.decisionId(), r.retro(), r.earliestAffectedPeriod());
    }

    private Retro publishChanged(Employment emp, AssignmentRow row, String kind, UUID previousManager, UUID appendix,
            boolean initialLoad) {
        Retro r = initialLoad ? Retro.NO : retro.of(emp.legalEntityId(), row.validFrom());
        String decisionNo = row.decisionId() == null ? null
                : decisions.find(row.decisionId()).map(DecisionService.Decision::decisionNo).orElse(null);
        TenantContext ctx = TenantContext.current();
        var values = classifications.valuesOn(emp.id(), row.validFrom());
        outbox.publish(new AssignmentChanged(ctx.tenantId(), emp.legalEntityId(), emp.personId(), emp.id(),
                row.validFrom(), kind, row.id(), row.assignmentKey(), row.assignmentType(), row.actionCode(),
                row.reasonCode(), row.orgUnitId(), row.positionId(), row.jobTitleId(), row.gradeId(),
                row.managerEmploymentId(), previousManager, row.locationId(), row.costCentreId(), row.costSplit(),
                row.fte(), row.validFrom(), row.validTo(), row.decisionId(), decisionNo, appendix, r.retro(),
                r.earliestAffectedPeriod(), initialLoad, values.employeeCategoryCode(), values.workingRegimeCode()));
        return r;
    }

    private TemporaryTransferChanged transferEvent(Employment emp, AssignmentRow row, String status,
            Map<String, Object> x, Retro r) {
        TenantContext ctx = TenantContext.current();
        WageProtection protection = x.get("wageFloorPct") == null ? null
                : new WageProtection(((Number) x.get("previousWageWorkingDays")).intValue(),
                        new BigDecimal(x.get("wageFloorPct").toString()), true);
        int days = x.get("workingDaysInYear") == null ? 0 : ((Number) x.get("workingDaysInYear")).intValue();
        UUID consent = row.consentDocumentId() != null ? row.consentDocumentId()
                : x.get("consentDocumentId") == null ? null : UUID.fromString(x.get("consentDocumentId").toString());
        LocalDate effective = "ENDED".equals(status) ? row.validTo() : row.validFrom();
        return new TemporaryTransferChanged(ctx.tenantId(), emp.legalEntityId(), emp.personId(), emp.id(), effective,
                status, row.id(), row.assignmentKey(), row.validFrom(),
                row.validTo() == null ? null : row.validTo().minusDays(1), row.orgUnitId(), row.positionId(),
                row.jobTitleId(), days, consent, protection, r.retro(), r.earliestAffectedPeriod());
    }

    /** The request payload behind an applied version, when it came from a request. */
    private Optional<Map<String, Object>> proposalOf(AssignmentRow row) {
        return store.find(appliedIdOf(row.id())).filter(p -> p.employmentId().equals(row.employmentId()))
                .flatMap(store::proposalPayload);
    }

    // ---------------------------------------------------------------------------------------------------------------

    private ChangeResult result(UUID proposalId, Applied a, UUID instanceId, List<Warning> warnings) {
        return new ChangeResult(proposalId, a.inForce() ? "APPLIED" : "SCHEDULED", instanceId,
                view(store.find(a.row().id()).orElseThrow()), a.decisionId(), a.decisionNo(), warnings);
    }

    private AssignmentRow currentVersion(UUID employmentId, UUID assignmentId) {
        AssignmentRow r = store.find(assignmentId).filter(x -> x.employmentId().equals(employmentId))
                .filter(x -> store.proposalPayload(x).isEmpty())
                .orElseThrow(() -> ApiException.notFound("Assignment", assignmentId));
        if (r.supersededAt() != null) {
            throw ApiException.conflict("assignment-superseded", "Assignment version " + assignmentId
                    + " has been superseded; act on the current version");
        }
        return r;
    }

    private void requireNoOtherTransfer(UUID employmentId, LocalDate from, LocalDate toExclusive) {
        boolean overlap = store.current(employmentId).stream()
                .filter(r -> "TEMP_TRANSFER".equals(r.assignmentType()))
                .anyMatch(r -> r.validFrom().isBefore(toExclusive)
                        && (r.validTo() == null || r.validTo().isAfter(from)));
        if (overlap) {
            throw ApiException.unprocessable("temp-transfer-overlap",
                    "Another temporary transfer of this employment overlaps the period");
        }
    }

    /** Dev1 ppl-p2: no two lines of {@code type} of an employment overlap (secondments). */
    private void requireNoOverlap(UUID employmentId, String type, LocalDate from, LocalDate toExclusive) {
        boolean overlap = store.current(employmentId).stream()
                .filter(r -> type.equals(r.assignmentType()))
                .anyMatch(r -> (toExclusive == null || r.validFrom().isBefore(toExclusive))
                        && (r.validTo() == null || r.validTo().isAfter(from)));
        if (overlap) {
            throw ApiException.unprocessable(type.toLowerCase(java.util.Locale.ROOT).replace('_', '-') + "-overlap",
                    "Another " + type.toLowerCase(java.util.Locale.ROOT) + " line of this employment overlaps the period");
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Dev1 ppl-p2: concurrent and secondment lines (BR-PPL-033/034)

    /**
     * A concurrent / secondment line with its terms and its current versions. {@code allowanceAmount} is null unless
     * the caller holds {@code hr.compensation.view} ({@code allowanceVisible}).
     */
    public record LineView(UUID assignmentKey, String assignmentType, UUID homeLegalEntityId, UUID hostLegalEntityId,
            UUID payingLegalEntityId, boolean costRecharge, String allowanceComponentCode, BigDecimal allowanceAmount,
            String allowanceCurrencyCode, boolean allowanceVisible, List<AssignmentView> versions) {
    }

    @HrTransactional(readOnly = true)
    public List<LineView> lines(UUID employmentId) {
        LocalDate today = clock.today();
        access.require(PeoplePermissions.EMPLOYEE_VIEW, employmentId, today);
        boolean pay = access.can(PeoplePermissions.COMPENSATION_VIEW, employmentId, today);
        List<AssignmentRow> current = store.current(employmentId);
        List<LineView> out = new ArrayList<>();
        for (LineRow l : lines.ofEmployment(employmentId)) {
            List<AssignmentRow> versions = current.stream().filter(r -> r.assignmentKey().equals(l.assignmentKey()))
                    .toList();
            if (versions.isEmpty()) {
                continue;   // requested, not approved (or rejected / cancelled)
            }
            out.add(new LineView(l.assignmentKey(), l.assignmentType(), l.homeLegalEntityId(), l.hostLegalEntityId(),
                    l.payingLegalEntityId(), l.costRecharge(), l.allowanceComponentCode(),
                    pay ? l.allowanceAmount() : null, l.allowanceCurrencyCode(), pay, views(versions)));
        }
        if (pay && out.stream().anyMatch(v -> v.allowanceAmount() != null)) {
            Employment emp = employments.require(employmentId);
            audit.record(new BusinessAction("VIEW_CONCURRENT_ALLOWANCE", "hr", "assignment_line", employmentId,
                    emp.legalEntityId(), Map.of("employmentId", employmentId.toString())));
        }
        return out;
    }

    /**
     * Ends a concurrent or secondment line on {@code lastDay} (inclusive): the version in force is closed at
     * {@code lastDay + 1}; later versions of the line must be cancelled first. The end of a secondment that has
     * already passed publishes {@code SecondmentChanged} ENDED now, otherwise the daily job does on the day after.
     */
    @HrTransactional
    public AssignmentView endLine(UUID employmentId, UUID assignmentKey, LocalDate lastDay, String reason) {
        access.require(PeoplePermissions.ASSIGNMENT_UPDATE, employmentId, lastDay);
        requireReason(reason);
        Employment emp = employments.require(employmentId);
        List<AssignmentRow> line = store.line(assignmentKey).stream()
                .filter(r -> r.employmentId().equals(employmentId)).toList();
        AssignmentRow v = line.stream().filter(r -> r.covers(lastDay)).findFirst()
                .orElseThrow(() -> ApiException.unprocessable("unknown-assignment-line",
                        "No line " + assignmentKey + " of this employment is in force on " + lastDay));
        if (!"CONCURRENT".equals(v.assignmentType()) && !"SECONDMENT".equals(v.assignmentType())) {
            throw ApiException.unprocessable("not-a-separate-line",
                    "Only a concurrent or a secondment line is ended this way");
        }
        LocalDate end = lastDay.plusDays(1);
        if (line.stream().anyMatch(r -> r.validFrom().isAfter(lastDay))) {
            throw ApiException.unprocessable("later-version-exists",
                    "The line has a version after " + lastDay + "; cancel it first");
        }
        if (v.validTo() != null && !v.validTo().isAfter(end)) {
            throw ApiException.unprocessable("invalid-period", "The line already ends on or before " + lastDay);
        }
        AssignmentRow closed = v.withId(Ids.newId()).withPeriod(v.validFrom(), end).withCorrectionReason(null);
        store.replace(v.id(), "ENDED: " + reason, closed);
        audit.record(new BusinessAction("END_ASSIGNMENT_LINE", "hr", "assignment", closed.id(), emp.legalEntityId(),
                details("employmentId", employmentId, "assignmentKey", assignmentKey, "lastDay", lastDay,
                        "reason", reason)));
        if (!v.validFrom().isAfter(clock.today())) {
            publishChanged(emp, closed, "CHANGE", null, null, false);
            markers.mark(AssignmentDueJob.DUE_MARKER, closed.id(), "people.AssignmentChanged", "PROCESSED");
            if (!end.isAfter(clock.today())) {
                String type = publishLineEnded(emp, closed);
                if (type != null) {
                    markers.mark(AssignmentDueJob.ENDED_MARKER, closed.id(), type, "PROCESSED");
                }
            }
        }
        return view(store.find(closed.id()).orElseThrow());
    }

    /** Sets or clears the concurrent-position allowance of a line (needs {@code hr.compensation.update}). */
    @HrTransactional
    public LineView updateAllowance(UUID employmentId, UUID assignmentKey, String componentCode, BigDecimal amount) {
        access.require(PeoplePermissions.COMPENSATION_UPDATE, employmentId, clock.today());
        LineRow l = lines.find(assignmentKey).filter(x -> x.employmentId().equals(employmentId))
                .filter(x -> "CONCURRENT".equals(x.assignmentType()))
                .orElseThrow(() -> ApiException.notFound("Concurrent assignment line", assignmentKey));
        if (amount != null && amount.signum() < 0) {
            throw ApiException.unprocessable("invalid-amount", "The allowance cannot be negative");
        }
        lines.updateAllowance(l.assignmentKey(), amount == null ? null : componentCode, amount);
        Employment emp = employments.require(employmentId);
        audit.record(new BusinessAction("CHANGE_CONCURRENT_ALLOWANCE", "hr", "assignment_line", l.id(),
                emp.legalEntityId(), details("employmentId", employmentId, "assignmentKey", assignmentKey,
                        "componentCode", componentCode)));
        return lines(employmentId).stream().filter(x -> x.assignmentKey().equals(assignmentKey)).findFirst()
                .orElseThrow(() -> ApiException.notFound("Concurrent assignment line", assignmentKey));
    }

    private void requireAppendix(UUID employmentId, UUID appendixId) {
        boolean ok = db.jdbc().sql("""
                        select exists (select 1 from hr.contract_appendix a
                                         join hr.contract c on c.tenant_id = a.tenant_id and c.id = a.contract_id
                                        where a.tenant_id = :t and a.id = :a and c.employment_id = :e
                                          and a.status <> 'CANCELLED')""")
                .param("t", TenantContext.current().tenantId()).param("a", appendixId).param("e", employmentId)
                .query(Boolean.class).single();
        if (!ok) {
            throw ApiException.unprocessable("unknown-appendix", "Contract appendix " + appendixId
                    + " does not exist for this employment");
        }
    }

    private static void requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required");
        }
        if (reason.startsWith(AssignmentStore.PROPOSAL_PREFIX.trim())) {
            throw ApiException.unprocessable("invalid-reason", "The reason may not start with PROPOSAL");
        }
    }

    private static AssignmentRow newRow(UUID id, UUID key, Employment emp, String type, Attributes a, String action,
            String reasonCode, UUID decisionId, LocalDate from, LocalDate to, String source) {
        return newRow(id, key, emp, type, a, action, reasonCode, decisionId, from, to, source, null);
    }

    private static AssignmentRow newRow(UUID id, UUID key, Employment emp, String type, Attributes a, String action,
            String reasonCode, UUID decisionId, LocalDate from, LocalDate to, String source, UUID consentDocumentId) {
        return newRow(id, key, emp, type, a, action, reasonCode, decisionId, from, to, source, consentDocumentId,
                emp.legalEntityId(), emp.legalEntityId());
    }

    /** {@code le} / {@code payingLe}: the host and paying legal entity (a secondment's differ from the employer). */
    private static AssignmentRow newRow(UUID id, UUID key, Employment emp, String type, Attributes a, String action,
            String reasonCode, UUID decisionId, LocalDate from, LocalDate to, String source, UUID consentDocumentId,
            UUID le, UUID payingLe) {
        return new AssignmentRow(id, key, emp.id(), type, le, payingLe, a.positionId(),
                a.orgUnitId(), a.jobTitleId(), a.gradeId(), a.managerEmploymentId(), a.locationId(), a.costCentreId(),
                a.costSplit(), a.fte() == null ? BigDecimal.ONE : a.fte(), action, reasonCode, decisionId, from, to,
                source, null, null, null, null, consentDocumentId);
    }

    /**
     * The consent of a temporary-transfer proposal: its own column, else (requests made before the column existed)
     * the request payload.
     */
    private UUID consentOf(AssignmentRow proposal) {
        if (!"TEMP_TRANSFER".equals(proposal.assignmentType())) {
            return null;
        }
        if (proposal.consentDocumentId() != null) {
            return proposal.consentDocumentId();
        }
        Object c = store.proposalPayload(proposal).map(m -> m.get("consentDocumentId")).orElse(null);
        return c == null ? null : UUID.fromString(c.toString());
    }

    private static void put(Map<String, Object> m, String k, Object v) {
        if (v != null) {
            m.put(k, v instanceof UUID u ? u.toString() : v instanceof LocalDate d ? d.toString() : v);
        }
    }

    private static Map<String, String> details(Object... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                m.put(kv[i].toString(), kv[i + 1].toString());
            }
        }
        return m;
    }

    AssignmentView view(AssignmentRow r) {
        return views(List.of(r)).getFirst();
    }

    private List<AssignmentView> views(List<AssignmentRow> rows) {
        Map<UUID, String> numbers = decisionNumbers(rows.stream().map(AssignmentRow::decisionId)
                .filter(java.util.Objects::nonNull).collect(Collectors.toSet()));
        List<AssignmentView> out = new ArrayList<>();
        for (AssignmentRow r : rows) {
            out.add(new AssignmentView(r.id(), r.assignmentKey(), r.employmentId(), r.assignmentType(),
                    r.legalEntityId(), r.payingLegalEntityId(), r.orgUnitId(), r.positionId(), r.jobTitleId(),
                    r.gradeId(), r.managerEmploymentId(), r.locationId(), r.costCentreId(), r.costSplit(), r.fte(),
                    r.actionCode(), r.reasonCode(), r.decisionId(), numbers.get(r.decisionId()), r.validFrom(),
                    r.validTo(), r.recordedAt(), r.supersededAt(), r.supersededBy(), r.correctionReason(),
                    r.source(), consentForView(r)));
        }
        return out;
    }

    /** Versions applied before the column existed carry the consent only in their request payload. */
    private UUID consentForView(AssignmentRow r) {
        if (r.consentDocumentId() != null || !"TEMP_TRANSFER".equals(r.assignmentType())) {
            return r.consentDocumentId();
        }
        Object c = proposalOf(r).map(m -> m.get("consentDocumentId")).orElse(null);
        return c == null ? null : UUID.fromString(c.toString());
    }

    private Map<UUID, String> decisionNumbers(Collection<UUID> ids) {
        Map<UUID, String> out = new HashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        db.jdbc().sql("select id, decision_no from hr.decision where tenant_id = :t and id in (:ids)")
                .param("t", TenantContext.current().tenantId()).param("ids", Set.copyOf(ids))
                .query((rs, n) -> out.put(rs.getObject(1, UUID.class), rs.getString(2))).list();
        return out;
    }
}
