package vn.yourhrm.recruitment.internal.offer;

import vn.yourhrm.recruitment.internal.application.HandoffCodes;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.DocumentGeneration;
import vn.yourhrm.core.api.DocumentGeneration.GenerateRequest;
import vn.yourhrm.core.api.JobCatalogue;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecDb;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.interview.CandidateMessages;
import vn.yourhrm.recruitment.internal.interview.SelectionCatalogues;
import vn.yourhrm.recruitment.internal.interview.SelectionContexts;
import vn.yourhrm.recruitment.internal.interview.SelectionContexts.SelectionContext;
import vn.yourhrm.recruitment.internal.interview.SelectionPortal;
import vn.yourhrm.recruitment.internal.offer.OfferChecks.Finding;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * Offers (P-REC-08, BR-REC-040..047). An offer is a version: a DRAFT is edited freely and re-checked on every save;
 * submit runs the checks (any BLOCK stops it), stamps the Payroll simulation (BR-REC-042) and starts the Core workflow
 * {@code rec.OFFER} (BR-REC-044). From then on the terms are frozen by {@code rec.tg_offer_guard} (BR-REC-046):
 * a change is a new version, created from a closed one (rejected, change requested, declined, expired, withdrawn),
 * which supersedes it. An approved offer gets its letter from Core's document templates (BR-REC-045) and is sent with
 * an answer-by date and a candidate portal link; the candidate's answer (through the portal, or recorded by a
 * recruiter, D-rec-dev3-02, with its evidence) accepts (reserves the vacancy, BR-REC-047), declines (reason required)
 * or asks for a change. Sent
 * offers past their date expire (daily job). Amounts are P2: without {@code rec.offer_compensation.view} they are
 * read through {@code rec.v_offer_masked} at mask level PII_AND_PAY and come back empty.
 */
@Service
public class OfferService {

    static final Set<String> LIVE = Set.of("DRAFT", "PENDING_APPROVAL", "APPROVED", "SENT", "ACCEPTED");
    static final Set<String> RENEGOTIABLE = Set.of("REJECTED", "CHANGE_REQUESTED", "DECLINED", "EXPIRED", "WITHDRAWN");
    static final Set<String> RESPONSES = Set.of("ACCEPT", "DECLINE", "REQUEST_CHANGE");
    /** Candidate message of a sent offer (template code {@code OFFER_SENT}). */
    static final String OFFER_SENT = "rec.OfferSent";
    /**
     * The five fixed decline reasons, the same for every tenant so report R-07 compares across tenants (REC-P2C-05).
     * OTHER needs a comment of 1..{@link #OTHER_NOTE_MAX} characters; PERSONAL asks for no explanation.
     */
    static final List<String> DECLINE_REASON_ORDER = List.of("SALARY", "OTHER_OFFER", "LOCATION", "PERSONAL", "OTHER");
    static final Set<String> DECLINE_REASONS = Set.copyOf(DECLINE_REASON_ORDER);
    static final String DECLINE_OTHER = "OTHER";
    static final int OTHER_NOTE_MAX = 500;
    /** Warning on an estimate of an offer with allowances (REC-P2C-01). */
    static final String EXCLUDES_ALLOWANCES = "simulation-excludes-allowances";
    private static final DateTimeFormatter VN_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    public record Allowance(String componentCode, BigDecimal amount, String frequency) {
    }

    public record DraftCommand(LocalDate startDate, String employmentType, BigDecimal fte, String contractTypeCode,
            Integer contractTermMonths, Integer probationDays, BigDecimal probationPct, String salaryBasis,
            BigDecimal baseSalaryAmount, BigDecimal agreedNetAmount, List<Allowance> allowances,
            List<String> benefits, Map<String, Object> bonusTerms, String outOfBandJustification,
            LocalDate expiresOn, Boolean workPermitRequired, String postProbationContractTypeCode,
            Integer postProbationTermMonths) {
    }

    public record RespondCommand(String response, String declineReasonCode, String comment) {
    }

    /** Amount fields are null when the caller lacks {@code rec.offer_compensation.view} ({@code amountsVisible}). */
    public record OfferView(UUID id, UUID applicationId, int offerVersion, UUID previousOfferId, String status,
            UUID legalEntityId, UUID orgUnitId, UUID positionId, UUID gradeId, String jobLevelCode,
            UUID workLocationId, String employmentType, BigDecimal fte, LocalDate startDate, String contractTypeCode,
            Integer contractTermMonths, Integer probationDays, BigDecimal probationPct, String salaryBasis,
            boolean amountsVisible, BigDecimal baseSalaryAmount, BigDecimal agreedNetAmount, String currencyCode,
            List<Allowance> allowances, List<String> benefits, Map<String, Object> bonusTerms, BigDecimal compaRatio,
            boolean outOfBand, String outOfBandJustification, BigDecimal grossEstimate, BigDecimal netEstimate,
            BigDecimal employeeInsuranceEstimate, BigDecimal pitEstimate, BigDecimal employerCostEstimate,
            UUID simLegalPackId, Integer simOverrideVersion, LocalDate simEffectiveDate, String simEngineVersion,
            Instant simulatedAt, boolean workPermitRequired, boolean minorAtStart, LocalDate expiresOn,
            UUID workflowInstanceId, UUID approvedBy, Instant approvedAt, UUID offerLetterDocumentId, Instant sentAt,
            Instant respondedAt, String declineReasonCode, String responseComment, List<Finding> findings,
            String responseChannel, UUID responsePortalLinkId, Instant renegedAt,
            String postProbationContractTypeCode, Integer postProbationTermMonths) {
    }

    record Row(UUID id, UUID applicationId, int offerVersion, UUID previousOfferId, String status, UUID legalEntityId,
            UUID orgUnitId, UUID positionId, UUID jobTitleId, UUID gradeId, String jobLevelCode, UUID workLocationId,
            String employmentType, BigDecimal fte, LocalDate startDate, String contractTypeCode,
            Integer contractTermMonths, Integer probationDays, BigDecimal probationPct, String salaryBasis,
            BigDecimal base, BigDecimal agreedNet, String currency, String allowances, String benefits,
            String bonusTerms, BigDecimal compa, boolean outOfBand, String outOfBandJustification, BigDecimal gross,
            BigDecimal net, BigDecimal eeInsurance, BigDecimal pit, BigDecimal employerCost, UUID simPack,
            Integer simOverride, LocalDate simDate, String simEngine, Instant simulatedAt, boolean workPermit,
            boolean minor, LocalDate expiresOn, UUID workflowInstanceId, UUID approvedBy, Instant approvedAt,
            UUID letterDocumentId, Instant sentAt, Instant respondedAt, String declineReasonCode,
            String responseComment, UUID createdBy, int version, String responseChannel, String responseClientIp,
            UUID responsePortalLinkId, Instant renegedAt, String postProbationContractTypeCode,
            Integer postProbationTermMonths) {

        OfferChecks.Terms terms() {
            return new OfferChecks.Terms(startDate, employmentType, contractTermMonths, probationDays, probationPct,
                    salaryBasis, base, agreedNet, outOfBandJustification, jobLevelCode, gradeId, workLocationId);
        }
    }

