package vn.yourhrm.people.internal.application.documents;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.DocumentGeneration;
import vn.yourhrm.core.api.DocumentGeneration.GenerateRequest;
import vn.yourhrm.core.api.DocumentGeneration.Generated;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.JobCatalogue;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.people.api.IncomeConfirmationSource;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.ApprovalSubjects;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.family.SelfServiceScope;
import vn.yourhrm.people.internal.application.family.SelfServiceScope.Self;
import vn.yourhrm.people.internal.application.person.PersonSupport;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * HR letters on request (BR-PPL-132, Dev2 ppl-p2): employment confirmation, income confirmation (paid income from
 * Payroll, {@link IncomeConfirmationSource}), visa support letter and work-experience certificate. The employee asks in
 * ESS (or HR issues one directly); the request goes through the Core approval {@code hr.LETTER_REQUEST} unless the
 * tenant lists the type in {@code hr.letter.direct_types}; on approval People fills the tenant's template
 * {@code HR_LETTER_<TYPE>} (Core, versioned and bilingual: BR-PPL-131), files the PDF in the employee repository
 * (category HR_LETTER) and notifies the employee, who downloads it in ESS. A template that is missing or broken leaves
 * the request FAILED with the reason; HR can retry after fixing it.
 *
 * <p>No P3 value is printed on letters; letters that need a passport number are completed by hand (open point).
 */
@Service
public class LetterService {

    private static final DateTimeFormatter VN = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MM/yyyy");
    private static final Map<String, String[]> CONTRACT_TYPES = Map.of(
            "PROBATION", new String[] {"Hợp đồng thử việc", "Probation agreement"},
            "DEFINITE", new String[] {"Hợp đồng lao động xác định thời hạn", "Definite-term labour contract"},
            "INDEFINITE", new String[] {"Hợp đồng lao động không xác định thời hạn", "Indefinite-term labour contract"},
            "SEASONAL", new String[] {"Hợp đồng lao động thời vụ", "Seasonal labour contract"},
            "SERVICE", new String[] {"Hợp đồng dịch vụ", "Service contract"});

    public record LetterRequest(UUID employmentId, String letterType, String language, String purpose,
            String addressee, Integer incomeMonths) {
    }

    public record LetterView(UUID id, UUID personId, UUID employmentId, String employeeNo, String fullName,
            String letterType, String language, String purpose, String addressee, Integer incomeMonths,
            String channel, String status, UUID workflowInstanceId, UUID documentId, String documentNumber,
            String decisionNote, String failureReason, Instant issuedAt, Instant createdAt, int version) {
    }

    private final HrDb db;
    private final PersonSupport support;
    private final SelfServiceScope self;
    private final EmployeeAccess access;
    private final Settings settings;
    private final WorkflowService workflow;
    private final DocumentGeneration generation;
    private final Documents documents;
    private final JobCatalogue jobs;
    private final Notifications notifications;
    private final AuditLog audit;
    private final EmployeeDocumentService repository;
    private final ObjectProvider<IncomeConfirmationSource> income;

    public LetterService(HrDb db, PersonSupport support, SelfServiceScope self, EmployeeAccess access,
            Settings settings, WorkflowService workflow, DocumentGeneration generation, Documents documents,
            JobCatalogue jobs, Notifications notifications, AuditLog audit, EmployeeDocumentService repository,
            ObjectProvider<IncomeConfirmationSource> income) {
        this.db = db;
        this.support = support;
        this.self = self;
        this.access = access;
        this.settings = settings;
        this.workflow = workflow;
        this.generation = generation;
        this.documents = documents;
        this.jobs = jobs;
        this.notifications = notifications;
        this.audit = audit;
        this.repository = repository;
        this.income = income;
    }

    // ================================================================================================== ESS

    @HrTransactional
    public LetterView request(LetterRequest r) {
        Self me = self.require(PeoplePermissions.ESS_REQUEST);
        UUID employment = r.employmentId() != null ? r.employmentId() : me.employmentIds().getFirst();
        if (!me.employmentIds().contains(employment)) {
            throw ApiException.notFound("Employment", employment);
        }
        return submit(me.personId(), employment, r, "ESS");
    }

