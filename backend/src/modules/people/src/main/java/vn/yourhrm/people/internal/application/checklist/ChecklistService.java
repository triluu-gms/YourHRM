package vn.yourhrm.people.internal.application.checklist;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.Documents.DocumentView;
import vn.yourhrm.core.api.Documents.Upload;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.people.api.ChecklistStatusChanged;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.checklist.ChecklistTemplateService.TemplateView;
import vn.yourhrm.people.internal.domain.checklist.ChecklistRules;
import vn.yourhrm.people.internal.domain.checklist.ChecklistRules.Progress;
import vn.yourhrm.people.internal.domain.checklist.ChecklistRules.TaskState;
import vn.yourhrm.people.internal.domain.checklist.TaskDefinition;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Checklists of employees (BR-PPL-060/062/063): an ONBOARDING checklist per hire, an OFFBOARDING checklist per
 * scheduled separation (its CLEARANCE tasks are the department sign-offs of BR-PPL-062), a TRANSFER checklist per
 * transfer. A checklist copies the tasks of the chosen template; due dates are anchor + offset.
 * <ul>
 *   <li>Who may act on a task: HR with {@code hr.checklist.update} on the employee; the named owner; the employee's
 *       line manager for MANAGER tasks; the employee (ESS) for EMPLOYEE tasks; a holder of
 *       {@code hr.checklist_task.update} on the employee for a task owned by a role (IT, FINANCE, ADMIN ...);</li>
 *   <li>a task that needs an attachment is completed with a document; WAIVED needs a reason and is reserved to HR
 *       for mandatory tasks;</li>
 *   <li>when no mandatory task is OPEN the checklist is COMPLETED ({@code people.ChecklistStatusChanged}); reopening
 *       a task reopens it;</li>
 *   <li>owners are notified when the checklist opens and by the daily reminders ({@link ChecklistReminders}).</li>
 * </ul>
 */
@Service
public class ChecklistService {

    static final DateTimeFormatter VN = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    public record TaskView(UUID id, int seq, String title, String description, String category, String ownerRoleCode,
            UUID ownerUserId, LocalDate dueDate, boolean mandatory, boolean requiresAttachment, UUID documentId,
            String status, String note, String waiveReason, Instant completedAt, UUID completedBy, boolean overdue,
            boolean canAct, int version) {
    }

    public record ChecklistView(UUID id, UUID employmentId, String employeeNo, String employeeName, UUID legalEntityId,
            String eventType, String title, UUID templateId, UUID sourceRefId, UUID separationId, LocalDate anchorDate,
            String status, Instant completedAt, String cancelReason, Progress progress, List<TaskView> tasks,
            int version) {
    }

    /** A row of the dashboard (BR-PPL-063). */
    public record ChecklistSummary(UUID id, UUID employmentId, String employeeNo, String employeeName,
            UUID legalEntityId, UUID orgUnitId, String eventType, String title, LocalDate anchorDate, String status,
            Progress progress, LocalDate nextDueDate) {
    }

    public record Dashboard(Map<String, Map<String, Integer>> countsByEvent, List<ChecklistSummary> checklists) {
    }

    /** A task in "my tasks" with the employee it is about. */
    public record MyTask(UUID checklistId, String eventType, String checklistTitle, UUID employmentId,
            String employeeNo, String employeeName, TaskView task) {
    }

    /** An ad-hoc task HR adds to an open checklist. */
    public record NewTask(String title, String description, String ownerRole, UUID ownerUserId, LocalDate dueDate,
            Boolean mandatory, Boolean requiresAttachment, String category) {
    }

    private final HrDb db;
    private final HrOutbox outbox;
    private final EmployeeAccess access;
    private final AuthorizationService authz;
    private final ChecklistTemplateService templates;
    private final Notifications notifications;
    private final Documents documents;
    private final BusinessClock clock;

    public ChecklistService(HrDb db, HrOutbox outbox, EmployeeAccess access, AuthorizationService authz,
            ChecklistTemplateService templates, Notifications notifications, Documents documents,
            BusinessClock clock) {
        this.db = db;
        this.outbox = outbox;
        this.access = access;
        this.authz = authz;
        this.templates = templates;
        this.notifications = notifications;
        this.documents = documents;
        this.clock = clock;
    }

    // ===================================================================================================== open