    private final RecDb db;
    private final SelectionContexts contexts;
    private final OfferChecks checks;
    private final OfferSimulator simulator;
    private final OfferIntegration integration;
    private final WorkflowService workflow;
    private final DocumentGeneration documents;
    private final JobCatalogue jobs;
    private final Notifications notifications;
    private final CandidateMessages candidates;
    private final SelectionCatalogues settings;
    private final BusinessClock clock;
    private final JsonMapper json;
    private final SelectionPortal portal;
    private final AuditLog audit;
    private final HandoffCodes codes;

    OfferService(RecDb db, SelectionContexts contexts, OfferChecks checks, OfferSimulator simulator,
            OfferIntegration integration, WorkflowService workflow, DocumentGeneration documents, JobCatalogue jobs,
            Notifications notifications, CandidateMessages candidates, SelectionCatalogues settings,
            BusinessClock clock, JsonMapper json, SelectionPortal portal, AuditLog audit, HandoffCodes codes) {
        this.codes = codes;
        this.portal = portal;
        this.audit = audit;
        this.db = db;
        this.contexts = contexts;
        this.checks = checks;
        this.simulator = simulator;
        this.integration = integration;
        this.workflow = workflow;
        this.documents = documents;
        this.jobs = jobs;
        this.notifications = notifications;
        this.candidates = candidates;
        this.settings = settings;
        this.clock = clock;
        this.json = json;
    }

    // ------------------------------------------------------------------ drafts and versions

