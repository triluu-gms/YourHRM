package vn.yourhrm.people.internal.application.discipline;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.Documents.DocumentView;
import vn.yourhrm.core.api.Documents.Upload;
import vn.yourhrm.people.api.DisciplineDecided;
import vn.yourhrm.people.api.DisciplineExpunged;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.DecisionService;
import vn.yourhrm.people.internal.application.DecisionService.Decision;
import vn.yourhrm.people.internal.application.DecisionService.Issue;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.discipline.DisciplineSupport.Emp;
import vn.yourhrm.people.internal.application.gradeprogression.GradeProgressionService;
import vn.yourhrm.people.internal.application.lifecycle.LifecycleDocuments;
import vn.yourhrm.people.internal.application.person.SpecialStatusService;
import vn.yourhrm.people.internal.domain.discipline.DisciplineRules;
import vn.yourhrm.people.internal.domain.discipline.DisciplineRules.Params;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Labour discipline cases (BR-PPL-080/081/084, Labour Code art. 122-127 [verify-legal]).
 * <ol>
 *   <li>{@link #open}: the violation (date, category, clause of the internal labour rules, evidence); the limitation
 *       deadline is computed from the legal parameter ({@link DisciplineRules});</li>
 *   <li>{@link #scheduleHearing}: hearing date, place, invitation and participants; the union representative takes part
 *       (or HR records why none, e.g. no grassroots union) - HEARING;</li>
 *   <li>{@link #propose}: the sanction (no fine or pay cut, art. 127), the decision date within the limitation (an
 *       extension needs the end of the forbidden period and a reason), not while the employee is protected
 *       (pregnancy, child under 12 months, art. 122(4)); a numbered DISCIPLINE decision is issued pending and the Core
 *       workflow {@code hr.DISCIPLINE} starts - PENDING_APPROVAL;</li>
 *   <li>{@link #applyOutcome}: approved - DECIDED, sanction end and planned expungement set,
 *       {@code people.DisciplineDecided}; rejected / returned - back to HEARING;</li>
 *   <li>{@link #expungeDue} (daily) and {@link #expungeEarly}: EXPUNGED, the record is kept.</li>
 * </ol>
 * Reading needs {@code hr.discipline.view} in scope; hidden = 404.
 */
@Service
public class DisciplineService {

    public record Attendee(String role, String fullName, UUID employmentId, Boolean attended, String note) {
    }

    public record CaseView(UUID id, UUID employmentId, String employeeNo, String employeeName, UUID legalEntityId,
            LocalDate violationDate, String violationCategory, LocalDate discoveredDate, String ruleReference,
            String description, String evidenceNote, LocalDate limitationDeadline, LocalDate limitationExtendedTo,
            String limitationExtensionReason, LocalDate hearingDate, String hearingLocation,
            LocalDate invitationSentOn, UUID hearingMinutesDocumentId, String unionRepresentativeNote,
            List<Attendee> attendees, String sanctionCode, Integer sanctionMonths, LocalDate sanctionFrom,
            LocalDate sanctionTo, LocalDate decisionDate, UUID decisionId, String decisionNo, LocalDate expungeDate,
            LocalDate expungedOn, String expungeKind, String expungeNote, String status, String cancelReason,
            LocalDate closedOn, String closeReason, int version) {
    }

    public record NewCase(UUID employmentId, LocalDate violationDate, String violationCategory,
            LocalDate discoveredDate, String ruleReference, String description, String evidenceNote) {
    }

    public record Hearing(LocalDate hearingDate, String hearingLocation, LocalDate invitationSentOn,
            UUID hearingMinutesDocumentId, String unionRepresentativeNote, List<Attendee> attendees,
            Integer version) {
    }

    public record Proposal(String sanctionCode, Integer sanctionMonths, LocalDate sanctionFrom, LocalDate decisionDate,
            LocalDate forbiddenPeriodEnd, LocalDate limitationExtendedTo, String limitationExtensionReason,
            String signatoryName, String signatoryTitle, Integer version) {
    }

    private final HrDb db;
    private final HrOutbox outbox;
    private final EmployeeAccess access;
    private final DisciplineSupport support;
    private final DecisionService decisions;
    private final SpecialStatusService specialStatus;
    private final BusinessClock clock;
    private final GradeProgressionService grades;
    private final Documents documents;

    public DisciplineService(HrDb db, HrOutbox outbox, EmployeeAccess access, DisciplineSupport support,
            DecisionService decisions, SpecialStatusService specialStatus, BusinessClock clock,
            GradeProgressionService grades, Documents documents) {
        this.grades = grades;
        this.documents = documents;
        this.db = db;
        this.outbox = outbox;
        this.access = access;
        this.support = support;
        this.decisions = decisions;
        this.specialStatus = specialStatus;
        this.clock = clock;
    }

    // ============================================================================================== commands

    @HrTransactional
    public CaseView open(NewCase c) {
        LocalDate today = clock.today();
        access.require(PeoplePermissions.DISCIPLINE_UPDATE, c.employmentId(), today);
        Emp e = support.employment(c.employmentId());
        if (c.violationDate() == null || c.violationDate().isAfter(today)) {
            throw new IllegalArgumentException("The violation date is required and cannot be in the future");
        }
        if (c.description() == null || c.description().isBlank()) {
            throw new IllegalArgumentException("Describe the violation");
        }
        String category = c.violationCategory() == null ? "GENERAL"
                : c.violationCategory().toUpperCase(Locale.ROOT);
        if (!DisciplineRules.CATEGORIES.contains(category)) {
            throw new IllegalArgumentException("Unknown violation category " + category);
        }
        Params p = support.params(e.legalEntityId(), c.violationDate());
        LocalDate deadline = DisciplineRules.limitationDeadline(p, category, c.violationDate());
        UUID id = db.jdbc().sql("""
                        insert into hr.discipline_case (tenant_id, employment_id, legal_entity_id, violation_date,
                               violation_category, discovered_date, rule_reference, description, evidence_note,
                               limitation_deadline, status, created_by, updated_by)
                        values (:t, :e, :le, :vd, :cat, :dd, :rr, :d, :ev, :lim, 'OPEN', :u, :u) returning id""")
                .param("t", DisciplineSupport.tenant()).param("e", e.id()).param("le", e.legalEntityId())
                .param("vd", c.violationDate()).param("cat", category).param("dd", c.discoveredDate())
                .param("rr", trim(c.ruleReference())).param("d", c.description().strip())
                .param("ev", trim(c.evidenceNote())).param("lim", deadline).param("u", DisciplineSupport.actor())
                .query(UUID.class).single();
        return load(id);
    }

    @HrTransactional
    public CaseView scheduleHearing(UUID caseId, Hearing h) {
        Row r = actionable(caseId, h.version(), "OPEN", "HEARING");
        if (h.hearingDate() == null) {
            throw new IllegalArgumentException("The hearing date is required");
        }
        if (h.hearingDate().isBefore(r.violationDate())) {
            throw new IllegalArgumentException("The hearing cannot be before the violation");
        }
        List<Attendee> attendees = h.attendees() == null ? List.of() : h.attendees();
        boolean union = attendees.stream().anyMatch(a -> "UNION_REP".equalsIgnoreCase(a.role()));
        if (!union && (h.unionRepresentativeNote() == null || h.unionRepresentativeNote().isBlank())) {
            throw ApiException.unprocessable("union-representative-required",
                    "Invite the union representative, or record why there is none (art. 122)");
        }
        if (attendees.stream().noneMatch(a -> "EMPLOYEE".equalsIgnoreCase(a.role()))) {
            throw ApiException.unprocessable("employee-must-be-invited", "The employee must be invited to the hearing");
        }
        db.jdbc().sql("""
                        update hr.discipline_case set hearing_date = :hd, hearing_location = :hl,
                               invitation_sent_on = :inv,
                               hearing_minutes_document_id = coalesce(:min, hearing_minutes_document_id),
                               union_representative_note = :un, status = 'HEARING', updated_by = :u,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("hd", h.hearingDate()).param("hl", trim(h.hearingLocation()))
                .param("inv", h.invitationSentOn()).param("min", h.hearingMinutesDocumentId())
                .param("un", trim(h.unionRepresentativeNote())).param("u", DisciplineSupport.actor())
                .param("t", DisciplineSupport.tenant()).param("id", caseId).update();
        db.jdbc().sql("delete from hr.discipline_attendee where tenant_id = :t and case_id = :c")
                .param("t", DisciplineSupport.tenant()).param("c", caseId).update();
        for (Attendee a : attendees) {
            db.jdbc().sql("""
                            insert into hr.discipline_attendee (tenant_id, case_id, attendee_role, full_name,
                                   employment_id, attended, note, created_by)
                            values (:t, :c, :r, :n, :e, :a, :note, :u)""")
                    .param("t", DisciplineSupport.tenant()).param("c", caseId)
                    .param("r", a.role().toUpperCase(Locale.ROOT)).param("n", a.fullName() == null ? ""
                            : a.fullName().strip())
                    .param("e", a.employmentId()).param("a", a.attended()).param("note", trim(a.note()))
                    .param("u", DisciplineSupport.actor()).update();
        }
        return load(caseId);
    }

    /**
     * Uploads the signed minutes of the hearing (BR-PPL-080, art. 122(1) [verify-legal]; P2C Dev8 gap 3) to Core's
     * document service (type {@code HR_DISCIPLINE_RECORD}, owner = the case, antivirus scan as for every upload) and
     * links it to the case. Allowed once the hearing is scheduled, until the case is decided; a new upload replaces the
     * link (the earlier file stays in the document service).
     */
    @HrTransactional
    public CaseView uploadMinutes(UUID caseId, String fileName, String mediaType, byte[] content, Integer version) {
        Row r = actionable(caseId, version, "HEARING", "PENDING_APPROVAL", "DECIDED");
        if (content == null || content.length == 0) {
            throw new IllegalArgumentException("The minutes file is empty");
        }
        Emp e = support.employment(r.employmentId());
        DocumentView doc = documents.trustedUpload(new Upload(LifecycleDocuments.DOC_DISCIPLINE, caseId,
                e.legalEntityId(), e.personId(), "Biên bản họp xử lý kỷ luật", null, fileName, mediaType, content));
        db.jdbc().sql("""
                        update hr.discipline_case set hearing_minutes_document_id = :doc, updated_by = :u,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("doc", doc.id()).param("u", DisciplineSupport.actor()).param("t", DisciplineSupport.tenant())
                .param("id", caseId).update();
        return load(caseId);
    }

    @HrTransactional
    public CaseView propose(UUID caseId, Proposal p) {
        Row r = actionable(caseId, p.version(), "HEARING");
        String sanction;
        try {
            sanction = DisciplineRules.sanction(p.sanctionCode());
        } catch (IllegalArgumentException ex) {
            throw "fine-prohibited".equals(ex.getMessage())
                    ? ApiException.unprocessable("fine-prohibited",
                            "A fine or a pay cut cannot replace a discipline sanction (art. 127)")
                    : ApiException.unprocessable("invalid-sanction", "Unknown sanction " + p.sanctionCode());
        }
        LocalDate decisionDate = p.decisionDate() == null ? clock.today() : p.decisionDate();
        LocalDate from = p.sanctionFrom() == null ? decisionDate : p.sanctionFrom();
        if (from.isBefore(decisionDate)) {
            throw new IllegalArgumentException("The sanction cannot start before the decision");
        }
        Params params = support.params(r.legalEntityId(), decisionDate);
        Integer months = null;
        if ("EXTEND_RAISE".equals(sanction)) {
            months = p.sanctionMonths();
            if (months == null || months < 1 || months > params.maxExtendRaiseMonths()) {
                throw ApiException.unprocessable("invalid-sanction-months", "Extending the raise period takes 1 to "
                        + params.maxExtendRaiseMonths() + " months");
            }
        }
        LocalDate extendedTo = null;
        if (p.limitationExtendedTo() != null) {
            if (p.limitationExtensionReason() == null || p.limitationExtensionReason().isBlank()) {
                throw new IllegalArgumentException("An extension of the limitation needs its reason");
            }
            LocalDate max = DisciplineRules.maxExtension(params, r.limitationDeadline(), p.forbiddenPeriodEnd());
            if (p.limitationExtendedTo().isAfter(max)) {
                throw ApiException.unprocessable("limitation-extension-too-long",
                        "The limitation can be extended to " + max + " at most (art. 123(2))");
            }
            extendedTo = p.limitationExtendedTo();
        }
        if (!DisciplineRules.withinLimitation(r.limitationDeadline(), extendedTo, decisionDate)) {
            throw ApiException.unprocessable("limitation-expired", "The limitation period ended on "
                    + (extendedTo == null ? r.limitationDeadline() : extendedTo) + " (art. 123)");
        }
        Emp e = support.employment(r.employmentId());
        List<String> protectedReasons = specialStatus.protectedReasons(e.personId(), e.id(), decisionDate);
        if (!protectedReasons.isEmpty()) {
            throw ApiException.unprocessable("discipline-forbidden-period", "Discipline is not allowed while "
                    + String.join(", ", protectedReasons) + " (art. 122(4)); extend the limitation instead",
                    Map.of("reasons", protectedReasons));
        }
        Decision d = decisions.issuePending(new Issue(e.legalEntityId(), "DISCIPLINE", e.id(), from,
                p.signatoryName(), p.signatoryTitle(), null));
        LocalDate to = DisciplineRules.sanctionEnd(sanction, from, months).orElse(null);
        db.jdbc().sql("""
                        update hr.discipline_case set sanction_code = :s, sanction_months = :m, sanction_from = :f,
                               sanction_to = :to, decision_date = :dd, limitation_extended_to = :ext,
                               limitation_extension_reason = :er, decision_id = :dec, status = 'PENDING_APPROVAL',
                               updated_by = :u, version = version + 1 where tenant_id = :t and id = :id""")
                .param("s", sanction).param("m", months).param("f", from).param("to", to).param("dd", decisionDate)
                .param("ext", extendedTo).param("er", trim(p.limitationExtensionReason())).param("dec", d.id())
                .param("u", DisciplineSupport.actor()).param("t", DisciplineSupport.tenant()).param("id", caseId)
                .update();
        CaseView v = load(caseId);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("sanctionCode", sanction);
        summary.put("violationDate", r.violationDate().toString());
        summary.put("decisionDate", decisionDate.toString());
        if (months != null) {
            summary.put("sanctionMonths", months);
        }
        support.startApproval(DisciplineCatalogues.PROCESS_DISCIPLINE, DisciplineCatalogues.SUBJECT_DISCIPLINE,
                caseId, v.version(), e, summary, Map.of("sanctionCode", sanction), clock.today());
        return v;
    }

    /** Applies the workflow outcome (callback of {@code hr.DISCIPLINE}). */
    @HrTransactional
    public Map<String, Object> applyOutcome(UUID caseId, String outcome, UUID workflowInstanceId) {
        Row r = row(caseId);
        if (!"PENDING_APPROVAL".equals(r.status())) {
            return Map.of("caseStatus", r.status());
        }
        if (!"APPROVED".equals(outcome)) {
            if (r.decisionId() != null) {
                Decision d = decisions.find(r.decisionId()).orElseThrow();
                decisions.cancel(d.id(), d.version());
            }
            db.jdbc().sql("""
                            update hr.discipline_case set status = 'HEARING', decision_id = null, sanction_code = null,
                                   sanction_months = null, sanction_from = null, sanction_to = null,
                                   decision_date = null, version = version + 1 where tenant_id = :t and id = :id""")
                    .param("t", DisciplineSupport.tenant()).param("id", caseId).update();
            return Map.of("caseStatus", "HEARING");
        }
        Decision d = decisions.approve(r.decisionId(), workflowInstanceId);
        Params params = support.params(r.legalEntityId(), r.sanctionFrom());
        LocalDate expunge = DisciplineRules.expungeDate(params, r.sanctionCode(), r.sanctionFrom()).orElse(null);
        // P2C Dev8 gap 4: a dismissal is never expunged (art. 126): nothing is left to follow, the case is CLOSED
        String status = "DISMISSAL".equals(r.sanctionCode()) ? "CLOSED" : "DECIDED";
        db.jdbc().sql("""
                        update hr.discipline_case set status = :s, expunge_date = :x, workflow_instance_id = :wf,
                               closed_on = case when :s = 'CLOSED' then cast(:today as date) end,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("s", status).param("x", expunge).param("wf", workflowInstanceId).param("today", clock.today())
                .param("t", DisciplineSupport.tenant()).param("id", caseId).update();
        if ("EXTEND_RAISE".equals(r.sanctionCode())) {
            // BR-PPL-042 / 081: the sanction extends the grade-step period (idempotent on the case)
            Integer months = db.jdbc().sql("select sanction_months from hr.discipline_case where tenant_id = :t and id = :id")
                    .param("t", DisciplineSupport.tenant()).param("id", caseId).query(Integer.class).single();
            grades.extendForDiscipline(r.employmentId(), months, r.sanctionFrom(), caseId,
                    "Kỷ luật kéo dài thời hạn nâng lương, quyết định " + d.decisionNo());
        }
        Emp e = support.employment(r.employmentId());
        outbox.publish(new DisciplineDecided(DisciplineSupport.tenant(), e.legalEntityId(), e.personId(), e.id(),
                r.sanctionFrom(), caseId, d.id(), d.decisionNo(), r.sanctionCode(), r.sanctionFrom(), r.sanctionTo(),
                expunge));
        return Map.of("caseStatus", status, "decisionNo", d.decisionNo());
    }

    @HrTransactional
    public CaseView cancel(UUID caseId, String reason, Integer version) {
        actionable(caseId, version, "OPEN", "HEARING");
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A cancellation needs a reason");
        }
        db.jdbc().sql("""
                        update hr.discipline_case set status = 'CANCELLED', cancel_reason = :r, updated_by = :u,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("r", reason.strip()).param("u", DisciplineSupport.actor())
                .param("t", DisciplineSupport.tenant()).param("id", caseId).update();
        return load(caseId);
    }

    /**
     * Closes a case without a sanction (P2C Dev8 gap 4; PPL-P2C-18): from OPEN or HEARING, when the verification or the
     * hearing did not establish a violation, the limitation period (art. 123) has run out, or the employer decides not
     * to discipline. Not for a case opened by mistake or twice (that is {@link #cancel}, CANCELLED). Both keep the
     * record. The free-text reason is required; no decision is issued and no event is published (nothing changes for
     * Payroll).
     */
    @HrTransactional
    public CaseView close(UUID caseId, String reason, Integer version) {
        actionable(caseId, version, "OPEN", "HEARING");
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Closing a case without a sanction needs a reason");
        }
        if (reason.strip().length() > 2000) {
            throw new IllegalArgumentException("The reason is at most 2000 characters");
        }
        db.jdbc().sql("""
                        update hr.discipline_case set status = 'CLOSED', closed_on = :on, close_reason = :r,
                               updated_by = :u, version = version + 1 where tenant_id = :t and id = :id""")
                .param("on", clock.today()).param("r", reason.strip()).param("u", DisciplineSupport.actor())
                .param("t", DisciplineSupport.tenant()).param("id", caseId).update();
        return load(caseId);
    }

    /** Early expungement of an EXTEND_RAISE after half of its period (art. 126(2)). */
    @HrTransactional
    public CaseView expungeEarly(UUID caseId, String note, Integer version) {
        Row r = actionable(caseId, version, "DECIDED");
        LocalDate today = clock.today();
        if (!DisciplineRules.earlyExpungeAllowed(r.sanctionCode(), r.sanctionFrom(), r.expungeDate(), today)) {
            throw ApiException.unprocessable("early-expunge-not-allowed",
                    "Only an extended raise period can be expunged early, after half of its duration (art. 126(2))");
        }
        if (note == null || note.isBlank()) {
            throw new IllegalArgumentException("Record why the discipline is expunged early");
        }
        expunge(r, "EARLY", note.strip(), today);
        return load(caseId);
    }

    /**
     * Daily: expunges the DECIDED cases whose expungement date came, when the employee committed no new violation in
     * the meantime (a new case DECIDED or pending with a violation after the sanction start blocks it for HR's
     * review).
     */
    @HrTransactional
    public Map<String, Object> expungeDue(LocalDate today) {
        List<UUID> due = db.jdbc().sql("""
                        select c.id from hr.discipline_case c
                         where c.tenant_id = :t and c.status = 'DECIDED' and c.expunge_date <= :d""")
                .param("t", DisciplineSupport.tenant()).param("d", today).query(UUID.class).list();
        int done = 0;
        int blocked = 0;
        for (UUID id : due) {
            Row r = row(id);
            boolean reoffended = db.jdbc().sql("""
                            select exists (select 1 from hr.discipline_case n
                                            where n.tenant_id = :t and n.employment_id = :e and n.id <> :id
                                              and n.status in ('PENDING_APPROVAL','DECIDED','EXPUNGED')
                                              and n.violation_date >= :f and n.violation_date < :x)""")
                    .param("t", DisciplineSupport.tenant()).param("e", r.employmentId()).param("id", id)
                    .param("f", r.sanctionFrom()).param("x", r.expungeDate()).query(Boolean.class).single();
            if (reoffended) {
                blocked++;
                continue;
            }
            expunge(r, "AUTO", null, today);
            done++;
        }
        return Map.of("expunged", done, "blockedByNewViolation", blocked);
    }

    // ============================================================================================== queries

    @HrTransactional(readOnly = true)
    public CaseView get(UUID caseId) {
        Row r = row(caseId);
        if (!access.can(PeoplePermissions.DISCIPLINE_VIEW, r.employmentId(), clock.today())) {
            throw ApiException.notFound("Discipline case", caseId);
        }
        return load(caseId);
    }

    @HrTransactional(readOnly = true)
    public List<CaseView> forEmployment(UUID employmentId) {
        access.require(PeoplePermissions.DISCIPLINE_VIEW, employmentId, clock.today());
        return db.jdbc().sql("""
                        select id from hr.discipline_case where tenant_id = :t and employment_id = :e
                         order by violation_date desc""")
                .param("t", DisciplineSupport.tenant()).param("e", employmentId).query(UUID.class).list()
                .stream().map(this::load).toList();
    }

    /** Cases in the caller's scope; {@code status} null = the open ones (not expunged / closed / cancelled). */
    @HrTransactional(readOnly = true)
    public List<CaseView> list(String status) {
        LocalDate today = clock.today();
        SqlFragment scope = access.scope(PeoplePermissions.DISCIPLINE_VIEW, today, "sc");
        return db.jdbc().sql("""
                        select c.id
                          from""" + " " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + """
                          join hr.discipline_case c on c.tenant_id = e.tenant_id and c.employment_id = e.id
                         where e.tenant_id = :t and (""" + scope.sql() + """
                           ) and ((cast(:st as text) is null and c.status in ('OPEN','HEARING','PENDING_APPROVAL',
                                  'DECIDED')) or c.status = :st)
                         order by c.violation_date desc limit 500""")
                .param("t", DisciplineSupport.tenant()).param("asOf", today).param("st", status)
                .params(scope.params()).query(UUID.class).list()
                .stream().map(this::load).toList();
    }

    // ============================================================================================== internals

    private void expunge(Row r, String kind, String note, LocalDate on) {
        db.jdbc().sql("""
                        update hr.discipline_case set status = 'EXPUNGED', expunged_on = :on, expunge_kind = :k,
                               expunge_note = :n, version = version + 1 where tenant_id = :t and id = :id""")
                .param("on", on).param("k", kind).param("n", note).param("t", DisciplineSupport.tenant())
                .param("id", r.id()).update();
        Emp e = support.employment(r.employmentId());
        outbox.publish(new DisciplineExpunged(DisciplineSupport.tenant(), e.legalEntityId(), e.personId(), e.id(), on,
                r.id(), r.sanctionCode(), kind));
    }

    private record Row(UUID id, UUID employmentId, UUID legalEntityId, LocalDate violationDate,
            LocalDate limitationDeadline, String sanctionCode, LocalDate sanctionFrom, LocalDate sanctionTo,
            LocalDate expungeDate, UUID decisionId, String status, int version) {
    }

    private Row row(UUID caseId) {
        return db.jdbc().sql("""
                        select id, employment_id, legal_entity_id, violation_date, limitation_deadline, sanction_code,
                               sanction_from, sanction_to, expunge_date, decision_id, status, version
                          from hr.discipline_case where tenant_id = :t and id = :id""")
                .param("t", DisciplineSupport.tenant()).param("id", caseId)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), date(rs, 4), date(rs, 5), rs.getString(6), date(rs, 7),
                        date(rs, 8), date(rs, 9), rs.getObject(10, UUID.class), rs.getString(11), rs.getInt(12)))
                .optional().orElseThrow(() -> ApiException.notFound("Discipline case", caseId));
    }

    private Row actionable(UUID caseId, Integer version, String... statuses) {
        Row r = row(caseId);
        if (!access.can(PeoplePermissions.DISCIPLINE_UPDATE, r.employmentId(), clock.today())) {
            throw ApiException.notFound("Discipline case", caseId);
        }
        DisciplineSupport.checkVersion(r.version(), version);
        if (!List.of(statuses).contains(r.status())) {
            throw ApiException.conflict("invalid-status-transition", "The case is " + r.status());
        }
        return r;
    }

    private CaseView load(UUID id) {
        List<Attendee> attendees = db.jdbc().sql("""
                        select attendee_role, full_name, employment_id, attended, note from hr.discipline_attendee
                         where tenant_id = :t and case_id = :c order by created_at""")
                .param("t", DisciplineSupport.tenant()).param("c", id)
                .query((rs, n) -> new Attendee(rs.getString(1), rs.getString(2), rs.getObject(3, UUID.class),
                        (Boolean) rs.getObject(4), rs.getString(5))).list();
        return db.jdbc().sql("""
                        select c.id, c.employment_id, e.employee_no, p.full_name, c.legal_entity_id, c.violation_date,
                               c.violation_category, c.discovered_date, c.rule_reference, c.description,
                               c.evidence_note, c.limitation_deadline, c.limitation_extended_to,
                               c.limitation_extension_reason, c.hearing_date, c.hearing_location,
                               c.invitation_sent_on, c.hearing_minutes_document_id, c.union_representative_note,
                               c.sanction_code, c.sanction_months, c.sanction_from, c.sanction_to, c.decision_date,
                               c.decision_id, d.decision_no, c.expunge_date, c.expunged_on, c.expunge_kind,
                               c.expunge_note, c.status, c.cancel_reason, c.closed_on, c.close_reason, c.version
                          from hr.discipline_case c
                          join hr.employment e on e.tenant_id = c.tenant_id and e.id = c.employment_id
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                          left join hr.decision d on d.tenant_id = c.tenant_id and d.id = c.decision_id
                         where c.tenant_id = :t and c.id = :id""")
                .param("t", DisciplineSupport.tenant()).param("id", id)
                .query((rs, n) -> new CaseView(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), date(rs, 6), rs.getString(7),
                        date(rs, 8), rs.getString(9), rs.getString(10), rs.getString(11), date(rs, 12), date(rs, 13),
                        rs.getString(14), date(rs, 15), rs.getString(16), date(rs, 17), rs.getObject(18, UUID.class),
                        rs.getString(19), new ArrayList<>(attendees), rs.getString(20), (Integer) rs.getObject(21),
                        date(rs, 22), date(rs, 23), date(rs, 24), rs.getObject(25, UUID.class), rs.getString(26),
                        date(rs, 27), date(rs, 28), rs.getString(29), rs.getString(30), rs.getString(31),
                        rs.getString(32), date(rs, 33), rs.getString(34), rs.getInt(35)))
                .single();
    }

    static LocalDate date(ResultSet rs, int col) throws SQLException {
        return rs.getObject(col, LocalDate.class);
    }

    static String trim(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
