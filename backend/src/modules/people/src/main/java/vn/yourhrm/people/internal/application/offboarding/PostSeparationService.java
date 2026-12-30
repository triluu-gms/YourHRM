package vn.yourhrm.people.internal.application.offboarding;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.Documents.DocumentView;
import vn.yourhrm.core.api.Documents.Upload;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.PeopleLegalParameters;
import vn.yourhrm.people.internal.application.checklist.ChecklistCatalogues;
import vn.yourhrm.people.internal.application.ess.EssKeys;
import vn.yourhrm.people.internal.application.lifecycle.LifecycleDocuments;
import vn.yourhrm.people.internal.application.offboarding.LeaverFacts.Leaver;
import vn.yourhrm.people.internal.domain.offboarding.ObligationRules;
import vn.yourhrm.people.internal.domain.offboarding.ObligationRules.DueRule;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Post-separation obligations (BR-PPL-076; Labour Code art. 48 [verify-legal]): when a separation is scheduled the
 * employer's duties are opened with their statutory due dates (legal parameter {@value ObligationRules#LEGAL_KEY},
 * calendar or working days from the termination date or from the former employee's request): close and return the
 * SI book (done ⇒ {@code hr.person.si_book_custody = RETURNED}), return original documents, issue the work
 * confirmation on request, the PIT withholding certificate on request (issued by Payroll), and the rehire flag and the
 * read-only ESS window (termination date + {@code core.former_employee_access_days}) are shown with them. A missing
 * parameter leaves the due date empty (shown as "to be set"), it never blocks the termination.
 */
@Service
public class PostSeparationService {

    private static final Logger log = LoggerFactory.getLogger(PostSeparationService.class);

    public record ObligationView(UUID id, String obligationCode, String title, String anchor, LocalDate requestedOn,
            LocalDate dueDate, String status, LocalDate doneOn, UUID documentId, String note, boolean overdue,
            int version) {
    }

    public record Overview(UUID separationId, UUID employmentId, String employeeNo, String employeeName,
            LocalDate terminationDate, String separationStatus, Boolean rehireEligible, LocalDate essReadOnlyUntil,
            String siBookCustody, List<ObligationView> obligations) {
    }

    /** A row of the HR work list of open obligations. */
    public record OpenObligation(UUID separationId, UUID employmentId, String employeeNo, String employeeName,
            LocalDate terminationDate, ObligationView obligation) {
    }

    private final HrDb db;
    private final LeaverFacts leavers;
    private final EmployeeAccess access;
    private final PeopleLegalParameters legal;
    private final Settings settings;
    private final Notifications notifications;
    private final Documents documents;
    private final BusinessClock clock;

    public PostSeparationService(HrDb db, LeaverFacts leavers, EmployeeAccess access, PeopleLegalParameters legal,
            Settings settings, Notifications notifications, Documents documents, BusinessClock clock) {
        this.db = db;
        this.leavers = leavers;
        this.access = access;
        this.legal = legal;
        this.settings = settings;
        this.notifications = notifications;
        this.documents = documents;
        this.clock = clock;
    }

    // ===================================================================================================== lifecycle

    /** Opens the obligations of a scheduled separation (idempotent). */
    @HrTransactional
    public int open(UUID separationId) {
        Leaver l = leavers.of(separationId);
        if (!l.live() || l.terminationDate() == null) {
            return 0;
        }
        Map<String, DueRule> rules = rules(l);
        int created = 0;
        for (String code : ObligationRules.STANDARD) {
            boolean exists = db.jdbc().sql("""
                            select exists (select 1 from hr.post_separation_obligation where tenant_id = :t
                               and separation_id = :s and obligation_code = :c and status <> 'CANCELLED')""")
                    .param("t", tenant()).param("s", separationId).param("c", code).query(Boolean.class).single();
            if (exists) {
                continue;
            }
            String anchor = ObligationRules.anchorOf(code);
            LocalDate due = "TERMINATION".equals(anchor)
                    ? ObligationRules.due(l.terminationDate(), rules.get(code), this::workingDaysAfter) : null;
            db.jdbc().sql("""
                            insert into hr.post_separation_obligation (tenant_id, id, separation_id, employment_id,
                                   obligation_code, anchor, due_date, status, created_by, updated_by)
                            values (:t, :id, :s, :e, :c, :a, :due, :st, :u, :u)""")
                    .param("t", tenant()).param("id", Ids.newId()).param("s", separationId)
                    .param("e", l.employmentId()).param("c", code).param("a", anchor).param("due", due)
                    .param("st", "REQUEST".equals(anchor) ? "AWAITING_REQUEST" : "OPEN").param("u", actor())
                    .update();
            created++;
        }
        return created;
    }

