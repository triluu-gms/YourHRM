package vn.yourhrm.people.internal.application.training;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.ApprovalSubjects;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.family.SelfServiceScope;
import vn.yourhrm.people.internal.domain.training.TrainingRules;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * Training catalogue, classes and enrolments (BR-PPL-100):
 * <ul>
 *   <li>courses (internal / external, cost, validity, certificate) and classes (schedule, trainer, capacity, cost,
 *       enrolment mode); a class runs PLANNED → OPEN → IN_PROGRESS → COMPLETED (or CANCELLED);</li>
 *   <li>HR / managers nominate employees (enrolled at once, within capacity); employees enrol themselves in OPEN
 *       self-service classes, approved by the line manager ({@code hr.TRAINING_ENROLMENT});</li>
 *   <li>attendance per class day, results (PASS / FAIL, score; PASS by default when the attendance reaches the class
 *       minimum); completing the class writes a training record per passed enrolment, with the validity end, and
 *       issues the course certificate ({@link TrainingCertificates}, BR-PPL-019).</li>
 * </ul>
 */
@Service
public class TrainingService {

    static final Set<String> LIVE = Set.of("PENDING_APPROVAL", "ENROLLED");

    public record CourseInput(String code, String name, String category, String deliveryMode, String provider,
            BigDecimal durationHours, BigDecimal defaultCostAmount, String currencyCode, Integer validityMonths,
            Boolean issuesCertificate, String certificateTypeCode, Boolean safetyTraining, String safetyGroupCode,
            String description, Boolean active, Integer version) {
    }

    public record CourseView(UUID id, String code, String name, String category, String deliveryMode,
            String provider, BigDecimal durationHours, BigDecimal defaultCostAmount, String currencyCode,
            Integer validityMonths, boolean issuesCertificate, String certificateTypeCode, boolean safetyTraining,
            String safetyGroupCode, String description, boolean active, int version) {
    }

    public record SessionInput(UUID courseId, UUID legalEntityId, String code, String title, String deliveryMode,
            String provider, UUID trainerEmploymentId, String trainerName, String locationText, LocalDate startDate,
            LocalDate endDate, BigDecimal totalHours, Integer capacity, BigDecimal costAmount, String currencyCode,
            String enrolmentMode, BigDecimal minAttendancePct, Integer version) {
    }

    public record SessionView(UUID id, UUID courseId, String courseCode, String courseName, UUID legalEntityId,
            String code, String title, String deliveryMode, String provider, UUID trainerEmploymentId,
            String trainerName, String locationText, LocalDate startDate, LocalDate endDate, BigDecimal totalHours,
            Integer capacity, int enrolled, BigDecimal costAmount, String currencyCode, String enrolmentMode,
            BigDecimal minAttendancePct, String status, int version) {
    }

    public record EnrolmentView(UUID id, UUID sessionId, String sessionCode, String sessionTitle, UUID personId,
            UUID employmentId, String employeeNo, String employeeName, String source, String status,
            BigDecimal attendedHours, BigDecimal attendancePct, BigDecimal score, String resultCode,
            UUID certificateId, UUID trainingRecordId, String note, LocalDate startDate, LocalDate endDate,
            int version) {
    }

    public record AttendanceLine(UUID enrolmentId, LocalDate date, BigDecimal hours, Boolean present) {
    }

    public record ResultLine(UUID enrolmentId, String resultCode, BigDecimal score, String note) {
    }

    public record Completed(SessionView session, int passed, int failed, int certificates) {
    }

    private final HrDb db;
    private final EmployeeAccess access;
    private final SelfServiceScope self;
    private final WorkflowService workflow;
    private final TrainingCertificates certificates;
    private final BusinessClock clock;

    public TrainingService(HrDb db, EmployeeAccess access, SelfServiceScope self, WorkflowService workflow,
            TrainingCertificates certificates, BusinessClock clock) {
        this.db = db;
        this.access = access;
        this.self = self;
        this.workflow = workflow;
        this.certificates = certificates;
        this.clock = clock;
    }

    // ================================================================================================ courses

    @HrTransactional(readOnly = true)
    public List<CourseView> courses(Boolean activeOnly) {
        return db.jdbc().sql("""
                        select * from hr.training_course where tenant_id = :t
                           and (cast(:a as boolean) is null or not cast(:a as boolean) or is_active) order by code""")
                .param("t", tenant()).param("a", activeOnly).query((rs, n) -> course(rs)).list();
    }