    /**
     * Opens a checklist from a template (BR-PPL-060). With {@code templateId} null the most specific active template of
     * the event is used; {@code auto} = called by a lifecycle event: no template or an existing checklist of the same
     * employment, event and source is not an error (empty result).
     */
    @HrTransactional
    public Optional<UUID> open(UUID employmentId, String eventType, UUID sourceRefId, UUID separationId,
            LocalDate anchorDate, UUID templateId, boolean auto) {
        Employment e = employment(employmentId);
        boolean exists = db.jdbc().sql("""
                        select exists (select 1 from hr.checklist where tenant_id = :t and employment_id = :e
                           and event_type = :ev and status <> 'CANCELLED'
                           and coalesce(source_ref_id, cast(:nil as uuid)) = coalesce(cast(:src as uuid), cast(:nil as uuid)))""")
                .param("t", tenant()).param("e", employmentId).param("ev", eventType).param("src", sourceRefId)
                .param("nil", NIL).query(Boolean.class).single();
        if (exists) {
            if (auto) {
                return Optional.empty();
            }
            throw ApiException.conflict("checklist-exists", "This employee already has a " + eventType
                    + " checklist for this event");
        }
        Optional<TemplateView> template = templateId != null ? templates.find(templateId)
                : templates.pick(eventType, e.legalEntityId(), e.employeeCategoryCode());
        if (template.isEmpty()) {
            if (auto) {
                return Optional.empty();
            }
            throw ApiException.unprocessable("no-checklist-template", "No active " + eventType
                    + " checklist template applies to this employee");
        }
        TemplateView tpl = template.get();
        if (!tpl.eventType().equals(eventType)) {
            throw ApiException.unprocessable("template-event-mismatch", "The template is for " + tpl.eventType());
        }
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.checklist (tenant_id, id, employment_id, template_id, event_type, separation_id,
                               legal_entity_id, source_ref_id, anchor_date, title, status, created_by, updated_by)
                        values (:t, :id, :e, :tpl, :ev, :sep, :le, :src, :anchor, :title, 'OPEN', :u, :u)""")
                .param("t", tenant()).param("id", id).param("e", employmentId).param("tpl", tpl.id())
                .param("ev", eventType).param("sep", separationId).param("le", e.legalEntityId())
                .param("src", sourceRefId).param("anchor", anchorDate).param("title", tpl.name())
                .param("u", actor()).update();
        int seq = 1;
        for (TaskDefinition d : tpl.tasks()) {
            insertTask(id, seq++, d.title(), d.description(), d.category(), d.ownerRole(), null,
                    ChecklistRules.due(anchorDate, d.dueOffsetDays()), d.dueOffsetDays(), d.mandatory(),
                    d.requiresAttachment());
        }
        publish(id, ChecklistStatusChanged.OPENED);
        notifyAssigned(id, null);
        return Optional.of(id);
    }

    /** HR opens a checklist by hand (e.g. a template added after the hire). */
    @HrTransactional
    public ChecklistView openManually(UUID employmentId, String eventType, UUID templateId, LocalDate anchorDate,
            UUID sourceRefId) {
        LocalDate today = clock.today();
        access.require(PeoplePermissions.CHECKLIST_UPDATE, employmentId, today);
        String event = eventType == null ? null : eventType.toUpperCase(Locale.ROOT);
        if (event == null || !ChecklistRules.EVENT_TYPES.contains(event)) {
            throw ApiException.unprocessable("invalid-event-type", "The event is one of " + ChecklistRules.EVENT_TYPES);
        }
        Employment e = employment(employmentId);
        UUID separation = null;
        LocalDate anchor = anchorDate;
        if ("OFFBOARDING".equals(event)) {
            Optional<Object[]> sep = db.jdbc().sql("""
                            select id, last_working_date from hr.separation where tenant_id = :t and employment_id = :e
                               and status in ('APPROVED','SCHEDULED','COMPLETED') order by created_at desc limit 1""")
                    .param("t", tenant()).param("e", employmentId)
                    .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, LocalDate.class)})
                    .optional();
            if (sep.isEmpty()) {
                throw ApiException.unprocessable("no-scheduled-separation",
                        "An offboarding checklist needs an approved separation");
            }
            separation = (UUID) sep.get()[0];
            sourceRefId = separation;
            anchor = anchor != null ? anchor : (LocalDate) sep.get()[1];
        }
        if (anchor == null) {
            anchor = "ONBOARDING".equals(event) ? e.hireDate() : today;
        }
        UUID id = open(employmentId, event, sourceRefId, separation, anchor, templateId, false).orElseThrow();
        return get(id);
    }

    /** Cancels the open checklists of an employment and event (hire cancelled, separation withdrawn). */
    @HrTransactional
    public int cancelFor(UUID employmentId, String eventType, UUID sourceRefId, String reason) {
        List<UUID> ids = db.jdbc().sql("""
                        select id from hr.checklist where tenant_id = :t and employment_id = :e and event_type = :ev
                           and status = 'OPEN' and (cast(:src as uuid) is null or source_ref_id = :src)""")
                .param("t", tenant()).param("e", employmentId).param("ev", eventType).param("src", sourceRefId)
                .query(UUID.class).list();
        ids.forEach(id -> doCancel(id, reason));
        return ids.size();
    }

    @HrTransactional
    public ChecklistView cancel(UUID checklistId, String reason, int version) {
        Head h = head(checklistId);
        access.require(PeoplePermissions.CHECKLIST_UPDATE, h.employmentId(), clock.today());
        checkVersion(h.version(), version);
        if (!"OPEN".equals(h.status())) {
            throw ApiException.conflict("checklist-not-open", "Only an open checklist can be cancelled");
        }
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required");
        }
        doCancel(checklistId, reason.strip());
        return get(checklistId);
    }

    private void doCancel(UUID id, String reason) {
        db.jdbc().sql("""
                        update hr.checklist_task set status = 'CANCELLED', updated_by = :u, updated_at = now(),
                               version = version + 1 where tenant_id = :t and checklist_id = :id and status = 'OPEN'""")
                .param("u", actor()).param("t", tenant()).param("id", id).update();
        db.jdbc().sql("""
                        update hr.checklist set status = 'CANCELLED', cancel_reason = :r, updated_by = :u,
                               updated_at = now(), version = version + 1 where tenant_id = :t and id = :id""")
                .param("r", reason).param("u", actor()).param("t", tenant()).param("id", id).update();
        publish(id, ChecklistStatusChanged.CANCELLED);
    }

    // ===================================================================================================== read

    @HrTransactional(readOnly = true)
    public List<ChecklistView> forEmployment(UUID employmentId) {
        access.require(PeoplePermissions.CHECKLIST_VIEW, employmentId, clock.today());
        return db.jdbc().sql("select id from hr.checklist where tenant_id = :t and employment_id = :e "
                        + "order by created_at desc")
                .param("t", tenant()).param("e", employmentId).query(UUID.class).list().stream()
                .map(this::load).toList();
    }

    @HrTransactional(readOnly = true)
    public ChecklistView get(UUID checklistId) {
        Head h = head(checklistId);
        if (!access.can(PeoplePermissions.CHECKLIST_VIEW, h.employmentId(), clock.today())
                && load(checklistId).tasks().stream().noneMatch(TaskView::canAct)) {
            throw ApiException.notFound("Checklist", checklistId);
        }
        return load(checklistId);
    }

    /** The OFFBOARDING checklist of a separation, if any (BR-PPL-062 overview). */
    @HrTransactional(readOnly = true)
    public Optional<ChecklistView> forSeparation(UUID separationId) {
        return db.jdbc().sql("""
                        select id from hr.checklist where tenant_id = :t and separation_id = :s
                         order by (status = 'OPEN') desc, created_at desc limit 1""")
                .param("t", tenant()).param("s", separationId).query(UUID.class).optional().map(this::load);
    }

    /**
     * The dashboard of HR and managers (BR-PPL-063): the open (and, with {@code includeClosed}, recently closed)
     * checklists of the employees in the caller's {@code hr.checklist.view} scope with their progress, plus counts per
     * event (open, overdue, completed in the last 30 days).
     */
    @HrTransactional(readOnly = true)
    public Dashboard dashboard(String eventType, boolean overdueOnly, UUID legalEntityId, boolean includeClosed) {
        LocalDate today = clock.today();
        SqlFragment scope = access.scope(PeoplePermissions.CHECKLIST_VIEW, today, "sc");
        var q = db.jdbc().sql("""
                        select c.id, c.employment_id, e.employee_no, p.full_name, c.legal_entity_id, pa.org_unit_id,
                               c.event_type, c.title, c.anchor_date, c.status
                          from""" + " " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + """
                          join hr.checklist c on c.tenant_id = e.tenant_id and c.employment_id = e.id
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                         where e.tenant_id = :t and (""" + scope.sql() + """
                           ) and (cast(:ev as text) is null or c.event_type = :ev)
                           and (cast(:le as uuid) is null or c.legal_entity_id = :le)
                           and (c.status = 'OPEN' or (:closed and c.updated_at > now() - interval '30 days'))
                         order by c.anchor_date nulls last, c.created_at
                         limit 1000""")
                .param("t", tenant()).param("asOf", today)
                .param("ev", eventType == null ? null : eventType.toUpperCase(Locale.ROOT))
                .param("le", legalEntityId).param("closed", includeClosed);
        q = q.params(scope.params());
        record Row(UUID id, UUID employmentId, String no, String name, UUID le, UUID org, String ev, String title,
                LocalDate anchor, String status) {
        }
        List<Row> rows = q.query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class),
                rs.getString(7), rs.getString(8), rs.getObject(9, LocalDate.class), rs.getString(10))).list();
        Map<UUID, List<TaskState>> states = taskStates(rows.stream().map(Row::id).toList());
        List<ChecklistSummary> out = new ArrayList<>();
        Map<String, Map<String, Integer>> counts = new LinkedHashMap<>();
        for (String ev : List.of("ONBOARDING", "OFFBOARDING", "TRANSFER")) {
            counts.put(ev, new LinkedHashMap<>(Map.of("open", 0, "overdue", 0, "completed", 0)));
        }
        for (Row r : rows) {
            List<TaskState> s = states.getOrDefault(r.id(), List.of());
            Progress progress = ChecklistRules.progress(s, today);
            Map<String, Integer> c = counts.get(r.ev());
            if ("OPEN".equals(r.status())) {
                c.merge("open", 1, Integer::sum);
                if (progress.overdue() > 0) {
                    c.merge("overdue", 1, Integer::sum);
                }
            } else if ("COMPLETED".equals(r.status())) {
                c.merge("completed", 1, Integer::sum);
            }
            if (overdueOnly && progress.overdue() == 0) {
                continue;
            }
            LocalDate next = s.stream().filter(x -> "OPEN".equals(x.status()) && x.dueDate() != null)
                    .map(TaskState::dueDate).min(LocalDate::compareTo).orElse(null);
            out.add(new ChecklistSummary(r.id(), r.employmentId(), r.no(), r.name(), r.le(), r.org(), r.ev(),
                    r.title(), r.anchor(), r.status(), progress, next));
        }
        return new Dashboard(counts, out);
    }

    /**
     * The open tasks the caller can act on (BR-PPL-063 "my tasks"): named to them, MANAGER tasks of their direct
     * reports, EMPLOYEE tasks of their own employments, and tasks owned by a role on employees in their
     * {@code hr.checklist_task.update} scope.
     */
    @HrTransactional(readOnly = true)
    public List<MyTask> myTasks() {
        LocalDate today = clock.today();
        Set<UUID> mine = authz.scopeFor(PeoplePermissions.ESS_VIEW, today).employmentIds();
        SqlFragment roleScope = access.scope(PeoplePermissions.CHECKLIST_TASK_UPDATE, today, "rs");
        var q = db.jdbc().sql("""
                        select k.id, c.id, c.event_type, c.title, c.employment_id, e.employee_no, p.full_name
                          from""" + " " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + """
                          join hr.checklist c on c.tenant_id = e.tenant_id and c.employment_id = e.id
                          join hr.checklist_task k on k.tenant_id = c.tenant_id and k.checklist_id = c.id
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                         where e.tenant_id = :t and k.status = 'OPEN' and c.status = 'OPEN'
                           and (k.owner_user_id = :me
                                or (k.owner_user_id is null and k.owner_role_code = 'EMPLOYEE' and c.employment_id in (:mine))
                                or (k.owner_user_id is null and k.owner_role_code = 'MANAGER' and pa.manager_employment_id in (:mine))
                                or (k.owner_user_id is null and k.owner_role_code not in ('HR','MANAGER','EMPLOYEE')
                                    and (""" + roleScope.sql() + """
                                    )))
                         order by k.due_date nulls last, k.seq
                         limit 500""")
                .param("t", tenant()).param("asOf", today).param("me", actor())
                .param("mine", mine.isEmpty() ? List.of(NIL) : List.copyOf(mine));
        q = q.params(roleScope.params());
        record Row(UUID taskId, UUID checklistId, String ev, String title, UUID employmentId, String no, String name) {
        }
        List<Row> rows = q.query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                rs.getString(3), rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7)))
                .list();
        List<MyTask> out = new ArrayList<>();
        for (Row r : rows) {
            TaskRow t = task(r.taskId());
            out.add(new MyTask(r.checklistId(), r.ev(), r.title(), r.employmentId(), r.no(), r.name(),
                    toView(t, today, true)));
        }
        return out;
    }

    // ===================================================================================================== tasks

    @HrTransactional
    public ChecklistView complete(UUID taskId, String note, UUID documentId, int version) {
        TaskRow t = actionable(taskId, version);
        UUID doc = documentId != null ? documentId : t.documentId();
        if (t.requiresAttachment() && doc == null) {
            throw ApiException.unprocessable("attachment-required", "This task is completed with a document");
        }
        db.jdbc().sql("""
                        update hr.checklist_task set status = 'DONE', document_id = :doc, note = :note,
                               completed_at = now(), completed_by = :u, updated_by = :u, updated_at = now(),
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("doc", doc).param("note", trim(note, 2000)).param("u", actor()).param("t", tenant())
                .param("id", taskId).update();
        return afterTaskChange(t.checklistId());
    }