    /** The separation was withdrawn or cancelled: open obligations are cancelled. */
    @HrTransactional
    public int cancel(UUID separationId) {
        return db.jdbc().sql("""
                        update hr.post_separation_obligation set status = 'CANCELLED', updated_by = :u,
                               updated_at = now(), version = version + 1
                         where tenant_id = :t and separation_id = :s and status in ('OPEN','AWAITING_REQUEST')""")
                .param("u", actor()).param("t", tenant()).param("s", separationId).update();
    }

    // ===================================================================================================== HR

    @HrTransactional(readOnly = true)
    public Overview overview(UUID separationId) {
        Leaver l = leavers.of(separationId);
        LocalDate today = clock.today();
        access.require(PeoplePermissions.POST_SEPARATION_VIEW, l.employmentId(), today);
        LocalDate essUntil = null;
        if (l.terminationDate() != null) {
            try {
                essUntil = l.terminationDate().plusDays(settings.longValue(EssKeys.FORMER_EMPLOYEE_ACCESS_DAYS,
                        Settings.Scope.tenant(), today));
            } catch (RuntimeException e) {
                essUntil = null;
            }
        }
        String custody = db.jdbc().sql("select si_book_custody from hr.person where tenant_id = :t and id = :p")
                .param("t", tenant()).param("p", l.personId()).query(String.class).optional().orElse(null);
        return new Overview(l.separationId(), l.employmentId(), l.employeeNo(), l.fullName(), l.terminationDate(),
                l.status(), l.rehireEligible(), essUntil, custody, obligations(separationId, today));
    }