    @HrTransactional(readOnly = true)
    public CourseView course(UUID id) {
        return db.jdbc().sql("select * from hr.training_course where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> course(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Training course", id));
    }

    @HrTransactional
    public CourseView createCourse(CourseInput in) {
        CourseInput v = validated(in);
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into hr.training_course (tenant_id, id, code, name, category, delivery_mode,
                                   provider, duration_hours, default_cost_amount, currency_code, validity_months,
                                   issues_certificate, certificate_type_code, is_safety_training, safety_group_code,
                                   description, is_active, created_by)
                            values (:t, :id, :code, :name, :cat, :mode, :prov, :hours, :cost, :cur, :valid, :cert,
                                    :certType, :safety, :group, :d, :a, :actor)""")
                    .param("t", tenant()).param("id", id).param("code", v.code()).params(courseParams(v)).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("duplicate-code", "Course code " + v.code() + " already exists");
        }
        return course(id);
    }

    @HrTransactional
    public CourseView updateCourse(UUID id, CourseInput in) {
        CourseView c = course(id);
        CourseInput v = validated(new CourseInput(c.code(), in.name(), in.category(), in.deliveryMode(),
                in.provider(), in.durationHours(), in.defaultCostAmount(), in.currencyCode(), in.validityMonths(),
                in.issuesCertificate(), in.certificateTypeCode(), in.safetyTraining(), in.safetyGroupCode(),
                in.description(), in.active(), in.version()));
        int n = db.jdbc().sql("""
                        update hr.training_course set name = :name, category = :cat, delivery_mode = :mode,
                               provider = :prov, duration_hours = :hours, default_cost_amount = :cost,
                               currency_code = :cur, validity_months = :valid, issues_certificate = :cert,
                               certificate_type_code = :certType, is_safety_training = :safety,
                               safety_group_code = :group, description = :d, is_active = :a, updated_by = :actor,
                               version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .params(courseParams(v)).param("t", tenant()).param("id", id)
                .param("v", in.version() == null ? -1 : in.version()).update();
        if (n == 0) {
            throw stale();
        }
        return course(id);
    }

    private Map<String, Object> courseParams(CourseInput v) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("name", v.name());
        p.put("cat", v.category());
        p.put("mode", v.deliveryMode());
        p.put("prov", v.provider());
        p.put("hours", v.durationHours());
        p.put("cost", v.defaultCostAmount());
        p.put("cur", v.currencyCode());
        p.put("valid", v.validityMonths());
        p.put("cert", Boolean.TRUE.equals(v.issuesCertificate()));
        p.put("certType", v.certificateTypeCode());
        p.put("safety", Boolean.TRUE.equals(v.safetyTraining()));
        p.put("group", v.safetyGroupCode());
        p.put("d", v.description());
        p.put("a", v.active() == null || v.active());
        p.put("actor", actor());
        return p;
    }

    private CourseInput validated(CourseInput in) {
        String code = trim(in.code());
        String name = trim(in.name());
        if (code == null || name == null) {
            throw ApiException.unprocessable("required", "Code and name are required");
        }
        String mode = mode(in.deliveryMode());
        if (in.validityMonths() != null && in.validityMonths() <= 0) {
            throw ApiException.unprocessable("invalid-validity", "The validity is a positive number of months");
        }
        if (in.defaultCostAmount() != null && in.defaultCostAmount().signum() < 0) {
            throw ApiException.unprocessable("invalid-amount", "The cost is not negative");
        }
        if (Boolean.TRUE.equals(in.issuesCertificate()) && trim(in.certificateTypeCode()) == null) {
            throw ApiException.unprocessable("certificate-type-required",
                    "A course that issues a certificate names the certificate type");
        }
        return new CourseInput(code, name, trim(in.category()), mode, trim(in.provider()), in.durationHours(),
                in.defaultCostAmount(), currency(in.currencyCode()), in.validityMonths(), in.issuesCertificate(),
                certificates.certificateType(trim(in.certificateTypeCode())), in.safetyTraining(),
                trim(in.safetyGroupCode()),
                trim(in.description()), in.active(), in.version());
    }

    private static CourseView course(ResultSet rs) throws SQLException {
        return new CourseView(rs.getObject("id", UUID.class), rs.getString("code"), rs.getString("name"),
                rs.getString("category"), rs.getString("delivery_mode"), rs.getString("provider"),
                rs.getBigDecimal("duration_hours"), rs.getBigDecimal("default_cost_amount"),
                rs.getString("currency_code"), (Integer) rs.getObject("validity_months"),
                rs.getBoolean("issues_certificate"), rs.getString("certificate_type_code"),
                rs.getBoolean("is_safety_training"), rs.getString("safety_group_code"), rs.getString("description"),
                rs.getBoolean("is_active"), rs.getInt("version"));
    }

    // ================================================================================================ sessions

    static final String SESSION_SELECT = """
            select s.*, c.code as course_code, c.name as course_name,
                   (select count(*) from hr.training_enrolment x where x.tenant_id = s.tenant_id
                       and x.session_id = s.id and x.status in ('ENROLLED','COMPLETED','FAILED')) as enrolled
              from hr.training_session s
              join hr.training_course c on c.tenant_id = s.tenant_id and c.id = s.course_id
            """;

    @HrTransactional(readOnly = true)
    public List<SessionView> sessions(String status, LocalDate from, LocalDate to) {
        return db.jdbc().sql(SESSION_SELECT + """
                         where s.tenant_id = :t and (cast(:st as text) is null or s.status = :st)
                           and (cast(:from as date) is null or s.end_date >= :from)
                           and (cast(:to as date) is null or s.start_date <= :to)
                         order by s.start_date desc, s.code""")
                .param("t", tenant()).param("st", status).param("from", from).param("to", to)
                .query((rs, n) -> session(rs)).list();
    }

    @HrTransactional(readOnly = true)
    public SessionView session(UUID id) {
        return db.jdbc().sql(SESSION_SELECT + " where s.tenant_id = :t and s.id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> session(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Training session", id));
    }

    @HrTransactional
    public SessionView createSession(SessionInput in) {
        SessionInput v = validated(in);
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into hr.training_session (tenant_id, id, course_id, legal_entity_id, code, title,
                                   delivery_mode, provider, trainer_employment_id, trainer_name, location_text,
                                   start_date, end_date, total_hours, capacity, cost_amount, currency_code,
                                   enrolment_mode, min_attendance_pct, created_by)
                            values (:t, :id, :course, :le, :code, :title, :mode, :prov, :trainer, :tname, :loc,
                                    :start, :end, :hours, :cap, :cost, :cur, :emode, :minpct, :actor)""")
                    .param("t", tenant()).param("id", id).param("course", v.courseId()).param("code", v.code())
                    .params(sessionParams(v)).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("duplicate-code", "Class code " + v.code() + " already exists");
        }
        return session(id);
    }

    @HrTransactional
    public SessionView updateSession(UUID id, SessionInput in) {
        SessionView s = session(id);
        if (!List.of("PLANNED", "OPEN").contains(s.status())) {
            throw ApiException.conflict("session-locked", "A class in progress or closed cannot change");
        }
        SessionInput v = validated(new SessionInput(s.courseId(), in.legalEntityId(), s.code(), in.title(),
                in.deliveryMode(), in.provider(), in.trainerEmploymentId(), in.trainerName(), in.locationText(),
                in.startDate(), in.endDate(), in.totalHours(), in.capacity(), in.costAmount(), in.currencyCode(),
                in.enrolmentMode(), in.minAttendancePct(), in.version()));
        if (v.capacity() != null && v.capacity() < s.enrolled()) {
            throw ApiException.unprocessable("capacity-below-enrolled", s.enrolled() + " employees are enrolled");
        }
        int n = db.jdbc().sql("""
                        update hr.training_session set legal_entity_id = :le, title = :title, delivery_mode = :mode,
                               provider = :prov, trainer_employment_id = :trainer, trainer_name = :tname,
                               location_text = :loc, start_date = :start, end_date = :end, total_hours = :hours,
                               capacity = :cap, cost_amount = :cost, currency_code = :cur, enrolment_mode = :emode,
                               min_attendance_pct = :minpct, updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id and version = :v""")
                .params(sessionParams(v)).param("t", tenant()).param("id", id)
                .param("v", in.version() == null ? -1 : in.version()).update();
        if (n == 0) {
            throw stale();
        }
        return session(id);
    }

    private Map<String, Object> sessionParams(SessionInput v) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("le", v.legalEntityId());
        p.put("title", v.title());
        p.put("mode", v.deliveryMode());
        p.put("prov", v.provider());
        p.put("trainer", v.trainerEmploymentId());
        p.put("tname", v.trainerName());
        p.put("loc", v.locationText());
        p.put("start", v.startDate());
        p.put("end", v.endDate());
        p.put("hours", v.totalHours());
        p.put("cap", v.capacity());
        p.put("cost", v.costAmount());
        p.put("cur", v.currencyCode());
        p.put("emode", v.enrolmentMode());
        p.put("minpct", v.minAttendancePct());
        p.put("actor", actor());
        return p;
    }

    private SessionInput validated(SessionInput in) {
        if (in.courseId() == null) {
            throw ApiException.unprocessable("course-required", "Choose the course");
        }
        CourseView c = course(in.courseId());
        String code = trim(in.code());
        if (code == null) {
            throw ApiException.unprocessable("required", "The class code is required");
        }
        if (in.startDate() == null || in.endDate() == null || in.endDate().isBefore(in.startDate())) {
            throw ApiException.unprocessable("invalid-period", "The class starts on or before it ends");
        }
        BigDecimal hours = in.totalHours() != null ? in.totalHours() : c.durationHours();
        if (hours == null || hours.signum() <= 0) {
            throw ApiException.unprocessable("invalid-hours", "The class has a positive number of hours");
        }
        if (in.capacity() != null && in.capacity() <= 0) {
            throw ApiException.unprocessable("invalid-capacity", "The capacity is positive");
        }
        if (in.costAmount() != null && in.costAmount().signum() < 0) {
            throw ApiException.unprocessable("invalid-amount", "The cost is not negative");
        }
        String emode = in.enrolmentMode() == null ? "NOMINATION" : in.enrolmentMode().toUpperCase(Locale.ROOT);
        if (!List.of("NOMINATION", "SELF_SERVICE", "BOTH").contains(emode)) {
            throw ApiException.unprocessable("invalid-enrolment-mode", "NOMINATION, SELF_SERVICE or BOTH");
        }
        BigDecimal minPct = in.minAttendancePct() == null ? BigDecimal.valueOf(80) : in.minAttendancePct();
        if (minPct.signum() < 0 || minPct.compareTo(BigDecimal.valueOf(100)) > 0) {
            throw ApiException.unprocessable("invalid-attendance-pct", "The minimum attendance lies in 0..100 %");
        }
        if (in.trainerEmploymentId() != null) {
            access.require(PeoplePermissions.TRAINING_VIEW, in.trainerEmploymentId(), clock.today());
        }
        String title = trim(in.title()) == null ? c.name() : trim(in.title());
        return new SessionInput(c.id(), in.legalEntityId(), code, title,
                in.deliveryMode() == null ? c.deliveryMode() : mode(in.deliveryMode()),
                trim(in.provider()) == null ? c.provider() : trim(in.provider()), in.trainerEmploymentId(),
                trim(in.trainerName()), trim(in.locationText()), in.startDate(), in.endDate(), hours, in.capacity(),
                in.costAmount() != null ? in.costAmount() : c.defaultCostAmount(),
                in.currencyCode() == null ? c.currencyCode() : currency(in.currencyCode()), emode, minPct,
                in.version());
    }

    /** Moves a class: OPEN (enrolment opens), IN_PROGRESS, CANCELLED (live enrolments cancelled). */
    @HrTransactional
    public SessionView setStatus(UUID id, String target, Integer version) {
        SessionView s = session(id);
        if (version == null || version != s.version()) {
            throw stale();
        }
        String to = target == null ? "" : target.toUpperCase(Locale.ROOT);
        boolean ok = switch (to) {
            case "OPEN" -> "PLANNED".equals(s.status());
            case "IN_PROGRESS" -> List.of("PLANNED", "OPEN").contains(s.status());
            case "CANCELLED" -> List.of("PLANNED", "OPEN", "IN_PROGRESS").contains(s.status());
            default -> false;
        };
        if (!ok) {
            throw ApiException.conflict("invalid-status-transition", "A " + s.status() + " class cannot become " + to
                    + (to.equals("COMPLETED") ? " (complete it with its results)" : ""));
        }
        if ("CANCELLED".equals(to)) {
            for (UUID e : db.jdbc().sql("""
                            select id from hr.training_enrolment where tenant_id = :t and session_id = :s
                               and status in ('PENDING_APPROVAL','ENROLLED')""")
                    .param("t", tenant()).param("s", id).query(UUID.class).list()) {
                setEnrolmentStatus(e, "CANCELLED", "Class cancelled");
            }
        }
        db.jdbc().sql("""
                        update hr.training_session set status = :st, updated_by = :actor, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("st", to).param("actor", actor()).param("t", tenant()).param("id", id).update();
        return session(id);
    }

    private static SessionView session(ResultSet rs) throws SQLException {
        return new SessionView(rs.getObject("id", UUID.class), rs.getObject("course_id", UUID.class),
                rs.getString("course_code"), rs.getString("course_name"), rs.getObject("legal_entity_id", UUID.class),
                rs.getString("code"), rs.getString("title"), rs.getString("delivery_mode"), rs.getString("provider"),
                rs.getObject("trainer_employment_id", UUID.class), rs.getString("trainer_name"),
                rs.getString("location_text"), rs.getObject("start_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class), rs.getBigDecimal("total_hours"),
                (Integer) rs.getObject("capacity"), rs.getInt("enrolled"), rs.getBigDecimal("cost_amount"),
                rs.getString("currency_code"), rs.getString("enrolment_mode"),
                rs.getBigDecimal("min_attendance_pct"), rs.getString("status"), rs.getInt("version"));
    }

    // ================================================================================================ enrolments

    static final String ENROLMENT_SELECT = """
            select x.*, s.code as session_code, s.title as session_title, s.start_date, s.end_date,
                   e.employee_no, p.full_name
              from hr.training_enrolment x
              join hr.training_session s on s.tenant_id = x.tenant_id and s.id = x.session_id
              join hr.employment e on e.tenant_id = x.tenant_id and e.id = x.employment_id
              join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id
            """;

    @HrTransactional(readOnly = true)
    public List<EnrolmentView> enrolments(UUID sessionId) {
        session(sessionId);
        LocalDate today = clock.today();
        return db.jdbc().sql(ENROLMENT_SELECT + " where x.tenant_id = :t and x.session_id = :s order by e.employee_no")
                .param("t", tenant()).param("s", sessionId).query((rs, n) -> enrolment(rs)).list().stream()
                .filter(x -> access.can(PeoplePermissions.TRAINING_VIEW, x.employmentId(), today)).toList();
    }

    /** Training history of an employment (enrolments of every status). */
    @HrTransactional(readOnly = true)
    public List<EnrolmentView> ofEmployment(UUID employmentId) {
        access.require(PeoplePermissions.TRAINING_VIEW, employmentId, clock.today());
        return db.jdbc().sql(ENROLMENT_SELECT + " where x.tenant_id = :t and x.employment_id = :e order by s.start_date desc")
                .param("t", tenant()).param("e", employmentId).query((rs, n) -> enrolment(rs)).list();
    }

    /** HR / manager nominates employees: enrolled at once, within the capacity. */
    @HrTransactional
    public List<EnrolmentView> nominate(UUID sessionId, List<UUID> employmentIds) {
        SessionView s = session(sessionId);
        if (!List.of("PLANNED", "OPEN").contains(s.status())) {
            throw ApiException.conflict("enrolment-closed", "Enrolment is closed for this class");
        }
        if ("SELF_SERVICE".equals(s.enrolmentMode())) {
            throw ApiException.unprocessable("nomination-not-allowed", "This class takes self-enrolments only");
        }
        List<UUID> ids = employmentIds == null ? List.of() : employmentIds.stream().distinct().toList();
        LocalDate today = clock.today();
        int free = s.capacity() == null ? Integer.MAX_VALUE : s.capacity() - s.enrolled();
        if (ids.size() > free) {
            throw ApiException.unprocessable("session-full", "Only " + free + " seat(s) left in the class");
        }
        for (UUID e : ids) {
            access.require(PeoplePermissions.TRAINING_UPDATE, e, today);
            insertEnrolment(s, e, "NOMINATED", "ENROLLED");
        }
        return enrolments(sessionId);
    }

    /** Self-enrolment (ESS): OPEN self-service class; approved by the line manager. */
    @HrTransactional
    public EnrolmentView selfEnrol(UUID sessionId, String note) {
        SessionView s = session(sessionId);
        if (!"OPEN".equals(s.status()) || "NOMINATION".equals(s.enrolmentMode())) {
            throw ApiException.conflict("enrolment-closed", "This class is not open for self-enrolment");
        }
        SelfServiceScope.Self me = self.require(PeoplePermissions.ESS_REQUEST);
        UUID employment = me.employmentIds().getFirst();
        if (s.capacity() != null && s.enrolled() >= s.capacity()) {
            throw ApiException.unprocessable("session-full", "The class is full");
        }
        UUID id = insertEnrolment(s, employment, "SELF", "PENDING_APPROVAL");
        if (note != null) {
            db.jdbc().sql("update hr.training_enrolment set note = :n where tenant_id = :t and id = :id")
                    .param("n", trim(note)).param("t", tenant()).param("id", id).update();
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("sessionCode", s.code());
        summary.put("courseName", s.courseName());
        summary.put("startDate", s.startDate().toString());
        ApprovalSubjects.ofEmployment(db, summary, employment);
        UUID[] org = org(employment);
        workflow.start(new StartRequest(TrainingCatalogues.PROCESS_ENROLMENT, TrainingCatalogues.SUBJECT_TYPE, id, 0,
                "training-enrolment:" + id, null, me.personId(), org[0], org[1], org[2], null, summary, Map.of(),
                Map.of()));
        return enrolment(id);
    }

    /** Workflow outcome of a self-enrolment: ENROLLED when approved (and a seat is left), else REJECTED. */
    @HrTransactional
    public Map<String, Object> applyEnrolmentOutcome(UUID id, String outcome) {
        EnrolmentView x = enrolment(id);
        if (!"PENDING_APPROVAL".equals(x.status())) {
            return Map.of("status", x.status(), "ignored", true);
        }
        if ("APPROVED".equals(outcome)) {
            SessionView s = session(x.sessionId());
            if (!List.of("PLANNED", "OPEN").contains(s.status())
                    || (s.capacity() != null && s.enrolled() >= s.capacity())) {
                setEnrolmentStatus(id, "REJECTED", "Approved, but the class is full or closed");
                return Map.of("status", "REJECTED", "reason", "session-full-or-closed");
            }
            setEnrolmentStatus(id, "ENROLLED", null);
            return Map.of("status", "ENROLLED");
        }
        String status = "REJECTED".equals(outcome) ? "REJECTED" : "WITHDRAWN";
        setEnrolmentStatus(id, status, null);
        return Map.of("status", status);
    }

    /** The employee (ESS) or HR withdraws an enrolment before the class starts. */
    @HrTransactional
    public EnrolmentView withdraw(UUID id, boolean asEmployee) {
        EnrolmentView x = enrolment(id);
        if (asEmployee) {
            if (!self.require(PeoplePermissions.ESS_REQUEST).employmentIds().contains(x.employmentId())) {
                throw ApiException.notFound("Enrolment", id);
            }
        } else {
            access.require(PeoplePermissions.TRAINING_UPDATE, x.employmentId(), clock.today());
        }
        SessionView s = session(x.sessionId());
        if (!LIVE.contains(x.status()) || !List.of("PLANNED", "OPEN").contains(s.status())) {
            throw ApiException.conflict("withdraw-not-allowed", "Only a live enrolment of a class not yet started "
                    + "can be withdrawn");
        }
        setEnrolmentStatus(id, "WITHDRAWN", null);
        return enrolment(id);
    }

    private UUID insertEnrolment(SessionView s, UUID employmentId, String source, String status) {
        UUID person = db.jdbc().sql("""
                        select person_id from hr.employment where tenant_id = :t and id = :e
                           and status in ('ACTIVE','PRE_HIRE','SUSPENDED')""")
                .param("t", tenant()).param("e", employmentId).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.unprocessable("employment-not-active",
                        "Employment " + employmentId + " is not active"));
        UUID id = Ids.newId();
        try {
            db.jdbc().sql("""
                            insert into hr.training_enrolment (tenant_id, id, session_id, person_id, employment_id,
                                   source, status, created_by)
                            values (:t, :id, :s, :p, :e, :src, :st, :actor)""")
                    .param("t", tenant()).param("id", id).param("s", s.id()).param("p", person)
                    .param("e", employmentId).param("src", source).param("st", status).param("actor", actor())
                    .update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("already-enrolled", "The employee is already enrolled in " + s.code());
        }
        return id;
    }

    private void setEnrolmentStatus(UUID id, String status, String note) {
        db.jdbc().sql("""
                        update hr.training_enrolment set status = :st, note = coalesce(:n, note), updated_by = :actor,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("st", status).param("n", note).param("actor", actor()).param("t", tenant()).param("id", id)
                .update();
    }

    EnrolmentView enrolment(UUID id) {
        return db.jdbc().sql(ENROLMENT_SELECT + " where x.tenant_id = :t and x.id = :id")
                .param("t", tenant()).param("id", id).query((rs, n) -> enrolment(rs)).optional()
                .orElseThrow(() -> ApiException.notFound("Enrolment", id));
    }

    private static EnrolmentView enrolment(ResultSet rs) throws SQLException {
        return new EnrolmentView(rs.getObject("id", UUID.class), rs.getObject("session_id", UUID.class),
                rs.getString("session_code"), rs.getString("session_title"), rs.getObject("person_id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getString("employee_no"), rs.getString("full_name"),
                rs.getString("source"), rs.getString("status"), rs.getBigDecimal("attended_hours"),
                rs.getBigDecimal("attendance_pct"), rs.getBigDecimal("score"), rs.getString("result_code"),
                rs.getObject("certificate_id", UUID.class), rs.getObject("training_record_id", UUID.class),
                rs.getString("note"), rs.getObject("start_date", LocalDate.class),
                rs.getObject("end_date", LocalDate.class), rs.getInt("version"));
    }

    // ================================================================================================ attendance

    /** Records attendance per class day (upsert); attended hours and % are recomputed per enrolment. */
    @HrTransactional
    public List<EnrolmentView> recordAttendance(UUID sessionId, List<AttendanceLine> lines) {
        SessionView s = session(sessionId);
        if (!List.of("OPEN", "IN_PROGRESS").contains(s.status())) {
            throw ApiException.conflict("session-not-running", "Attendance is recorded while the class runs");
        }
        for (AttendanceLine l : lines == null ? List.<AttendanceLine>of() : lines) {
            EnrolmentView x = enrolment(l.enrolmentId());
            if (!x.sessionId().equals(sessionId) || !"ENROLLED".equals(x.status())) {
                throw ApiException.unprocessable("invalid-enrolment", "Enrolment " + l.enrolmentId()
                        + " is not an active enrolment of this class");
            }
            if (l.date() == null || l.date().isBefore(s.startDate()) || l.date().isAfter(s.endDate())) {
                throw ApiException.unprocessable("invalid-date", "The attendance date lies within the class dates");
            }
            boolean present = l.present() == null || l.present();
            BigDecimal hours = present ? (l.hours() == null ? BigDecimal.ZERO : l.hours()) : BigDecimal.ZERO;
            if (hours.signum() < 0 || hours.compareTo(BigDecimal.valueOf(24)) > 0) {
                throw ApiException.unprocessable("invalid-hours", "Hours lie in 0..24");
            }
            db.jdbc().sql("""
                            insert into hr.training_attendance (tenant_id, id, enrolment_id, attendance_date, hours,
                                   present, created_by)
                            values (:t, :id, :x, :d, :h, :p, :actor)
                            on conflict (tenant_id, enrolment_id, attendance_date)
                            do update set hours = excluded.hours, present = excluded.present,
                                          updated_by = excluded.created_by""")
                    .param("t", tenant()).param("id", Ids.newId()).param("x", l.enrolmentId()).param("d", l.date())
                    .param("h", hours).param("p", present).param("actor", actor()).update();
            BigDecimal attended = db.jdbc().sql("""
                            select coalesce(sum(hours), 0) from hr.training_attendance
                             where tenant_id = :t and enrolment_id = :x and present""")
                    .param("t", tenant()).param("x", l.enrolmentId()).query(BigDecimal.class).single();
            db.jdbc().sql("""
                            update hr.training_enrolment set attended_hours = :h, attendance_pct = :pct,
                                   updated_by = :actor, version = version + 1 where tenant_id = :t and id = :x""")
                    .param("h", attended).param("pct", TrainingRules.attendancePct(attended, s.totalHours()))
                    .param("actor", actor()).param("t", tenant()).param("x", l.enrolmentId()).update();
        }
        return enrolments(sessionId);
    }

    /** Records results (PASS / FAIL, score) before completion; results may be changed until the class completes. */
    @HrTransactional
    public List<EnrolmentView> recordResults(UUID sessionId, List<ResultLine> lines) {
        SessionView s = session(sessionId);
        if (!List.of("OPEN", "IN_PROGRESS").contains(s.status())) {
            throw ApiException.conflict("session-not-running", "Results are recorded while the class runs");
        }
        for (ResultLine l : lines == null ? List.<ResultLine>of() : lines) {
            EnrolmentView x = enrolment(l.enrolmentId());
            if (!x.sessionId().equals(sessionId) || !"ENROLLED".equals(x.status())) {
                throw ApiException.unprocessable("invalid-enrolment", "Enrolment " + l.enrolmentId()
                        + " is not an active enrolment of this class");
            }
            String r = l.resultCode() == null ? null : l.resultCode().toUpperCase(Locale.ROOT);
            if (r != null && !List.of("PASS", "FAIL").contains(r)) {
                throw ApiException.unprocessable("invalid-result", "The result is PASS or FAIL");
            }
            db.jdbc().sql("""
                            update hr.training_enrolment set result_code = :r, score = :s, note = coalesce(:n, note),
                                   updated_by = :actor, version = version + 1 where tenant_id = :t and id = :x""")
                    .param("r", r).param("s", l.score()).param("n", trim(l.note())).param("actor", actor())
                    .param("t", tenant()).param("x", l.enrolmentId()).update();
        }
        return enrolments(sessionId);
    }

    /**
     * Completes the class: every ENROLLED enrolment becomes COMPLETED (result PASS, explicit or by attendance) or
     * FAILED; a passed one gets a training record (valid until end + course validity) and, when the course issues
     * one, a certificate.
     */
    @HrTransactional
    public Completed complete(UUID sessionId, Integer version) {
        SessionView s = session(sessionId);
        if (version == null || version != s.version()) {
            throw stale();
        }
        if (!List.of("OPEN", "IN_PROGRESS").contains(s.status())) {
            throw ApiException.conflict("invalid-status-transition", "Only a running class can be completed");
        }
        CourseView c = course(s.courseId());
        LocalDate validUntil = c.validityMonths() == null ? null
                : s.endDate().plusMonths(c.validityMonths()).minusDays(1);
        int passed = 0;
        int failed = 0;
        int certs = 0;
        for (EnrolmentView x : db.jdbc().sql(ENROLMENT_SELECT + """
                         where x.tenant_id = :t and x.session_id = :s and x.status = 'ENROLLED'""")
                .param("t", tenant()).param("s", sessionId).query((rs, n) -> enrolment(rs)).list()) {
            BigDecimal pct = x.attendancePct() == null ? BigDecimal.ZERO : x.attendancePct();
            String result = x.resultCode() != null ? x.resultCode()
                    : TrainingRules.defaultResult(pct, s.minAttendancePct());
            UUID record = null;
            UUID cert = null;
            if ("PASS".equals(result)) {
                passed++;
                if (c.issuesCertificate()) {
                    cert = certificates.issue(x.personId(), c.certificateTypeCode(), c.name(),
                            s.provider() == null ? s.trainerName() : s.provider(), s.endDate(), validUntil,
                            c.safetyTraining());
                    certs++;
                }
                record = Ids.newId();
                db.jdbc().sql("""
                                insert into hr.training_record (tenant_id, id, person_id, employment_id, course_code,
                                       course_name, provider, start_date, end_date, hours_qty, result_code,
                                       certificate_id, cost_amount, course_id, enrolment_id, valid_until, created_by)
                                values (:t, :id, :p, :e, :cc, :cn, :prov, :start, :end, :h, 'PASS', :cert, :cost,
                                        :course, :x, :valid, :actor)""")
                        .param("t", tenant()).param("id", record).param("p", x.personId()).param("e", x.employmentId())
                        .param("cc", c.code()).param("cn", c.name()).param("prov", s.provider())
                        .param("start", s.startDate()).param("end", s.endDate()).param("h", x.attendedHours())
                        .param("cert", cert).param("cost", perHead(s)).param("course", c.id()).param("x", x.id())
                        .param("valid", validUntil).param("actor", actor()).update();
            } else {
                failed++;
            }
            db.jdbc().sql("""
                            update hr.training_enrolment set status = :st, result_code = :r, certificate_id = :cert,
                                   training_record_id = :rec, completed_at = now(), updated_by = :actor,
                                   version = version + 1 where tenant_id = :t and id = :x""")
                    .param("st", "PASS".equals(result) ? "COMPLETED" : "FAILED").param("r", result)
                    .param("cert", cert).param("rec", record).param("actor", actor()).param("t", tenant())
                    .param("x", x.id()).update();
        }
        db.jdbc().sql("""
                        update hr.training_session set status = 'COMPLETED', completed_at = now(), updated_by = :actor,
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("actor", actor()).param("t", tenant()).param("id", sessionId).update();
        // ATT-P2C-09 (decision-log §21): people.TrainingAttendanceRecorded (OUT-31, BR-PPL-103 P3) is not published in
        // P2; training hours in working time are recorded in T&A as a business trip with purpose "training"
        // (BR-ATT-070) or a timesheet adjustment. Backlog P3 ATT-BL-TRAINING-ATTENDANCE.
        return new Completed(session(sessionId), passed, failed, certs);
    }

    /** Cost of the class per enrolled participant (training record, training bond default). */
    BigDecimal perHead(SessionView s) {
        if (s.costAmount() == null || s.enrolled() == 0) {
            return s.costAmount();
        }
        return s.costAmount().divide(BigDecimal.valueOf(s.enrolled()), TrainingRules.minorUnits(s.currencyCode()),
                java.math.RoundingMode.HALF_UP);
    }

    // ================================================================================================ ESS

    /** Classes open for self-enrolment, with the caller's own enrolment status. */
    @HrTransactional(readOnly = true)
    public List<Map<String, Object>> openForMe() {
        List<UUID> mine = self.require(PeoplePermissions.ESS_VIEW).employmentIds();
        return db.jdbc().sql(SESSION_SELECT + """
                         where s.tenant_id = :t and s.status = 'OPEN' and s.enrolment_mode <> 'NOMINATION'
                         order by s.start_date""")
                .param("t", tenant()).query((rs, n) -> session(rs)).list().stream().map(s -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("session", s);
                    m.put("myStatus", db.jdbc().sql("""
                                    select status from hr.training_enrolment where tenant_id = :t and session_id = :s
                                       and employment_id in (:e) and status not in ('WITHDRAWN','CANCELLED')
                                     order by created_at desc limit 1""")
                            .param("t", tenant()).param("s", s.id()).param("e", mine).query(String.class).optional()
                            .orElse(null));
                    return m;
                }).toList();
    }

    @HrTransactional(readOnly = true)
    public List<EnrolmentView> myEnrolments() {
        List<UUID> mine = self.require(PeoplePermissions.ESS_VIEW).employmentIds();
        return db.jdbc().sql(ENROLMENT_SELECT + " where x.tenant_id = :t and x.employment_id in (:e) order by s.start_date desc")
                .param("t", tenant()).param("e", mine).query((rs, n) -> enrolment(rs)).list();
    }

    // ================================================================================================ helpers

    private UUID[] org(UUID employmentId) {
        return db.jdbc().sql("select e.legal_entity_id, pa.org_unit_id, pa.location_id from "
                        + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + " where e.tenant_id = :t and e.id = :e")
                .param("t", tenant()).param("e", employmentId).param("asOf", clock.today())
                .query((rs, n) -> new UUID[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class)}).optional().orElse(new UUID[3]);
    }

    static String mode(String m) {
        String mode = m == null ? "INTERNAL" : m.toUpperCase(Locale.ROOT);
        if (!List.of("INTERNAL", "EXTERNAL").contains(mode)) {
            throw ApiException.unprocessable("invalid-delivery-mode", "INTERNAL or EXTERNAL");
        }
        return mode;
    }

    static String currency(String c) {
        String cur = c == null ? "VND" : c.toUpperCase(Locale.ROOT);
        if (!cur.matches("^[A-Z]{3}$")) {
            throw ApiException.unprocessable("invalid-currency", "A currency is an ISO 4217 code");
        }
        return cur;
    }

    static ApiException stale() {
        return ApiException.conflict("stale-version", "The record was changed by someone else; reload it");
    }

    static String trim(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    static Instant instant(ResultSet rs, String col) throws SQLException {
        OffsetDateTime t = rs.getObject(col, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }

    static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    static UUID actor() {
        return TenantContext.current().userAccountId();
    }
}