    @HrTransactional(readOnly = true)
    public List<LetterView> mine() {
        Self me = self.require(PeoplePermissions.ESS_VIEW);
        return query("l.person_id = :p", Map.of("p", me.personId()), null);
    }

    @HrTransactional
    public LetterView cancelMine(UUID id) {
        Self me = self.require(PeoplePermissions.ESS_REQUEST);
        LetterView l = load(id).filter(x -> x.personId().equals(me.personId()))
                .orElseThrow(() -> ApiException.notFound("Letter request", id));
        if (!"PENDING_APPROVAL".equals(l.status())) {
            throw ApiException.unprocessable("invalid-status-transition", "Only a pending request can be cancelled");
        }
        setStatus(id, "CANCELLED", null);
        if (l.workflowInstanceId() != null) {
            workflow.cancelByOwner(l.workflowInstanceId(), "Cancelled by the employee");
        }
        return load(id).orElseThrow();
    }

    @HrTransactional(readOnly = true)
    public Documents.DownloadLink myLink(UUID id) {
        Self me = self.require(PeoplePermissions.ESS_VIEW);
        LetterView l = load(id).filter(x -> x.personId().equals(me.personId()) && x.documentId() != null)
                .orElseThrow(() -> ApiException.notFound("Letter", id));
        return documents.trustedLink(l.documentId(), null);
    }

    // ================================================================================================== HR

    @HrTransactional(readOnly = true)
    public List<LetterView> list(String status, UUID personId) {
        SqlFragment scope = access.scope(PeoplePermissions.LETTER_VIEW, support.today(), "s");
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder("true");
        if (status != null && !status.isBlank()) {
            where.append(" and l.status = :st");
            p.put("st", status);
        }
        if (personId != null) {
            where.append(" and l.person_id = :p");
            p.put("p", personId);
        }
        return query(where.toString(), p, scope);
    }