    /** A first offer, or version n + 1 of the latest closed one (which becomes SUPERSEDED). */
    @RecTransactional
    public OfferView create(UUID applicationId, DraftCommand c) {
        SelectionContext ctx = manageable(applicationId);
        if (!Set.of("ACTIVE", "OFFERED").contains(ctx.applicationStatus())) {
            throw ApiException.conflict("application-not-active", "Offers are made to active applications");
        }
        var latest = db.jdbc().sql("""
                        select id, offer_version, status from rec.offer where tenant_id = :t and application_id = :a
                         order by offer_version desc limit 1""")
                .param("t", t()).param("a", applicationId)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3)})
                .optional();
        if (latest.isPresent() && !RENEGOTIABLE.contains((String) latest.get()[2])) {
            throw ApiException.conflict("offer-live", "The application already has a " + latest.get()[2]
                    + " offer; a new version is made from a rejected, declined, expired, withdrawn offer or one the "
                    + "candidate asked to change");
        }
        Normalised n = normalise(ctx, c);
        var outcome = saveable(checks.check(ctx, n.terms(ctx), false));
        UUID id = Ids.newId();
        UUID previous = latest.map(l -> (UUID) l[0]).orElse(null);
        int version = latest.map(l -> (Integer) l[1] + 1).orElse(1);
        db.jdbc().sql("""
                        insert into rec.offer (tenant_id, id, application_id, offer_version, previous_offer_id,
                               legal_entity_id, org_unit_id, position_id, job_title_id, grade_id, job_level_code,
                               work_location_id, employment_type, fte, start_date, contract_type_code,
                               contract_term_months, probation_days, probation_pct, salary_basis, base_salary_amount,
                               agreed_net_amount, allowances, bonus_terms, benefits, compa_ratio, is_out_of_band,
                               out_of_band_justification, is_work_permit_required, is_minor_at_start, expires_on,
                               created_by, updated_by)
                        values (:t, :id, :a, :v, :prev, :le, :ou, :pos, :jt, :g, :lvl, :loc, :et, :fte, :start, :ct,
                               :term, :pd, :pp, :basis, :base, :net, cast(:alw as jsonb), cast(:bonus as jsonb),
                               cast(:ben as jsonb), :compa, :oob, :just, :wp, :minor, :exp, :u, :u)""")
                .param("t", t()).param("id", id).param("a", applicationId).param("v", version).param("prev", previous)
                .param("le", ctx.legalEntityId()).param("ou", ctx.orgUnitId()).param("pos", ctx.positionId())
                .param("jt", ctx.jobTitleId()).param("g", ctx.gradeId()).param("lvl", ctx.jobLevelCode())
                .param("loc", ctx.workLocationId()).param("et", n.employmentType()).param("fte", n.fte())
                .param("start", c.startDate()).param("ct", n.contractType()).param("term", c.contractTermMonths())
                .param("pd", c.probationDays()).param("pp", c.probationPct()).param("basis", n.basis())
                .param("base", c.baseSalaryAmount()).param("net", c.agreedNetAmount()).param("alw", n.allowances())
                .param("bonus", n.bonus()).param("ben", n.benefits()).param("compa", outcome.compaRatio())
                .param("oob", outcome.outOfBand()).param("just", blank(c.outOfBandJustification()))
                .param("wp", Boolean.TRUE.equals(c.workPermitRequired())).param("minor", outcome.minorAtStart())
                .param("exp", c.expiresOn()).param("u", SelectionContexts.currentUser()).update();
        savePostProbation(id, c);
        if (previous != null) {
            db.jdbc().sql("""
                            update rec.offer set status = 'SUPERSEDED', superseded_by = :id, updated_by = :u,
                                   version = version + 1 where tenant_id = :t and id = :prev""")
                    .param("id", id).param("u", SelectionContexts.currentUser()).param("t", t())
                    .param("prev", previous).update();
        }
        return view(row(id), outcome.findings());
    }

    @RecTransactional
    public OfferView update(UUID offerId, DraftCommand c) {
        Row r = manageableOffer(offerId);
        requireStatus(r, "DRAFT");
        SelectionContext ctx = contexts.find(r.applicationId()).orElseThrow();
        Normalised n = normalise(ctx, c);
        var outcome = saveable(checks.check(ctx, n.terms(ctx), false));
        db.jdbc().sql("""
                        update rec.offer set employment_type = :et, fte = :fte, start_date = :start,
                               contract_type_code = :ct, contract_term_months = :term, probation_days = :pd,
                               probation_pct = :pp, salary_basis = :basis, base_salary_amount = :base,
                               agreed_net_amount = :net, allowances = cast(:alw as jsonb),
                               bonus_terms = cast(:bonus as jsonb), benefits = cast(:ben as jsonb),
                               compa_ratio = :compa, is_out_of_band = :oob, out_of_band_justification = :just,
                               is_work_permit_required = :wp, is_minor_at_start = :minor, expires_on = :exp,
                               gross_estimate_amount = null, net_estimate_amount = null,
                               ee_insurance_estimate_amount = null, pit_estimate_amount = null,
                               employer_cost_estimate_amount = null, sim_legal_pack_id = null,
                               sim_override_version = null, sim_effective_date = null, sim_engine_version = null,
                               simulated_at = null, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("et", n.employmentType()).param("fte", n.fte()).param("start", c.startDate())
                .param("ct", n.contractType()).param("term", c.contractTermMonths()).param("pd", c.probationDays())
                .param("pp", c.probationPct()).param("basis", n.basis()).param("base", c.baseSalaryAmount())
                .param("net", c.agreedNetAmount()).param("alw", n.allowances()).param("bonus", n.bonus())
                .param("ben", n.benefits()).param("compa", outcome.compaRatio()).param("oob", outcome.outOfBand())
                .param("just", blank(c.outOfBandJustification()))
                .param("wp", Boolean.TRUE.equals(c.workPermitRequired())).param("minor", outcome.minorAtStart())
                .param("exp", c.expiresOn()).param("u", SelectionContexts.currentUser()).param("t", t())
                .param("id", offerId).update();
        savePostProbation(offerId, c);
        return view(row(offerId), outcome.findings());
    }

    /** Runs the Payroll simulation on a draft and stamps the parameters it used (BR-REC-042). */
    @RecTransactional
    public OfferView simulate(UUID offerId) {
        Row r = manageableOffer(offerId);
        requireStatus(r, "DRAFT");
        stamp(r);
        return view(row(offerId), findings(row(offerId)));
    }

    /** Checks (no BLOCK), simulation stamp, answer-by date, then the approval workflow. */
    @RecTransactional
    public OfferView submit(UUID offerId) {
        Row r = manageableOffer(offerId);
        requireStatus(r, "DRAFT");
        SelectionContext ctx = contexts.find(r.applicationId()).orElseThrow();
        var outcome = checks.check(ctx, r.terms(), false);
        if (outcome.blocked()) {
            throw ApiException.unprocessable("offer-checks-failed", "The offer does not pass its checks",
                    Map.of("findings", outcome.findings()));
        }
        if (r.simulatedAt() == null) {
            stamp(r);
        }
        LocalDate expires = r.expiresOn() != null ? r.expiresOn()
                : clock.today().plusDays(settings.offerExpiryDays(r.legalEntityId()));
        if (expires.isBefore(clock.today())) {
            throw ApiException.unprocessable("expiry-in-past", "The answer-by date cannot be in the past");
        }
        String grade = r.gradeId() == null ? null
                : jobs.grades(List.of(r.gradeId()), r.startDate()).values().stream().findFirst()
                        .map(JobCatalogue.Grade::code).orElse(null);
        Map<String, Object> summary = new HashMap<>();
        summary.put("candidateName", ctx.candidateName());
        summary.put("openingTitle", ctx.openingTitle());
        summary.put("requisitionCode", ctx.requisitionCode());
        summary.put("offerVersion", r.offerVersion());
        summary.put("startDate", r.startDate().toString());
        summary.put("classification", ctx.classification());
        summary.put("salaryBasis", r.salaryBasis());
        summary.put("outOfBand", outcome.outOfBand());
        summary.put("minorAtStart", outcome.minorAtStart());
        Map<String, Object> conditions = new HashMap<>();
        conditions.put("outOfBand", outcome.outOfBand());
        conditions.put("classification", ctx.classification());
        conditions.put("salaryBasis", r.salaryBasis());
        if (grade != null) {
            summary.put("gradeCode", grade);
            conditions.put("gradeCode", grade);
        }
        db.jdbc().sql("""
                        update rec.offer set expires_on = :exp, compa_ratio = :compa, is_out_of_band = :oob,
                               is_minor_at_start = :minor, status = 'PENDING_APPROVAL', updated_by = :u,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("exp", expires).param("compa", outcome.compaRatio()).param("oob", outcome.outOfBand())
                .param("minor", outcome.minorAtStart()).param("u", SelectionContexts.currentUser()).param("t", t())
                .param("id", offerId).update();
        var started = workflow.start(new StartRequest(OfferCatalogues.PROCESS_OFFER, OfferCatalogues.SUBJECT_TYPE,
                offerId, r.offerVersion(), "rec-offer-" + offerId + "-" + r.version(), null, null, r.legalEntityId(),
                r.orgUnitId(), r.workLocationId(), null, summary, conditions, Map.of()));
        db.jdbc().sql("update rec.offer set workflow_instance_id = :w where tenant_id = :t and id = :id")
                .param("w", started.instanceId()).param("t", t()).param("id", offerId).update();
        if ("APPROVED".equals(started.status())) {
            applyOutcome(offerId, "APPROVED", null);
        }
        return view(row(offerId), outcome.findings());
    }

    /** The workflow's decision (callback): APPROVED, REJECTED, or back to DRAFT when returned / withdrawn. */
    @RecTransactional
    public Map<String, Object> applyOutcome(UUID offerId, String outcome, UUID decidedBy) {
        Row r = row(offerId);
        if (!"PENDING_APPROVAL".equals(r.status())) {
            return Map.of("status", r.status());
        }
        String status = switch (outcome) {
            case "APPROVED" -> "APPROVED";
            case "REJECTED" -> "REJECTED";
            default -> "DRAFT";
        };
        db.jdbc().sql("""
                        update rec.offer set status = :s,
                               approved_by = case when :s = 'APPROVED' then cast(:by as uuid) end,
                               approved_at = case when :s = 'APPROVED' then now() end,
                               workflow_instance_id = case when :s = 'DRAFT' then null else workflow_instance_id end,
                               updated_by = coalesce(cast(:by as uuid), updated_by), version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("by", decidedBy).param("t", t()).param("id", offerId).update();
        return Map.of("status", status);
    }

    // ------------------------------------------------------------------ letter, send, response

    /** The offer letter from Core's template {@code REC_OFFER_LETTER} (BR-REC-045); approved offers only. */
    @RecTransactional
    public OfferView generateLetter(UUID offerId) {
        Row r = manageableOffer(offerId);
        requireStatus(r, "APPROVED");
        SelectionContext ctx = contexts.find(r.applicationId()).orElseThrow();
        var generated = documents.generate(new GenerateRequest(OfferCatalogues.LETTER_TEMPLATE, r.legalEntityId(),
                offerId, null, "Thư mời nhận việc - " + ctx.candidateName() + " - v" + r.offerVersion(),
                clock.today(), letterData(r, ctx)));
        db.jdbc().sql("""
                        update rec.offer set offer_letter_document_id = :d, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("d", generated.documentId()).param("u", SelectionContexts.currentUser()).param("t", t())
                .param("id", offerId).update();
        return view(row(offerId), List.of());
    }

    @RecTransactional
    public OfferView send(UUID offerId) {
        Row r = manageableOffer(offerId);
        requireStatus(r, "APPROVED");
        if (r.letterDocumentId() == null) {
            throw ApiException.conflict("letter-required", "Generate the offer letter before sending the offer");
        }
        if (r.expiresOn().isBefore(clock.today())) {
            throw ApiException.conflict("offer-expired", "The answer-by date " + r.expiresOn() + " has passed; make "
                    + "a new version");
        }
        SelectionContext ctx = contexts.find(r.applicationId()).orElseThrow();
        if (ctx.filledCount() + ctx.reservedCount() >= ctx.vacancies()) {
            throw ApiException.conflict("no-free-vacancy", "The requisition has no free vacancy left");
        }
        db.jdbc().sql("""
                        update rec.offer set status = 'SENT', sent_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("u", SelectionContexts.currentUser()).param("t", t()).param("id", offerId).update();
        integration.markOffered(r.applicationId());
        Map<String, Object> refs = new HashMap<>(Map.of("offerId", offerId, "documentId", r.letterDocumentId()));
        if (candidates.configured(OFFER_SENT)) {
            refs.put("portalLink", portal.issueLink(ctx.candidateId(), r.applicationId(), r.legalEntityId(),
                    SelectionPortal.OFFER, answerBy(r)));
        }
        candidates.send(ctx.candidateId(), OFFER_SENT, refs);
        return view(row(offerId), List.of());
    }

    /** A new portal link (purpose OFFER) to answer a SENT offer, for the recruiter to pass on (D-rec-dev3-02). */
    @RecTransactional
    public String portalLink(UUID offerId) {
        Row r = manageableOffer(offerId);
        requireStatus(r, "SENT");
        SelectionContext ctx = contexts.find(r.applicationId()).orElseThrow();
        return portal.issueLink(ctx.candidateId(), r.applicationId(), r.legalEntityId(), SelectionPortal.OFFER,
                answerBy(r));
    }

    /** End of the inclusive answer-by date, local time. */
    private static Instant answerBy(Row r) {
        return r.expiresOn().plusDays(1).atStartOfDay(BusinessClock.VIETNAM).toInstant();
    }

    /**
     * The candidate's answer recorded by a recruiter with {@code rec.offer.respond} (e.g. by phone; channel
     * RECRUITER). The candidate answers through the portal themselves with {@link #respondFromPortal}
     * (D-rec-dev3-02). Accepting reserves a vacancy (BR-REC-047).
     */
    @RecTransactional
    public OfferView respond(UUID offerId, RespondCommand c) {
        Row r = scopedOffer(offerId, RecruitmentPermissions.OFFER_RESPOND);
        applyResponse(r, c, "RECRUITER", SelectionPortal.clientIp().orElse(null), null);
        return view(row(offerId), List.of());
    }

    // ------------------------------------------------------------------ candidate portal (D-rec-dev3-02)

    /** A sent offer as its candidate sees it in the portal: the terms of their own offer, no internal data. */
    public record PortalOffer(UUID id, int offerVersion, String status, String openingTitle, LocalDate startDate,
            String employmentType, String contractTypeCode, Integer contractTermMonths, Integer probationDays,
            String salaryBasis, BigDecimal baseSalaryAmount, BigDecimal agreedNetAmount, String currencyCode,
            List<Allowance> allowances, List<String> benefits, LocalDate expiresOn, UUID offerLetterDocumentId,
            Instant sentAt, Instant respondedAt, String responseChannel) {
    }

    /**
     * The latest sent version of the portal link's application (SENT, or already answered / expired), or none.
     * Inside the portal's Recruitment transaction; the link authorised the caller for this application only.
     */
    public java.util.Optional<PortalOffer> forPortal(UUID applicationId) {
        return db.jdbc().sql("""
                        select id from rec.offer where tenant_id = :t and application_id = :a and sent_at is not null
                         order by offer_version desc limit 1""")
                .param("t", t()).param("a", applicationId).query(UUID.class).optional()
                .map(id -> portalView(row(id)));
    }

    /**
     * The candidate of the link answers their SENT offer (BR-REC-045/046, D-rec-dev3-02): same rules as
     * {@link #respond}, with the evidence (time, client address, portal link) recorded on the offer (channel PORTAL)
     * and in the audit log. An offer of another application is unknown (404).
     */
    public PortalOffer respondFromPortal(UUID applicationId, UUID offerId, RespondCommand c, UUID linkId,
            String clientIp) {
        Row r = findRow(offerId).filter(o -> o.applicationId().equals(applicationId))
                .orElseThrow(() -> ApiException.notFound("offer", offerId));
        applyResponse(r, c, "PORTAL", clientIp, linkId);
        return portalView(row(offerId));
    }

    private PortalOffer portalView(Row r) {
        SelectionContext ctx = contexts.find(r.applicationId()).orElseThrow();
        return new PortalOffer(r.id(), r.offerVersion(), r.status(), ctx.openingTitle(), r.startDate(),
                r.employmentType(), r.contractTypeCode(), r.contractTermMonths(), r.probationDays(), r.salaryBasis(),
                r.base(), r.agreedNet(), r.currency(), allowances(r.allowances()), benefits(r.benefits()),
                r.expiresOn(), r.letterDocumentId(), r.sentAt(), r.respondedAt(), r.responseChannel());
    }

    /** Applies an answer to a SENT offer and records who / where it came from. */
    private void applyResponse(Row r, RespondCommand c, String channel, String clientIp, UUID linkId) {
        UUID offerId = r.id();
        requireStatus(r, "SENT");
        String response = upper(c.response());
        if (response == null || !RESPONSES.contains(response)) {
            throw ApiException.unprocessable("invalid-response", "The response is ACCEPT, DECLINE or REQUEST_CHANGE");
        }
        if (r.expiresOn().isBefore(clock.today())) {
            throw ApiException.conflict("offer-expired", "The offer expired on " + r.expiresOn());
        }
        String reason = upper(c.declineReasonCode());
        String comment = blank(c.comment());
        if ("DECLINE".equals(response)) {
            if (reason == null) {
                throw ApiException.unprocessable("decline-reason-required", "A declined offer needs a reason code");
            }
            if (!DECLINE_REASONS.contains(reason)) {
                throw ApiException.unprocessable("invalid-decline-reason", "The decline reason is one of "
                        + String.join(", ", DECLINE_REASON_ORDER), Map.of("allowed", DECLINE_REASON_ORDER));
            }
            if (DECLINE_OTHER.equals(reason) && (comment == null || comment.length() > OTHER_NOTE_MAX)) {
                throw ApiException.unprocessable("decline-note-required", "The reason OTHER needs a comment of 1.."
                        + OTHER_NOTE_MAX + " characters");
            }
        }
        if (comment != null && comment.length() > 2000) {
            throw ApiException.unprocessable("comment-too-long", "The comment is at most 2000 characters");
        }
        String status = switch (response) {
            case "ACCEPT" -> "ACCEPTED";
            case "DECLINE" -> "DECLINED";
            default -> "CHANGE_REQUESTED";
        };
        if ("ACCEPTED".equals(status)) {
            SelectionContext ctx = contexts.find(r.applicationId()).orElseThrow();
            integration.reserveVacancy(ctx.requisitionId());
        }
        String ip = clientIp == null || clientIp.isBlank() ? null
                : clientIp.length() > 64 ? clientIp.substring(0, 64) : clientIp;
        int n = db.jdbc().sql("""
                        update rec.offer set status = :s, responded_at = now(), decline_reason_code = :reason,
                               response_comment = :c, response_channel = :ch, response_client_ip = :ip,
                               response_portal_link_id = :link, updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id and status = 'SENT'""")
                .param("s", status).param("reason", "DECLINED".equals(status) ? reason : null).param("c", comment)
                .param("ch", channel).param("ip", ip).param("link", linkId)
                .param("u", SelectionContexts.currentUser()).param("t", t()).param("id", offerId).update();
        if (n == 0) {
            throw ApiException.conflict("offer-status", "The offer was answered meanwhile");
        }
        Map<String, String> details = new HashMap<>(Map.of("response", status, "channel", channel));
        if (linkId != null) {
            details.put("portalLinkId", linkId.toString());
        }
        audit.record(new BusinessAction("OFFER_RESPONSE", "rec", OfferCatalogues.SUBJECT_TYPE, offerId,
                r.legalEntityId(), details));
        notifyOwner(row(offerId), SelectionCatalogues.OFFER_RESPONDED, status);
    }

    /** Withdraws a live, not yet accepted offer; a pending approval is cancelled in Core. */
    @RecTransactional
    public OfferView withdraw(UUID offerId) {
        Row r = manageableOffer(offerId);
        if (!Set.of("DRAFT", "PENDING_APPROVAL", "APPROVED", "SENT").contains(r.status())) {
            throw ApiException.conflict("offer-not-withdrawable", "A " + r.status() + " offer cannot be withdrawn");
        }
        db.jdbc().sql("""
                        update rec.offer set status = 'WITHDRAWN', updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("u", SelectionContexts.currentUser()).param("t", t()).param("id", offerId).update();
        if ("PENDING_APPROVAL".equals(r.status()) && r.workflowInstanceId() != null) {
            workflow.cancelByOwner(r.workflowInstanceId(), "Offer withdrawn");
        }
        return view(row(offerId), List.of());
    }

    /**
     * An accepted offer the candidate goes back on (or the employer cancels): releases the vacancy. The reneging time
     * is stored in {@code reneged_at}; R-07 counts the outcome on that date (D-rec-r2-dev3-01).
     */
    @RecTransactional
    public OfferView renege(UUID offerId, String reasonCode) {
        Row r = manageableOffer(offerId);
        requireStatus(r, "ACCEPTED");
        String reason = upper(reasonCode);
        if (reason == null) {
            throw ApiException.unprocessable("reason-required", "A reneged offer needs a reason code");
        }
        db.jdbc().sql("""
                        update rec.offer set status = 'RENEGED', decline_reason_code = :r, reneged_at = :at,
                               updated_by = :u, version = version + 1 where tenant_id = :t and id = :id""")
                .param("r", reason).param("at", java.sql.Timestamp.from(clock.now()))
                .param("u", SelectionContexts.currentUser()).param("t", t()).param("id", offerId).update();
        integration.releaseVacancy(contexts.find(r.applicationId()).orElseThrow().requisitionId());
        return view(row(offerId), List.of());
    }

    /** Daily: SENT offers whose answer-by date has passed become EXPIRED. Runs in a tenant context. */
    @RecTransactional
    public int expire(LocalDate today) {
        List<UUID> ids = db.jdbc().sql("""
                        select id from rec.offer where tenant_id = :t and status = 'SENT' and expires_on < :d""")
                .param("t", t()).param("d", today).query(UUID.class).list();
        for (UUID id : ids) {
            db.jdbc().sql("""
                            update rec.offer set status = 'EXPIRED', version = version + 1
                             where tenant_id = :t and id = :id and status = 'SENT'""")
                    .param("t", t()).param("id", id).update();
            notifyOwner(row(id), SelectionCatalogues.OFFER_EXPIRED, "EXPIRED");
        }
        return ids.size();
    }

    // ------------------------------------------------------------------ reads

    @RecTransactional
    public List<OfferView> forApplication(UUID applicationId) {
        contexts.require(applicationId, RecruitmentPermissions.OFFER_VIEW);
        return db.jdbc().sql("""
                        select id from rec.offer where tenant_id = :t and application_id = :a order by offer_version""")
                .param("t", t()).param("a", applicationId).query(UUID.class).list().stream()
                .map(id -> view(row(id), List.of())).toList();
    }

    /** One offer with its current check findings (drafts) . */
    @RecTransactional
    public OfferView get(UUID offerId) {
        Row r = scopedOffer(offerId, RecruitmentPermissions.OFFER_VIEW);
        return view(r, "DRAFT".equals(r.status()) ? findings(r) : List.of());
    }

    // ------------------------------------------------------------------ helpers

    private record Normalised(String employmentType, BigDecimal fte, String contractType, String basis,
            String allowances, String benefits, String bonus, LocalDate startDate, Integer term, Integer probationDays,
            BigDecimal probationPct, BigDecimal base, BigDecimal net, String justification) {

        OfferChecks.Terms terms(SelectionContext ctx) {
            return new OfferChecks.Terms(startDate, employmentType, term, probationDays, probationPct, basis, base,
                    net, justification, ctx.jobLevelCode(), ctx.gradeId(), ctx.workLocationId());
        }
    }

    private Normalised normalise(SelectionContext ctx, DraftCommand c) {
        if (c.startDate() == null) {
            throw ApiException.unprocessable("start-date-required", "The start date is required");
        }
        if (c.startDate().isBefore(clock.today())) {
            throw ApiException.unprocessable("start-in-past", "The start date cannot be in the past");
        }
        String et = c.employmentType() == null ? "FULL_TIME" : upper(c.employmentType());
        if (!Set.of("FULL_TIME", "PART_TIME").contains(et)) {
            throw ApiException.unprocessable("invalid-employment-type", "The employment type is FULL_TIME or PART_TIME");
        }
        BigDecimal fte = c.fte() == null ? BigDecimal.ONE : c.fte();
        if (fte.signum() <= 0 || fte.compareTo(BigDecimal.ONE) > 0) {
            throw ApiException.unprocessable("invalid-fte", "The FTE is above 0 and at most 1");
        }
        String basis = c.salaryBasis() == null ? "GROSS" : upper(c.salaryBasis());
        if (!Set.of("GROSS", "NET").contains(basis)) {
            throw ApiException.unprocessable("invalid-salary-basis", "The salary basis is GROSS or NET");
        }
        if (c.baseSalaryAmount() == null || c.baseSalaryAmount().signum() < 0) {
            throw ApiException.unprocessable("base-salary-required", "The base salary is required");
        }
        if ("NET".equals(basis) && (c.agreedNetAmount() == null || c.agreedNetAmount().signum() <= 0)) {
            throw ApiException.unprocessable("agreed-net-required", "A NET offer needs the agreed net amount");
        }
        if ("GROSS".equals(basis) && c.agreedNetAmount() != null) {
            throw ApiException.unprocessable("agreed-net-not-allowed", "The agreed net amount is for NET offers only");
        }
        if (c.contractTermMonths() != null && c.contractTermMonths() <= 0
                || c.probationDays() != null && c.probationDays() < 0
                || c.probationPct() != null && (c.probationPct().signum() < 0
                        || c.probationPct().compareTo(BigDecimal.valueOf(100)) > 0)) {
            throw ApiException.unprocessable("invalid-terms", "Term months > 0, probation days >= 0, 0..100 %");
        }
        String contract = c.contractTypeCode() != null ? upper(c.contractTypeCode()) : ctx.contractTypeCode();
        if (contract == null) {
            throw ApiException.unprocessable("contract-type-required", "The contract type is required");
        }
        contract = codes.contractType("contractTypeCode", contract); // PPL-P2C-12: Core's catalogue at entry
        List<Allowance> allowances = c.allowances() == null ? List.of() : c.allowances();
        for (Allowance a : allowances) {
            if (a == null || blank(a.componentCode()) == null || a.amount() == null || a.amount().signum() < 0) {
                throw ApiException.unprocessable("invalid-allowance", "Each allowance has a component code and an "
                        + "amount >= 0");
            }
        }
        List<Map<String, Object>> alw = new ArrayList<>();
        for (Allowance a : allowances) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("component_code", upper(a.componentCode()));
            m.put("amount", a.amount());
            m.put("frequency", a.frequency() == null ? "MONTHLY" : upper(a.frequency()));
            alw.add(m);
        }
        return new Normalised(et, fte, contract, basis, json.writeValueAsString(alw),
                json.writeValueAsString(c.benefits() == null ? List.of() : c.benefits()),
                json.writeValueAsString(c.bonusTerms() == null ? Map.of() : c.bonusTerms()), c.startDate(),
                c.contractTermMonths(), c.probationDays(), c.probationPct(), c.baseSalaryAmount(),
                c.agreedNetAmount(), blank(c.outOfBandJustification()));
    }

    /**
     * PPL-P2C-20: the labour contract promised after the probation (optional): DEFINITE (term 1..36 months) or
     * INDEFINITE, only on an offer with probation (a PROBATION contract or probation days).
     */
    private void savePostProbation(UUID offerId, DraftCommand c) {
        String type = blank(c.postProbationContractTypeCode()) == null ? null
                : upper(c.postProbationContractTypeCode());
        Integer months = c.postProbationTermMonths();
        if (type == null && months != null) {
            throw ApiException.unprocessable("post-probation-type-required",
                    "Give the contract type after the probation for its term", Map.of("fields",
                            List.of("postProbationContractTypeCode")));
        }
        if (type != null) {
            if (!Set.of("DEFINITE", "INDEFINITE").contains(type)) {
                throw HandoffCodes.unknown("postProbationContractTypeCode", "CONTRACT_TYPE", type);
            }
            Row r = row(offerId);
            boolean probation = "PROBATION".equals(r.contractTypeCode())
                    || r.probationDays() != null && r.probationDays() > 0;
            if (!probation) {
                throw ApiException.unprocessable("post-probation-without-probation",
                        "The contract after the probation is only for an offer with probation",
                        Map.of("fields", List.of("postProbationContractTypeCode")));
            }
            if ("DEFINITE".equals(type) && (months == null || months < 1 || months > 36)) {
                throw ApiException.unprocessable("invalid-post-probation-term",
                        "A DEFINITE contract after the probation needs its term in months (1..36)",
                        Map.of("fields", List.of("postProbationTermMonths")));
            }
            if ("INDEFINITE".equals(type)) {
                months = null;
            }
        }
        db.jdbc().sql("""
                        update rec.offer set post_probation_contract_type_code = :pt, post_probation_term_months = :pm
                         where tenant_id = :t and id = :id""")
                .param("pt", type).param("pm", months).param("t", t()).param("id", offerId).update();
    }

    /** An out-of-band salary is stored only with its justification (DDL offer_oob_ck), even in a draft. */
    private static OfferChecks.Outcome saveable(OfferChecks.Outcome o) {
        o.findings().stream().filter(f -> "out-of-band-justification-required".equals(f.code())).findFirst()
                .ifPresent(f -> {
                    throw ApiException.unprocessable(f.code(), f.message());
                });
        return o;
    }

    private void stamp(Row r) {
        var sim = simulator.simulate(new OfferSimulator.Request(r.legalEntityId(), r.workLocationId(), r.startDate(),
                r.salaryBasis(), r.base(), r.agreedNet()));
        db.jdbc().sql("""
                        update rec.offer set gross_estimate_amount = :g, net_estimate_amount = :n,
                               ee_insurance_estimate_amount = :ee, pit_estimate_amount = :pit,
                               employer_cost_estimate_amount = :er, sim_legal_pack_id = :pack,
                               sim_override_version = :ov, sim_effective_date = :d, sim_engine_version = :eng,
                               simulated_at = now(), updated_by = :u, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("g", sim.grossEstimate()).param("n", sim.netEstimate())
                .param("ee", sim.employeeInsuranceEstimate()).param("pit", sim.pitEstimate())
                .param("er", sim.employerCostEstimate()).param("pack", sim.legalPackId())
                .param("ov", sim.overrideVersion()).param("d", sim.effectiveDate()).param("eng", sim.engineVersion())
                .param("u", SelectionContexts.currentUser()).param("t", t()).param("id", r.id()).update();
    }

    private List<Finding> findings(Row r) {
        SelectionContext ctx = contexts.find(r.applicationId()).orElseThrow();
        List<Finding> out = new ArrayList<>(checks.check(ctx, r.terms(), false).findings());
        if (r.simulatedAt() != null && StubOfferSimulator.ENGINE.equals(r.simEngine())) {
            out.add(Finding.warn("simulation-unavailable", "Payroll's gross/net simulation is not connected yet: "
                    + "the estimates are placeholders (the parameter stamp is real)", Map.of()));
        }
        return List.copyOf(out);
    }

    private Map<String, Object> letterData(Row r, SelectionContext ctx) {
        Map<String, Object> d = new HashMap<>();
        d.put("candidate.full_name", ctx.candidateName());
        d.put("job.title", ctx.openingTitle() == null ? "" : ctx.openingTitle());
        d.put("job.level", r.jobLevelCode() == null ? "" : r.jobLevelCode());
        d.put("offer.version", String.valueOf(r.offerVersion()));
        d.put("offer.start_date", VN_DATE.format(r.startDate()));
        d.put("offer.employment_type", r.employmentType());
        d.put("offer.contract_type", r.contractTypeCode());
        d.put("offer.contract_term_months", r.contractTermMonths() == null ? "" : r.contractTermMonths().toString());
        d.put("offer.probation_days", r.probationDays() == null ? "0" : r.probationDays().toString());
        // PPL-P2C-20: the contract promised after the probation
        d.put("offer.post_probation_contract_type", r.postProbationContractTypeCode() == null ? ""
                : r.postProbationContractTypeCode());
        d.put("offer.post_probation_term_months", r.postProbationTermMonths() == null ? ""
                : r.postProbationTermMonths().toString());
        d.put("offer.probation_pct", r.probationPct() == null ? "" : r.probationPct().stripTrailingZeros()
                .toPlainString());
        d.put("offer.salary_basis", r.salaryBasis());
        d.put("offer.base_salary", money(r.base(), r.currency()));
        d.put("offer.agreed_net", r.agreedNet() == null ? "" : money(r.agreedNet(), r.currency()));
        StringBuilder alw = new StringBuilder();
        for (Allowance a : allowances(r.allowances())) {
            alw.append(a.componentCode()).append(": ").append(money(a.amount(), r.currency())).append('/')
                    .append(a.frequency()).append('\n');
        }
        d.put("offer.allowances", alw.toString().strip());
        d.put("offer.benefits", String.join(", ", benefits(r.benefits())));
        d.put("offer.expires_on", VN_DATE.format(r.expiresOn()));
        return d;
    }

    private static String money(BigDecimal v, String currency) {
        NumberFormat f = NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN"));
        f.setMaximumFractionDigits(0);
        return f.format(v) + " " + currency;
    }

    private void notifyOwner(Row r, String eventCode, String response) {
        if (r.createdBy() == null) {
            return;
        }
        SelectionContext ctx = contexts.find(r.applicationId()).orElseThrow();
        notifications.send(new SendRequest(eventCode, "rec", new Recipients(Set.of(r.createdBy()), List.of()),
                Map.of("opening", ctx.openingTitle() == null ? "" : ctx.openingTitle(), "offerVersion",
                        String.valueOf(r.offerVersion()), "response", response),
                OfferCatalogues.SUBJECT_TYPE, r.id(), "/recruitment/selection/offers/" + r.id(),
                eventCode + ":" + r.id() + ":" + response, null));
    }

    private SelectionContext manageable(UUID applicationId) {
        SelectionContext ctx = contexts.require(applicationId, RecruitmentPermissions.OFFER_MANAGE);
        if (!contexts.can(RecruitmentPermissions.OFFER_COMPENSATION_VIEW, ctx)) {
            throw ApiException.unprocessable("compensation-permission-required", "Preparing an offer needs the "
                    + "offer compensation permission");
        }
        return ctx;
    }

    private Row manageableOffer(UUID offerId) {
        Row r = scopedOffer(offerId, RecruitmentPermissions.OFFER_MANAGE);
        manageable(r.applicationId());
        return r;
    }

    private Row scopedOffer(UUID offerId, String permission) {
        Row r = findRow(offerId).orElseThrow(() -> ApiException.notFound("offer", offerId));
        var ctx = contexts.find(r.applicationId()).filter(c -> contexts.can(permission, c));
        if (ctx.isEmpty()) {
            throw ApiException.notFound("offer", offerId);
        }
        return r;
    }

    private static void requireStatus(Row r, String status) {
        if (!status.equals(r.status())) {
            throw ApiException.conflict("offer-status", "The offer is " + r.status() + "; this needs " + status);
        }
    }

    /** The view, amounts read through {@code rec.v_offer_masked} at the caller's mask level. */
    private OfferView view(Row r, List<Finding> checkFindings) {
        SelectionContext ctx = contexts.find(r.applicationId()).orElseThrow();
        List<Finding> findings = withEstimateScope(r, checkFindings);
        boolean visible = SelectionContexts.currentUser() == null
                || contexts.can(RecruitmentPermissions.OFFER_COMPENSATION_VIEW, ctx);
        db.jdbc().sql("select set_config('app.mask_level', :l, true)").param("l", visible ? "NONE" : "PII_AND_PAY")
                .query((rs, n) -> 1).single();
        BigDecimal[] m = db.jdbc().sql("""
                        select base_salary_amount, agreed_net_amount, gross_estimate_amount,
                               employer_cost_estimate_amount from rec.v_offer_masked where tenant_id = :t and id = :id""")
                .param("t", t()).param("id", r.id())
                .query((rs, n) -> new BigDecimal[] {rs.getBigDecimal(1), rs.getBigDecimal(2), rs.getBigDecimal(3),
                        rs.getBigDecimal(4)})
                .single();
        return new OfferView(r.id(), r.applicationId(), r.offerVersion(), r.previousOfferId(), r.status(),
                r.legalEntityId(), r.orgUnitId(), r.positionId(), r.gradeId(), r.jobLevelCode(), r.workLocationId(),
                r.employmentType(), r.fte(), r.startDate(), r.contractTypeCode(), r.contractTermMonths(),
                r.probationDays(), r.probationPct(), r.salaryBasis(), visible, m[0], m[1], r.currency(),
                visible ? allowances(r.allowances()) : List.of(), benefits(r.benefits()),
                visible ? bonus(r.bonusTerms()) : Map.of(), visible ? r.compa() : null, r.outOfBand(),
                visible ? r.outOfBandJustification() : null, m[2], visible ? r.net() : null,
                visible ? r.eeInsurance() : null, visible ? r.pit() : null, m[3], r.simPack(), r.simOverride(),
                r.simDate(), r.simEngine(), r.simulatedAt(), r.workPermit(), r.minor(), r.expiresOn(),
                r.workflowInstanceId(), r.approvedBy(), r.approvedAt(), r.letterDocumentId(), r.sentAt(),
                r.respondedAt(), r.declineReasonCode(), visible ? r.responseComment() : null,
                visible ? findings : findings.stream().map(f -> new Finding(f.code(), f.severity(), f.code(),
                        Map.of())).toList(), r.responseChannel(), r.responsePortalLinkId(),
                r.renegedAt(), r.postProbationContractTypeCode(), r.postProbationTermMonths());
    }

    /**
     * REC-P2C-01: Payroll's estimate covers the base salary only (GROSS/NET); an offer with allowances says so on
     * every view that carries an estimate, so nobody reads it as the full package.
     */
    private List<Finding> withEstimateScope(Row r, List<Finding> findings) {
        if (r.simulatedAt() == null
                || allowances(r.allowances()).stream().noneMatch(a -> a.amount() != null && a.amount().signum() > 0)
                || findings.stream().anyMatch(f -> EXCLUDES_ALLOWANCES.equals(f.code()))) {
            return findings;
        }
        List<Finding> out = new ArrayList<>(findings);
        out.add(Finding.warn(EXCLUDES_ALLOWANCES, "The estimate covers the base salary only: allowances and bonus"
                + " are not included", Map.of()));
        return List.copyOf(out);
    }

    private List<Allowance> allowances(String raw) {
        List<Map<String, Object>> list = json.readValue(raw, new TypeReference<List<Map<String, Object>>>() { });
        return list.stream().map(m -> new Allowance((String) m.get("component_code"),
                new BigDecimal(String.valueOf(m.get("amount"))), (String) m.get("frequency"))).toList();
    }

    private List<String> benefits(String raw) {
        List<Object> list = json.readValue(raw, new TypeReference<List<Object>>() { });
        return list.stream().map(String::valueOf).toList();
    }

    private Map<String, Object> bonus(String raw) {
        return json.readValue(raw, new TypeReference<Map<String, Object>>() { });
    }

    Row row(UUID id) {
        return findRow(id).orElseThrow(() -> ApiException.notFound("offer", id));
    }

    private java.util.Optional<Row> findRow(UUID id) {
        return db.jdbc().sql("""
                        select id, application_id, offer_version, previous_offer_id, status, legal_entity_id,
                               org_unit_id, position_id, job_title_id, grade_id, job_level_code, work_location_id,
                               employment_type, fte, start_date, contract_type_code, contract_term_months,
                               probation_days, probation_pct, salary_basis, base_salary_amount, agreed_net_amount,
                               currency_code, allowances::text, benefits::text, bonus_terms::text, compa_ratio,
                               is_out_of_band, out_of_band_justification, gross_estimate_amount, net_estimate_amount,
                               ee_insurance_estimate_amount, pit_estimate_amount, employer_cost_estimate_amount,
                               sim_legal_pack_id, sim_override_version, sim_effective_date, sim_engine_version,
                               simulated_at, is_work_permit_required, is_minor_at_start, expires_on,
                               workflow_instance_id, approved_by, approved_at, offer_letter_document_id, sent_at,
                               responded_at, decline_reason_code, response_comment, created_by, version,
                               response_channel, response_client_ip, response_portal_link_id, reneged_at,
                               post_probation_contract_type_code, post_probation_term_months
                          from rec.offer where tenant_id = :t and id = :id""")
                .param("t", t()).param("id", id).query(OfferService::map).optional();
    }

    private static Row map(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getInt(3),
                rs.getObject(4, UUID.class), rs.getString(5), rs.getObject(6, UUID.class), rs.getObject(7, UUID.class),
                rs.getObject(8, UUID.class), rs.getObject(9, UUID.class), rs.getObject(10, UUID.class),
                rs.getString(11), rs.getObject(12, UUID.class), rs.getString(13), rs.getBigDecimal(14),
                rs.getObject(15, LocalDate.class), rs.getString(16), rs.getObject(17, Integer.class),
                rs.getObject(18, Integer.class), rs.getBigDecimal(19), rs.getString(20), rs.getBigDecimal(21),
                rs.getBigDecimal(22), rs.getString(23), rs.getString(24), rs.getString(25), rs.getString(26),
                rs.getBigDecimal(27), rs.getBoolean(28), rs.getString(29), rs.getBigDecimal(30), rs.getBigDecimal(31),
                rs.getBigDecimal(32), rs.getBigDecimal(33), rs.getBigDecimal(34), rs.getObject(35, UUID.class),
                rs.getObject(36, Integer.class), rs.getObject(37, LocalDate.class), rs.getString(38),
                instant(rs.getTimestamp(39)), rs.getBoolean(40), rs.getBoolean(41), rs.getObject(42, LocalDate.class),
                rs.getObject(43, UUID.class), rs.getObject(44, UUID.class), instant(rs.getTimestamp(45)),
                rs.getObject(46, UUID.class), instant(rs.getTimestamp(47)), instant(rs.getTimestamp(48)),
                rs.getString(49), rs.getString(50), rs.getObject(51, UUID.class), rs.getInt(52), rs.getString(53),
                rs.getString(54), rs.getObject(55, UUID.class), instant(rs.getTimestamp(56)), rs.getString(57),
                rs.getObject(58, Integer.class));
    }

    private static Instant instant(java.sql.Timestamp ts) {
        return ts == null ? null : ts.toInstant();
    }

    private static UUID t() {
        return SelectionContexts.tenant();
    }

    static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