    @HrTransactional
    public ChecklistView waive(UUID taskId, String reason, int version) {
        TaskRow t = actionable(taskId, version);
        if (t.mandatory() && !access.can(PeoplePermissions.CHECKLIST_UPDATE, t.employmentId(), clock.today())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "waive-needs-hr", "Only HR may waive a mandatory task");
        }
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required to waive a task");
        }
        db.jdbc().sql("""
                        update hr.checklist_task set status = 'WAIVED', waive_reason = :r, completed_at = now(),
                               completed_by = :u, updated_by = :u, updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("r", trim(reason, 2000)).param("u", actor()).param("t", tenant()).param("id", taskId).update();
        return afterTaskChange(t.checklistId());
    }

    /** Reopens a DONE / WAIVED task (HR); a COMPLETED checklist becomes OPEN again. */
    @HrTransactional
    public ChecklistView reopen(UUID taskId, int version) {
        TaskRow t = task(taskId);
        access.require(PeoplePermissions.CHECKLIST_UPDATE, t.employmentId(), clock.today());
        checkVersion(t.version(), version);
        if (!List.of("DONE", "WAIVED").contains(t.status()) || "CANCELLED".equals(t.checklistStatus())) {
            throw ApiException.conflict("task-not-reopenable", "Only a done or waived task of a live checklist can "
                    + "be reopened");
        }
        db.jdbc().sql("""
                        update hr.checklist_task set status = 'OPEN', waive_reason = null, completed_at = null,
                               completed_by = null, updated_by = :u, updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("u", actor()).param("t", tenant()).param("id", taskId).update();
        if ("COMPLETED".equals(t.checklistStatus())) {
            db.jdbc().sql("""
                            update hr.checklist set status = 'OPEN', completed_at = null, updated_by = :u,
                                   updated_at = now(), version = version + 1 where tenant_id = :t and id = :id""")
                    .param("u", actor()).param("t", tenant()).param("id", t.checklistId()).update();
            publish(t.checklistId(), ChecklistStatusChanged.OPENED);
        }
        return load(t.checklistId());
    }

    /** Re-assigns a task to a named user and / or moves its due date (HR). */
    @HrTransactional
    public ChecklistView assign(UUID taskId, UUID ownerUserId, LocalDate dueDate, int version) {
        TaskRow t = task(taskId);
        access.require(PeoplePermissions.CHECKLIST_UPDATE, t.employmentId(), clock.today());
        checkVersion(t.version(), version);
        if (!"OPEN".equals(t.status())) {
            throw ApiException.conflict("task-not-open", "Only an open task can be re-assigned");
        }
        db.jdbc().sql("""
                        update hr.checklist_task set owner_user_id = :o, due_date = coalesce(:d, due_date),
                               updated_by = :u, updated_at = now(), version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("o", ownerUserId).param("d", dueDate).param("u", actor()).param("t", tenant())
                .param("id", taskId).update();
        if (ownerUserId != null) {
            notifyAssigned(t.checklistId(), taskId);
        }
        return load(t.checklistId());
    }

    /** HR adds an ad-hoc task to an open checklist. */
    @HrTransactional
    public ChecklistView addTask(UUID checklistId, NewTask n) {
        Head h = head(checklistId);
        access.require(PeoplePermissions.CHECKLIST_UPDATE, h.employmentId(), clock.today());
        if (!"OPEN".equals(h.status()) && !"COMPLETED".equals(h.status())) {
            throw ApiException.conflict("checklist-not-open", "Tasks are added to a live checklist only");
        }
        Map<String, Object> raw = new HashMap<>();
        raw.put("title", n.title());
        raw.put("description", n.description());
        raw.put("ownerRole", n.ownerRole());
        raw.put("mandatory", n.mandatory());
        raw.put("requiresAttachment", n.requiresAttachment());
        raw.put("category", n.category());
        TaskDefinition.Parsed parsed = TaskDefinition.parse(List.of(raw));
        if (!parsed.valid()) {
            throw ApiException.unprocessable("invalid-task", "The task is invalid",
                    Map.of("problems", parsed.problems()));
        }
        TaskDefinition d = parsed.tasks().getFirst();
        int seq = db.jdbc().sql("select coalesce(max(seq), 0) + 1 from hr.checklist_task where tenant_id = :t "
                        + "and checklist_id = :c")
                .param("t", tenant()).param("c", checklistId).query(Integer.class).single();
        UUID taskId = insertTask(checklistId, seq, d.title(), d.description(), d.category(), d.ownerRole(),
                n.ownerUserId(), n.dueDate(), null, d.mandatory(), d.requiresAttachment());
        if ("COMPLETED".equals(h.status()) && d.mandatory()) {
            db.jdbc().sql("""
                            update hr.checklist set status = 'OPEN', completed_at = null, updated_by = :u,
                                   updated_at = now(), version = version + 1 where tenant_id = :t and id = :id""")
                    .param("u", actor()).param("t", tenant()).param("id", checklistId).update();
            publish(checklistId, ChecklistStatusChanged.OPENED);
        }
        notifyAssigned(checklistId, taskId);
        return load(checklistId);
    }

    /** Stores the evidence file of a task (Core document service) after the task-level check. */
    @HrTransactional(readOnly = true)
    public DocumentView uploadEvidence(UUID taskId, String fileName, String mediaType, byte[] content) {
        TaskRow t = task(taskId);
        if (!canAct(t, clock.today())) {
            throw ApiException.notFound("Checklist task", taskId);
        }
        UUID person = db.jdbc().sql("select person_id from hr.employment where tenant_id = :t and id = :e")
                .param("t", tenant()).param("e", t.employmentId()).query(UUID.class).single();
        return documents.trustedUpload(new Upload(vn.yourhrm.people.internal.application.lifecycle.LifecycleDocuments.DOC_CHECKLIST_EVIDENCE, taskId, t.legalEntityId(), person, t.title(),
                null, fileName, mediaType, content));
    }

    // ===================================================================================================== internals

    private ChecklistView afterTaskChange(UUID checklistId) {
        Head h = head(checklistId);
        List<TaskState> states = taskStates(List.of(checklistId)).getOrDefault(checklistId, List.of());
        if ("OPEN".equals(h.status()) && ChecklistRules.complete(states)) {
            db.jdbc().sql("""
                            update hr.checklist set status = 'COMPLETED', completed_at = now(), updated_by = :u,
                                   updated_at = now(), version = version + 1 where tenant_id = :t and id = :id""")
                    .param("u", actor()).param("t", tenant()).param("id", checklistId).update();
            publish(checklistId, ChecklistStatusChanged.COMPLETED);
        }
        return load(checklistId);
    }

    private TaskRow actionable(UUID taskId, int version) {
        TaskRow t = task(taskId);
        if (!canAct(t, clock.today())) {
            throw ApiException.notFound("Checklist task", taskId);
        }
        checkVersion(t.version(), version);
        if (!"OPEN".equals(t.status()) || !"OPEN".equals(t.checklistStatus())) {
            throw ApiException.conflict("task-not-open", "The task is " + t.status());
        }
        return t;
    }

    boolean canAct(TaskRow t, LocalDate today) {
        if (access.can(PeoplePermissions.CHECKLIST_UPDATE, t.employmentId(), today)) {
            return true;
        }
        UUID me = actor();
        if (me != null && me.equals(t.ownerUserId())) {
            return true;
        }
        if (t.ownerUserId() != null) {
            return false;
        }
        String owner = t.ownerRoleCode() == null ? TaskDefinition.HR : t.ownerRoleCode();
        return switch (owner) {
            case TaskDefinition.HR -> false;
            case TaskDefinition.EMPLOYEE -> authz.scopeFor(PeoplePermissions.ESS_REQUEST, today).employmentIds()
                    .contains(t.employmentId());
            case TaskDefinition.MANAGER -> managerOf(t.employmentId(), today)
                    .map(m -> authz.scopeFor(PeoplePermissions.ESS_VIEW, today).employmentIds().contains(m))
                    .orElse(false);
            default -> access.can(PeoplePermissions.CHECKLIST_TASK_UPDATE, t.employmentId(), today);
        };
    }

    private Optional<UUID> managerOf(UUID employmentId, LocalDate asOf) {
        return db.jdbc().sql("select pa.manager_employment_id from " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN
                        + " where e.tenant_id = :t and e.id = :e")
                .param("t", tenant()).param("e", employmentId).param("asOf", asOf)
                .query((rs, n) -> rs.getObject(1, UUID.class)).optional().filter(java.util.Objects::nonNull);
    }

    private UUID insertTask(UUID checklistId, int seq, String title, String description, String category,
            String ownerRole, UUID ownerUserId, LocalDate due, Integer offset, boolean mandatory, boolean attachment) {
        UUID id = Ids.newId();
        db.jdbc().sql("""
                        insert into hr.checklist_task (tenant_id, id, checklist_id, seq, title, description, category,
                               owner_role_code, owner_user_id, due_date, due_offset_days, is_mandatory,
                               requires_attachment, status, created_by, updated_by)
                        values (:t, :id, :c, :seq, :title, :d, :cat, :role, :owner, :due, :off, :m, :a, 'OPEN', :u, :u)""")
                .param("t", tenant()).param("id", id).param("c", checklistId).param("seq", seq).param("title", title)
                .param("d", description).param("cat", category).param("role", ownerRole).param("owner", ownerUserId)
                .param("due", due).param("off", offset).param("m", mandatory).param("a", attachment)
                .param("u", actor()).update();
        return id;
    }

    private void publish(UUID checklistId, String status) {
        ChecklistView c = load(checklistId);
        UUID person = db.jdbc().sql("select person_id from hr.employment where tenant_id = :t and id = :e")
                .param("t", tenant()).param("e", c.employmentId()).query(UUID.class).single();
        Progress p = c.progress();
        outbox.publish(new ChecklistStatusChanged(tenant(), c.legalEntityId(), person, c.employmentId(),
                c.anchorDate() == null ? clock.today() : c.anchorDate(), checklistId, c.eventType(), status,
                c.sourceRefId(), p.total(), p.done(), p.clearanceOpen() == 0));
    }

    /** Notifies the owners of the open tasks of a checklist (or of one task). */
    void notifyAssigned(UUID checklistId, UUID onlyTask) {
        ChecklistView c = load(checklistId);
        for (TaskView t : c.tasks()) {
            if (!"OPEN".equals(t.status()) || (onlyTask != null && !onlyTask.equals(t.id()))) {
                continue;
            }
            sendTo(c, t, ChecklistCatalogues.EVENT_TASK_ASSIGNED, "assigned:" + t.id() + ":"
                    + (t.ownerUserId() == null ? t.ownerRoleCode() : t.ownerUserId()));
        }
    }

    /** One notification about a task to its owners. */
    void sendTo(ChecklistView c, TaskView t, String event, String dedupeKey) {
        LocalDate today = clock.today();
        Optional<AuthorizationTarget.Employee> target = access.target(c.employmentId(), today);
        if (target.isEmpty()) {
            return;
        }
        List<Audience> audiences = new ArrayList<>();
        Set<UUID> users = Set.of();
        if (t.ownerUserId() != null) {
            users = Set.of(t.ownerUserId());
        } else {
            String owner = t.ownerRoleCode() == null ? TaskDefinition.HR : t.ownerRoleCode();
            switch (owner) {
                case TaskDefinition.HR -> audiences.add(Audience.permission(PeoplePermissions.CHECKLIST_UPDATE,
                        target.get()));
                case TaskDefinition.EMPLOYEE -> audiences.add(Audience.employee(c.employmentId()));
                case TaskDefinition.MANAGER -> managerOf(c.employmentId(), today)
                        .ifPresent(m -> audiences.add(Audience.employee(m)));
                default -> audiences.add(Audience.role(owner, target.get()));
            }
        }
        if (users.isEmpty() && audiences.isEmpty()) {
            return;
        }
        Map<String, Object> payload = new HashMap<>();
        payload.put("employeeNo", c.employeeNo() == null ? "" : c.employeeNo());
        payload.put("taskTitle", t.title());
        payload.put("checklistTitle", c.title() == null ? c.eventType() : c.title());
        payload.put("dueDate", t.dueDate() == null ? "" : VN.format(t.dueDate()));
        notifications.send(new SendRequest(event, "hr", new Recipients(users, audiences), payload,
                "hr.checklist", c.id(), "/people/checklists/" + c.id(), dedupeKey, null));
    }

    private Map<UUID, List<TaskState>> taskStates(List<UUID> checklistIds) {
        Map<UUID, List<TaskState>> out = new HashMap<>();
        if (checklistIds.isEmpty()) {
            return out;
        }
        db.jdbc().sql("""
                        select checklist_id, status, is_mandatory, due_date, category from hr.checklist_task
                         where tenant_id = :t and checklist_id in (:ids)""")
                .param("t", tenant()).param("ids", checklistIds)
                .query(rs -> {
                    out.computeIfAbsent(rs.getObject(1, UUID.class), k -> new ArrayList<>()).add(new TaskState(
                            rs.getString(2), rs.getBoolean(3), rs.getObject(4, LocalDate.class), rs.getString(5)));
                });
        return out;
    }

    ChecklistView load(UUID checklistId) {
        LocalDate today = clock.today();
        Head h = head(checklistId);
        List<TaskRow> tasks = db.jdbc().sql(TASK_SELECT + " where k.tenant_id = :t and k.checklist_id = :c order by k.seq")
                .param("t", tenant()).param("c", checklistId).query(ChecklistService::mapTask).list();
        boolean hr = access.can(PeoplePermissions.CHECKLIST_UPDATE, h.employmentId(), today);
        List<TaskView> views = tasks.stream().map(t -> toView(t, today, hr || canAct(t, today))).toList();
        Progress progress = ChecklistRules.progress(tasks.stream().map(t -> new TaskState(t.status(), t.mandatory(),
                t.dueDate(), t.category())).toList(), today);
        return new ChecklistView(h.id(), h.employmentId(), h.employeeNo(), h.employeeName(), h.legalEntityId(),
                h.eventType(), h.title(), h.templateId(), h.sourceRefId(), h.separationId(), h.anchorDate(),
                h.status(), h.completedAt(), h.cancelReason(), progress, views, h.version());
    }

    private static TaskView toView(TaskRow t, LocalDate today, boolean canAct) {
        boolean overdue = ChecklistRules.overdue(new TaskState(t.status(), t.mandatory(), t.dueDate(), t.category()),
                today);
        return new TaskView(t.id(), t.seq(), t.title(), t.description(), t.category(), t.ownerRoleCode(),
                t.ownerUserId(), t.dueDate(), t.mandatory(), t.requiresAttachment(), t.documentId(), t.status(),
                t.note(), t.waiveReason(), t.completedAt(), t.completedBy(), overdue,
                canAct && "OPEN".equals(t.status()) && "OPEN".equals(t.checklistStatus()), t.version());
    }

    record Head(UUID id, UUID employmentId, String employeeNo, String employeeName, UUID legalEntityId,
            String eventType, String title, UUID templateId, UUID sourceRefId, UUID separationId, LocalDate anchorDate,
            String status, Instant completedAt, String cancelReason, int version) {
    }

    Head head(UUID checklistId) {
        return db.jdbc().sql("""
                        select c.id, c.employment_id, e.employee_no, p.full_name, c.legal_entity_id, c.event_type,
                               c.title, c.template_id, c.source_ref_id, c.separation_id, c.anchor_date, c.status,
                               c.completed_at, c.cancel_reason, c.version
                          from hr.checklist c
                          join hr.employment e on e.tenant_id = c.tenant_id and e.id = c.employment_id
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                         where c.tenant_id = :t and c.id = :id""")
                .param("t", tenant()).param("id", checklistId)
                .query((rs, n) -> {
                    OffsetDateTime done = rs.getObject(13, OffsetDateTime.class);
                    return new Head(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                            rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6), rs.getString(7),
                            rs.getObject(8, UUID.class), rs.getObject(9, UUID.class), rs.getObject(10, UUID.class),
                            rs.getObject(11, LocalDate.class), rs.getString(12),
                            done == null ? null : done.toInstant(), rs.getString(14), rs.getInt(15));
                })
                .optional().orElseThrow(() -> ApiException.notFound("Checklist", checklistId));
    }

    record TaskRow(UUID id, UUID checklistId, String checklistStatus, UUID employmentId, UUID legalEntityId, int seq,
            String title, String description, String category, String ownerRoleCode, UUID ownerUserId,
            LocalDate dueDate, boolean mandatory, boolean requiresAttachment, UUID documentId, String status,
            String note, String waiveReason, Instant completedAt, UUID completedBy, int version) {
    }

    private static final String TASK_SELECT = """
            select k.id, k.checklist_id, c.status, c.employment_id, c.legal_entity_id, k.seq, k.title, k.description,
                   k.category, k.owner_role_code, k.owner_user_id, k.due_date, k.is_mandatory, k.requires_attachment,
                   k.document_id, k.status, k.note, k.waive_reason, k.completed_at, k.completed_by, k.version
              from hr.checklist_task k
              join hr.checklist c on c.tenant_id = k.tenant_id and c.id = k.checklist_id""";

    private static TaskRow mapTask(ResultSet rs, int n) throws SQLException {
        OffsetDateTime done = rs.getObject(19, OffsetDateTime.class);
        return new TaskRow(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getObject(4, UUID.class), rs.getObject(5, UUID.class), rs.getInt(6), rs.getString(7),
                rs.getString(8), rs.getString(9), rs.getString(10), rs.getObject(11, UUID.class),
                rs.getObject(12, LocalDate.class), rs.getBoolean(13), rs.getBoolean(14), rs.getObject(15, UUID.class),
                rs.getString(16), rs.getString(17), rs.getString(18), done == null ? null : done.toInstant(),
                rs.getObject(20, UUID.class), rs.getInt(21));
    }

    TaskRow task(UUID taskId) {
        return db.jdbc().sql(TASK_SELECT + " where k.tenant_id = :t and k.id = :id").param("t", tenant())
                .param("id", taskId).query(ChecklistService::mapTask).optional()
                .orElseThrow(() -> ApiException.notFound("Checklist task", taskId));
    }

    record Employment(UUID id, UUID personId, UUID legalEntityId, String employeeCategoryCode, LocalDate hireDate,
            String employeeNo) {
    }

    Employment employment(UUID employmentId) {
        return db.jdbc().sql("""
                        select id, person_id, legal_entity_id, employee_category_code, hire_date, employee_no
                          from hr.employment where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", employmentId)
                .query((rs, n) -> new Employment(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getObject(5, LocalDate.class),
                        rs.getString(6)))
                .optional().orElseThrow(() -> ApiException.notFound("Employment", employmentId));
    }

    private static void checkVersion(int actual, int expected) {
        if (actual != expected) {
            throw ApiException.conflict("stale-version", "The record was changed by someone else; reload it");
        }
    }

    private static String trim(String s, int max) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String v = s.strip();
        if (v.length() > max) {
            throw ApiException.unprocessable("text-too-long", "At most " + max + " characters");
        }
        return v;
    }

    static final UUID NIL = new UUID(0, 0);

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }
}