    /** HR issues a letter directly (no approval: the issuer is the approver). */
    @HrTransactional
    public LetterView issue(LetterRequest r) {
        if (r.employmentId() == null) {
            throw ApiException.unprocessable("employment-required", "Give the employment the letter is about");
        }
        access.require(PeoplePermissions.LETTER_ISSUE, r.employmentId(), support.today());
        UUID person = db.jdbc().sql("select person_id from hr.employment where tenant_id = :t and id = :e")
                .param("t", support.tenant()).param("e", r.employmentId()).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.notFound("Employment", r.employmentId()));
        return submit(person, r.employmentId(), r, "HR");
    }

    /** Generates again a FAILED letter (e.g. after the template was published). */
    @HrTransactional
    public LetterView retry(UUID id) {
        LetterView l = load(id).orElseThrow(() -> ApiException.notFound("Letter request", id));
        access.require(PeoplePermissions.LETTER_ISSUE, l.employmentId(), support.today());
        if (!"FAILED".equals(l.status())) {
            throw ApiException.unprocessable("invalid-status-transition", "Only a failed letter is generated again");
        }
        generate(id);
        return load(id).orElseThrow();
    }

    @HrTransactional(readOnly = true)
    public Documents.DownloadLink link(UUID id) {
        LetterView l = load(id).orElseThrow(() -> ApiException.notFound("Letter request", id));
        if (!access.can(PeoplePermissions.LETTER_VIEW, l.employmentId(), support.today()) || l.documentId() == null) {
            throw ApiException.notFound("Letter", id);
        }
        return documents.trustedLink(l.documentId(), null);
    }

    /** Applies the outcome of {@code hr.LETTER_REQUEST} (workflow listener). Idempotent. */
    @HrTransactional
    public Map<String, Object> applyOutcome(WorkflowCompleted e) {
        Optional<LetterView> found = load(e.subjectId());
        if (found.isEmpty() || !"PENDING_APPROVAL".equals(found.get().status())) {
            return Map.of("status", found.map(LetterView::status).orElse("GONE"));
        }
        LetterView l = found.get();
        String comment = e.history().stream()
                .filter(h -> !"COMPLETE".equals(h.action()) && h.comment() != null && !h.comment().isBlank())
                .reduce((a, b) -> b).map(h -> h.comment()).orElse(null);
        if (!"APPROVED".equals(e.outcome())) {
            String status = "REJECTED".equals(e.outcome()) ? "REJECTED" : "CANCELLED";
            setStatus(l.id(), status, comment);
            notifyEmployee(l, status);
            return Map.of("status", status);
        }
        db.jdbc().sql("update hr.letter_request set decision_note = :n where tenant_id = :t and id = :id")
                .param("n", comment).param("t", support.tenant()).param("id", l.id()).update();
        String status = generate(l.id());
        notifyEmployee(load(l.id()).orElseThrow(), status);
        return Map.of("status", status);
    }

    // ================================================================================================== flow

    private LetterView submit(UUID personId, UUID employmentId, LetterRequest r, String channel) {
        String type = r.letterType() == null ? "" : r.letterType().trim().toUpperCase(Locale.ROOT);
        if (!DocumentKeys.LETTER_TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-letter-type", "Letter types: " + DocumentKeys.LETTER_TYPES);
        }
        String lang = r.language() == null ? "VI" : r.language().trim().toUpperCase(Locale.ROOT);
        if (!List.of("VI", "EN").contains(lang)) {
            throw ApiException.unprocessable("invalid-language", "Language VI or EN");
        }
        Integer months = null;
        if ("INCOME_CONFIRMATION".equals(type)) {
            if (income.getIfAvailable() == null) {
                throw ApiException.unprocessable("income-source-unavailable", "Income confirmations need the payroll "
                        + "income data, which is not connected yet");
            }
            months = r.incomeMonths() == null ? 6 : r.incomeMonths();
            if (months < 1 || months > 24) {
                throw ApiException.unprocessable("invalid-income-months", "Income months: 1-24");
            }
        }
        if (r.purpose() != null && r.purpose().length() > 500 || r.addressee() != null && r.addressee().length() > 500) {
            throw ApiException.unprocessable("text-too-long", "Purpose and addressee are at most 500 characters");
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.letter_request (tenant_id, id, person_id, employment_id, letter_type, language,
                               purpose, addressee, income_months, channel, status, requested_by, created_by, updated_by)
                        values (:t, :id, :p, :e, :type, :lang, :pur, :adr, :m, :ch, 'PENDING_APPROVAL', :a, :a, :a)""")
                .param("t", support.tenant()).param("id", id).param("p", personId).param("e", employmentId)
                .param("type", type).param("lang", lang).param("pur", blankToNull(r.purpose()))
                .param("adr", blankToNull(r.addressee())).param("m", months).param("ch", channel)
                .param("a", support.actor()).update();
        boolean direct = "HR".equals(channel) || directTypes().contains(type);
        if (direct) {
            generate(id);
            return load(id).orElseThrow();
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("letterType", type);
        summary.put("language", lang);
        if (months != null) {
            summary.put("incomeMonths", months);
        }
        summary.put("channel", channel);
        ApprovalSubjects.ofPerson(db, summary, personId);
        var target = access.target(employmentId, support.today());
        var started = workflow.start(new StartRequest(DocumentKeys.PROCESS_LETTER, DocumentKeys.SUBJECT_LETTER, id, 0,
                "letter:" + id, null, personId, target.map(x -> x.legalEntityId()).orElse(null),
                target.map(x -> x.orgUnitId()).orElse(null), target.map(x -> x.locationId()).orElse(null), null,
                summary, Map.of("letterType", type), Map.of()));
        db.jdbc().sql("update hr.letter_request set workflow_instance_id = :w where tenant_id = :t and id = :id")
                .param("w", started.instanceId()).param("t", support.tenant()).param("id", id).update();
        if ("APPROVED".equals(started.status())) {
            generate(id);
        }
        return load(id).orElseThrow();
    }

    /** Fills the tenant template and files the letter; a failure leaves the request FAILED with the reason. */
    private String generate(UUID id) {
        LetterView l = load(id).orElseThrow();
        Generated g;
        UUID le = db.jdbc().sql("select legal_entity_id from hr.employment where tenant_id = :t and id = :e")
                .param("t", support.tenant()).param("e", l.employmentId()).query(UUID.class).single();
        try {
            String[] name = DocumentCatalogues.letterName(l.letterType());
            g = generation.generate(new GenerateRequest(DocumentKeys.TEMPLATE_PREFIX + l.letterType(), le, id,
                    l.personId(), ("EN".equals(l.language()) ? name[1] : name[0]) + " - " + l.employeeNo(),
                    support.today(), fields(l), l.workflowInstanceId()));
        } catch (ApiException e) {
            db.jdbc().sql("""
                            update hr.letter_request set status = 'FAILED', failure_reason = :r, version = version + 1,
                                   updated_by = :a where tenant_id = :t and id = :id""")
                    .param("r", e.code()).param("a", support.actor()).param("t", support.tenant()).param("id", id)
                    .update();
            return "FAILED";
        }
        UUID filed = repository.fileTrusted(l.personId(), l.employmentId(), DocumentKeys.CATEGORY_LETTER,
                g.documentId(), DocumentCatalogues.letterName(l.letterType())[0]
                        + (g.documentNumber() == null ? "" : " " + g.documentNumber()), "hr.letter_request", id);
        db.jdbc().sql("""
                        update hr.letter_request set status = 'ISSUED', document_id = :doc, document_number = :no,
                               hr_document_id = :hd, failure_reason = null, issued_at = now(), issued_by = :a,
                               version = version + 1, updated_by = :a where tenant_id = :t and id = :id""")
                .param("doc", g.documentId()).param("no", g.documentNumber()).param("hd", filed)
                .param("a", support.actor()).param("t", support.tenant()).param("id", id).update();
        audit.record(new BusinessAction("ISSUE_HR_LETTER", "hr", "letter_request", id, le,
                Map.of("letterType", l.letterType(), "documentId", g.documentId().toString())));
        return "ISSUED";
    }

    /** The letter's merge fields ({@link DocumentCatalogues#LETTER_FIELDS}); all present, empty when unknown. */
    Map<String, Object> fields(LetterView l) {
        Map<String, Object> f = new HashMap<>();
        UUID t = support.tenant();
        f.put("letter.date", VN.format(support.today()));
        f.put("letter.purpose", nz(l.purpose()));
        f.put("letter.addressee", nz(l.addressee()));
        db.jdbc().sql("""
                        select p.full_name, p.latin_name, p.birth_date, p.gender_code, e.employee_no, e.hire_date,
                               e.end_date, e.status
                          from hr.person p join hr.employment e on e.tenant_id = p.tenant_id and e.person_id = p.id
                         where p.tenant_id = :t and e.id = :e""")
                .param("t", t).param("e", l.employmentId()).query(rs -> {
                    f.put("employee.full_name", nz(rs.getString(1)));
                    f.put("employee.latin_name", nz(rs.getString(2)));
                    LocalDate birth = rs.getObject(3, LocalDate.class);
                    f.put("employee.birth_date", birth == null ? "" : VN.format(birth));
                    String g = rs.getString(4);
                    f.put("employee.gender_vi", "M".equals(g) ? "Nam" : "F".equals(g) ? "Nữ" : "");
                    f.put("employee.gender_en", "M".equals(g) ? "Male" : "F".equals(g) ? "Female" : "");
                    f.put("employee.no", nz(rs.getString(5)));
                    f.put("employment.hire_date", VN.format(rs.getObject(6, LocalDate.class)));
                    LocalDate end = rs.getObject(7, LocalDate.class);
                    f.put("employment.end_date", end == null ? "" : VN.format(end));
                    boolean ended = "TERMINATED".equals(rs.getString(8));
                    f.put("employment.status_vi", ended ? "Đã nghỉ việc" : "Đang làm việc");
                    f.put("employment.status_en", ended ? "Former employee" : "Currently employed");
                });
        // assignment history (current knowledge) for the job title and the work-experience lines
        record Line(LocalDate from, LocalDate to, UUID title) {
        }
        List<Line> lines = db.jdbc().sql("""
                        select valid_from, valid_to, job_title_id from hr.assignment
                         where tenant_id = :t and employment_id = :e and assignment_type = 'PRIMARY'
                           and superseded_at is null order by valid_from""")
                .param("t", t).param("e", l.employmentId())
                .query((rs, n) -> new Line(rs.getObject(1, LocalDate.class), rs.getObject(2, LocalDate.class),
                        rs.getObject(3, UUID.class)))
                .list();
        List<UUID> ids = lines.stream().map(Line::title).filter(java.util.Objects::nonNull).distinct().toList();
        Map<UUID, JobCatalogue.JobTitle> titles = ids.isEmpty() ? Map.of() : jobs.jobTitles(ids);
        StringBuilder vi = new StringBuilder();
        StringBuilder en = new StringBuilder();
        for (Line x : lines) {
            JobCatalogue.JobTitle jt = x.title() == null ? null : titles.get(x.title());
            String period = VN.format(x.from()) + " - " + (x.to() == null ? "nay / present"
                    : VN.format(x.to().minusDays(1)));
            if (!vi.isEmpty()) {
                vi.append('\n');
                en.append('\n');
            }
            vi.append(period).append(": ").append(jt == null ? "" : nz(jt.nameVi()));
            en.append(period).append(": ").append(jt == null ? "" : nz(jt.nameEn() != null ? jt.nameEn() : jt.nameVi()));
        }
        Line last = lines.isEmpty() ? null : lines.getLast();
        JobCatalogue.JobTitle current = last == null || last.title() == null ? null : titles.get(last.title());
        f.put("job.title_vi", current == null ? "" : nz(current.nameVi()));
        f.put("job.title_en", current == null ? "" : nz(current.nameEn() != null ? current.nameEn() : current.nameVi()));
        f.put("experience.history_vi", vi.toString());
        f.put("experience.history_en", en.toString());
        String contractType = db.jdbc().sql("""
                        select contract_type_code from hr.contract where tenant_id = :t and employment_id = :e
                           and status in ('ACTIVE','SUSPENDED','EXPIRED','TERMINATED') order by start_date desc limit 1""")
                .param("t", t).param("e", l.employmentId()).query(String.class).optional().orElse(null);
        String[] ct = contractType == null ? new String[] {"", ""}
                : CONTRACT_TYPES.getOrDefault(contractType, new String[] {contractType, contractType});
        f.put("contract.type_vi", ct[0]);
        f.put("contract.type_en", ct[1]);
        incomeFields(l, f);
        f.put("signatory.name", "");
        f.put("signatory.title", "");
        return f;
    }

    private void incomeFields(LetterView l, Map<String, Object> f) {
        for (String k : List.of("income.months", "income.period", "income.average_gross", "income.average_net",
                "income.table", "income.currency")) {
            f.put(k, "");
        }
        IncomeConfirmationSource source = income.getIfAvailable();
        if (!"INCOME_CONFIRMATION".equals(l.letterType()) || source == null || l.incomeMonths() == null) {
            return;
        }
        YearMonth to = YearMonth.from(support.today()).minusMonths(1);
        YearMonth from = to.minusMonths(l.incomeMonths() - 1L);
        List<IncomeConfirmationSource.MonthIncome> months = source.income(l.employmentId(), from, to);
        if (months.isEmpty()) {
            throw ApiException.unprocessable("no-income-data", "No closed payroll for " + MONTH.format(from) + " - "
                    + MONTH.format(to));
        }
        BigDecimal gross = BigDecimal.ZERO;
        BigDecimal net = BigDecimal.ZERO;
        List<String> rows = new ArrayList<>();
        for (var m : months) {
            gross = gross.add(m.gross());
            net = net.add(m.net());
            rows.add(MONTH.format(m.month()) + ": " + money(m.gross()) + " / " + money(m.net()));
        }
        BigDecimal n = BigDecimal.valueOf(months.size());
        f.put("income.months", String.valueOf(months.size()));
        f.put("income.period", MONTH.format(months.getFirst().month()) + " - " + MONTH.format(months.getLast().month()));
        f.put("income.average_gross", money(gross.divide(n, 0, RoundingMode.HALF_UP)));
        f.put("income.average_net", money(net.divide(n, 0, RoundingMode.HALF_UP)));
        f.put("income.table", String.join("\n", rows));
        f.put("income.currency", nz(months.getFirst().currency()));
    }

    private static String money(BigDecimal v) {
        DecimalFormatSymbols s = new DecimalFormatSymbols(Locale.ROOT);
        s.setGroupingSeparator('.');
        return new DecimalFormat("#,##0", s).format(v.setScale(0, RoundingMode.HALF_UP));
    }

    @SuppressWarnings("unchecked")
    private List<String> directTypes() {
        Object v = settings.value(DocumentKeys.SETTING_LETTER_DIRECT_TYPES, Settings.Scope.tenant(), support.today());
        return v instanceof List<?> list ? (List<String>) list : List.of();
    }

    private void setStatus(UUID id, String status, String note) {
        db.jdbc().sql("""
                        update hr.letter_request set status = :s, decision_note = coalesce(:n, decision_note),
                               version = version + 1, updated_by = :a
                         where tenant_id = :t and id = :id and status = 'PENDING_APPROVAL'""")
                .param("s", status).param("n", note).param("a", support.actor()).param("t", support.tenant())
                .param("id", id).update();
    }

    private void notifyEmployee(LetterView l, String status) {
        notifications.send(new SendRequest(DocumentKeys.EVENT_LETTER_DECIDED, "hr",
                new Recipients(null, List.of(Notifications.Audience.employee(l.employmentId()))),
                Map.of("letterType", DocumentCatalogues.letterName(l.letterType())[0], "outcome", status),
                DocumentKeys.SUBJECT_LETTER, l.id(), "/people/me/letters", "letter:" + l.id() + ":" + status, null));
    }

    Optional<LetterView> load(UUID id) {
        return query("l.id = :id", Map.of("id", id), null).stream().findFirst();
    }

    private List<LetterView> query(String where, Map<String, Object> params, SqlFragment scope) {
        return db.jdbc().sql("""
                        select l.*, e.employee_no, p.full_name from hr.letter_request l
                          join hr.person p on p.tenant_id = l.tenant_id and p.id = l.person_id
                          join """ + " " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + " " + """
                               on e.tenant_id = l.tenant_id and e.id = l.employment_id
                         where l.tenant_id = :t and """ + " " + where
                        + (scope == null ? "" : " and " + scope.sql()) + " order by l.created_at desc limit 500")
                .params(scope == null ? Map.of() : scope.params()).params(params).param("t", support.tenant())
                .param("asOf", support.today()).query(this::map).list();
    }

    private LetterView map(ResultSet rs, int n) throws SQLException {
        Timestamp issued = rs.getTimestamp("issued_at");
        return new LetterView(rs.getObject("id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getString("employee_no"), rs.getString("full_name"),
                rs.getString("letter_type"), rs.getString("language"), rs.getString("purpose"),
                rs.getString("addressee"), rs.getObject("income_months", Integer.class), rs.getString("channel"),
                rs.getString("status"), rs.getObject("workflow_instance_id", UUID.class),
                rs.getObject("document_id", UUID.class), rs.getString("document_number"),
                rs.getString("decision_note"), rs.getString("failure_reason"),
                issued == null ? null : issued.toInstant(), rs.getTimestamp("created_at").toInstant(),
                rs.getInt("version"));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