    /** The open obligations of the leavers in the caller's scope, earliest due first (HR work list). */
    @HrTransactional(readOnly = true)
    public List<OpenObligation> openList(boolean overdueOnly) {
        LocalDate today = clock.today();
        SqlFragment scope = access.scope(PeoplePermissions.POST_SEPARATION_VIEW, today, "ps");
        return db.jdbc().sql("""
                        select o.id, o.separation_id, o.employment_id, e.employee_no, p.full_name, s.termination_date
                          from""" + " " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + """

                          join hr.post_separation_obligation o on o.tenant_id = e.tenant_id and o.employment_id = e.id
                          join hr.separation s on s.tenant_id = o.tenant_id and s.id = o.separation_id
                          join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
                         where e.tenant_id = :t and o.status in ('OPEN','AWAITING_REQUEST')
                           and (not :overdue or (o.status = 'OPEN' and o.due_date < :asOf))
                           and""" + " " + scope.sql() + """

                         order by o.due_date nulls last, s.termination_date
                         limit 1000""")
                .param("t", tenant()).param("asOf", today).param("overdue", overdueOnly).params(scope.params())
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5),
                        rs.getObject(6, LocalDate.class)})
                .list().stream()
                .map(r -> new OpenObligation((UUID) r[1], (UUID) r[2], (String) r[3], (String) r[4],
                        (LocalDate) r[5], obligation((UUID) r[0], today)))
                .toList();
    }

    /** Records the former employee's request (work confirmation, PIT certificate): due = request + statutory days. */
    @HrTransactional
    public ObligationView recordRequest(UUID obligationId, LocalDate requestedOn, int version) {
        Row o = row(obligationId);
        Leaver l = authorise(o);
        check(o, version);
        if (!"AWAITING_REQUEST".equals(o.status()) && !"OPEN".equals(o.status())) {
            throw ApiException.conflict("obligation-closed", "The obligation is " + o.status());
        }
        LocalDate req = requestedOn == null ? clock.today() : requestedOn;
        DueRule rule = rules(l).get(o.code());
        LocalDate due = ObligationRules.due(req, rule, this::workingDaysAfter);
        db.jdbc().sql("""
                        update hr.post_separation_obligation set status = 'OPEN', anchor = 'REQUEST',
                               requested_on = :r, due_date = :due, updated_by = :u, updated_at = now(),
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("r", req).param("due", due).param("u", actor()).param("t", tenant()).param("id", obligationId)
                .update();
        return obligation(obligationId, clock.today());
    }

    @HrTransactional
    public ObligationView complete(UUID obligationId, LocalDate doneOn, UUID documentId, String note, int version) {
        Row o = row(obligationId);
        Leaver l = authorise(o);
        check(o, version);
        if (!"OPEN".equals(o.status()) && !"AWAITING_REQUEST".equals(o.status())) {
            throw ApiException.conflict("obligation-closed", "The obligation is " + o.status());
        }
        db.jdbc().sql("""
                        update hr.post_separation_obligation set status = 'DONE', done_on = :d,
                               document_id = coalesce(:doc, document_id), note = coalesce(:n, note), updated_by = :u,
                               updated_at = now(), version = version + 1 where tenant_id = :t and id = :id""")
                .param("d", doneOn == null ? clock.today() : doneOn).param("doc", documentId)
                .param("n", text(note)).param("u", actor()).param("t", tenant()).param("id", obligationId).update();
        if (ObligationRules.SI_BOOK_RETURN.equals(o.code())) {
            db.jdbc().sql("""
                            update hr.person set si_book_custody = 'RETURNED', updated_by = :u, updated_at = now(),
                                   version = version + 1 where tenant_id = :t and id = :p""")
                    .param("u", actor()).param("t", tenant()).param("p", l.personId()).update();
        }
        return obligation(obligationId, clock.today());
    }

    @HrTransactional
    public ObligationView waive(UUID obligationId, String note, int version) {
        Row o = row(obligationId);
        authorise(o);
        check(o, version);
        if (text(note) == null) {
            throw ApiException.unprocessable("reason-required", "A reason is required (e.g. not applicable)");
        }
        if (List.of("DONE", "WAIVED", "CANCELLED").contains(o.status())) {
            throw ApiException.conflict("obligation-closed", "The obligation is " + o.status());
        }
        db.jdbc().sql("""
                        update hr.post_separation_obligation set status = 'WAIVED', note = :n, updated_by = :u,
                               updated_at = now(), version = version + 1 where tenant_id = :t and id = :id""")
                .param("n", text(note)).param("u", actor()).param("t", tenant()).param("id", obligationId).update();
        return obligation(obligationId, clock.today());
    }

    /** A tenant-specific extra obligation (e.g. return of a training bond certificate). */
    @HrTransactional
    public ObligationView add(UUID separationId, String code, String title, LocalDate dueDate) {
        Leaver l = leavers.of(separationId);
        access.require(PeoplePermissions.POST_SEPARATION_UPDATE, l.employmentId(), clock.today());
        String c = code == null ? null : code.strip().toUpperCase(Locale.ROOT);
        if (c == null || !c.matches("^[A-Z][A-Z0-9_]{1,39}$") || text(title) == null) {
            throw ApiException.unprocessable("invalid-obligation", "A code (A-Z, 0-9, _) and a title are required");
        }
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into hr.post_separation_obligation (tenant_id, id, separation_id, employment_id,
                                   obligation_code, title, anchor, due_date, status, created_by, updated_by)
                            values (:t, :id, :s, :e, :c, :ti, 'TERMINATION', :due, 'OPEN', :u, :u)""")
                    .param("t", tenant()).param("id", id).param("s", separationId).param("e", l.employmentId())
                    .param("c", c).param("ti", text(title)).param("due", dueDate).param("u", actor()).update();
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw ApiException.conflict("duplicate-obligation", "This obligation already exists");
        }
        return obligation(id, clock.today());
    }

    /** Sets the rehire eligibility of the leaver (separation and employment, BR-PPL-076). */
    @HrTransactional
    public Overview setRehireEligible(UUID separationId, boolean eligible) {
        Leaver l = leavers.of(separationId);
        access.require(PeoplePermissions.POST_SEPARATION_UPDATE, l.employmentId(), clock.today());
        db.jdbc().sql("""
                        update hr.separation set is_rehire_eligible = :r, updated_by = :u, updated_at = now(),
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("r", eligible).param("u", actor()).param("t", tenant()).param("id", separationId).update();
        db.jdbc().sql("""
                        update hr.employment set is_rehire_eligible = :r, updated_by = :u, updated_at = now(),
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("r", eligible).param("u", actor()).param("t", tenant()).param("id", l.employmentId())
                .update();
        return overview(separationId);
    }

    @HrTransactional
    public DocumentView upload(UUID obligationId, String fileName, String mediaType, byte[] content) {
        Row o = row(obligationId);
        Leaver l = authorise(o);
        return documents.trustedUpload(new Upload(LifecycleDocuments.DOC_OBLIGATION, obligationId, l.legalEntityId(),
                l.personId(), o.code(), null, fileName, mediaType, content));
    }

    // ===================================================================================================== reminders

    /** Daily: one reminder per overdue obligation and day to the holders of the update permission. */
    @HrTransactional
    public int remindOverdue(LocalDate today) {
        List<Object[]> rows = db.jdbc().sql("""
                        select o.id, o.employment_id, o.obligation_code, coalesce(o.title, o.obligation_code), o.due_date,
                               e.employee_no
                          from hr.post_separation_obligation o
                          join hr.employment e on e.tenant_id = o.tenant_id and e.id = o.employment_id
                         where o.tenant_id = :t and o.status = 'OPEN' and o.due_date < :d
                           and (o.last_reminded_on is null or o.last_reminded_on < :d)""")
                .param("t", tenant()).param("d", today)
                .query((rs, n) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getString(3), rs.getString(4), rs.getObject(5, LocalDate.class), rs.getString(6)})
                .list();
        int sent = 0;
        for (Object[] r : rows) {
            Optional<AuthorizationTarget.Employee> target = access.target((UUID) r[1], today);
            if (target.isPresent()) {
                Map<String, Object> payload = new HashMap<>();
                payload.put("employeeNo", r[5] == null ? "" : r[5]);
                payload.put("obligation", r[3]);
                payload.put("dueDate", ((LocalDate) r[4]).format(java.time.format.DateTimeFormatter
                        .ofPattern("dd/MM/yyyy")));
                notifications.send(new SendRequest(ChecklistCatalogues.EVENT_OBLIGATION_OVERDUE, "hr",
                        new Recipients(null, List.of(Audience.permission(PeoplePermissions.POST_SEPARATION_UPDATE,
                                target.get()))),
                        payload, "hr.post_separation_obligation", (UUID) r[0], "/people/post-separation",
                        "obligation-overdue:" + r[0] + ":" + today, null));
                sent++;
            }
            db.jdbc().sql("update hr.post_separation_obligation set last_reminded_on = :d where tenant_id = :t and id = :id")
                    .param("d", today).param("t", tenant()).param("id", r[0]).update();
        }
        return sent;
    }

    // ===================================================================================================== helpers

    private Map<String, DueRule> rules(Leaver l) {
        try {
            return legal.find(ObligationRules.LEGAL_KEY, new Scope(l.legalEntityId(), null),
                            l.terminationDate() == null ? clock.today() : l.terminationDate())
                    .map(v -> ObligationRules.parse(v.asMap())).orElseGet(Map::of);
        } catch (RuntimeException e) {
            log.warn("Legal parameter {} is unusable: {}", ObligationRules.LEGAL_KEY, e.getMessage());
            return Map.of();
        }
    }

    /** {@code days} working days after {@code from} (Mon-Fri; public holidays are not known to People). */
    private LocalDate workingDaysAfter(LocalDate from, int days) {
        LocalDate d = from;
        int left = days;
        while (left > 0) {
            d = d.plusDays(1);
            if (d.getDayOfWeek().getValue() <= 5) {
                left--;
            }
        }
        return d;
    }

    private record Row(UUID id, UUID separationId, UUID employmentId, String code, String status, int version) {
    }

    private Row row(UUID id) {
        return db.jdbc().sql("""
                        select id, separation_id, employment_id, obligation_code, status, version
                          from hr.post_separation_obligation where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4), rs.getString(5), rs.getInt(6)))
                .optional().orElseThrow(() -> ApiException.notFound("Obligation", id));
    }

    private Leaver authorise(Row o) {
        if (!access.can(PeoplePermissions.POST_SEPARATION_UPDATE, o.employmentId(), clock.today())) {
            throw ApiException.notFound("Obligation", o.id());
        }
        return leavers.of(o.separationId());
    }

    private static void check(Row o, int version) {
        if (o.version() != version) {
            throw ApiException.conflict("stale-version", "The obligation was changed by someone else; reload it");
        }
    }

    private List<ObligationView> obligations(UUID separationId, LocalDate today) {
        List<UUID> ids = db.jdbc().sql("""
                        select id from hr.post_separation_obligation where tenant_id = :t and separation_id = :s
                           and status <> 'CANCELLED' order by due_date nulls last, obligation_code""")
                .param("t", tenant()).param("s", separationId).query(UUID.class).list();
        List<ObligationView> out = new ArrayList<>();
        ids.forEach(id -> out.add(obligation(id, today)));
        return out;
    }

    private ObligationView obligation(UUID id, LocalDate today) {
        return db.jdbc().sql("""
                        select id, obligation_code, title, anchor, requested_on, due_date, status, done_on, document_id,
                               note, version from hr.post_separation_obligation where tenant_id = :t and id = :id""")
                .param("t", tenant()).param("id", id)
                .query((rs, n) -> {
                    LocalDate due = rs.getObject(6, LocalDate.class);
                    String status = rs.getString(7);
                    return new ObligationView(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                            rs.getString(4), rs.getObject(5, LocalDate.class), due, status,
                            rs.getObject(8, LocalDate.class), rs.getObject(9, UUID.class), rs.getString(10),
                            "OPEN".equals(status) && due != null && due.isBefore(today), rs.getInt(11));
                }).single();
    }

    private static String text(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String v = s.strip();
        if (v.length() > 2000) {
            throw ApiException.unprocessable("text-too-long", "At most 2000 characters");
        }
        return v;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID actor() {
        return TenantContext.current().userAccountId();
    }
}
