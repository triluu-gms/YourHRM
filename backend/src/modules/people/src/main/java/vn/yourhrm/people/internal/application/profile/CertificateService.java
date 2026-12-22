package vn.yourhrm.people.internal.application.profile;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.JobCatalogue;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Audience;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.people.api.CertificateChanged;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.person.PersonSupport;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;

/**
 * Certificates and practising licences (BR-PPL-019 full scope, Dev2 ppl-p2; {@code hr.certificate}): type (Core code
 * list {@code CERTIFICATE_TYPE}), issuer, number, issue / expiry date, scan, and the OSH training flag. The full
 * education history stays in {@code hr.education_qualification} ({@code QualificationService}: level, institution,
 * field of study, graduation year, diploma scan).
 *
 * <ul>
 *   <li>Expiry: the daily job marks ACTIVE certificates past their expiry EXPIRED and alerts HR in scope and the
 *       employee {@code hr.certificate_expiry_alert_days} days before (default 30), once per certificate and day.</li>
 *   <li>OSH flag: an employee whose current job title is hazardous (Core job catalogue) or who has an active
 *       HAZARDOUS_JOB special status needs a valid safety-training certificate; {@link #safetyStatus} tells whether
 *       it is required and whether a valid one exists, and {@link #safetyGaps} lists the employees without one.</li>
 * </ul>
 */
@Service
public class CertificateService {

    public record CertificateData(String certificateTypeCode, String name, String issuer, String certificateNo,
            LocalDate issueDate, LocalDate expiryDate, boolean safetyTraining) {
    }

    public record CertificateView(UUID id, UUID personId, String certificateTypeCode, String name, String issuer,
            String certificateNo, LocalDate issueDate, LocalDate expiryDate, boolean safetyTraining, String status,
            String source, UUID scanDocumentId, int version) {
    }

    /** OSH flag of an employee: required by the job, and whether a valid safety-training certificate exists. */
    public record SafetyStatus(UUID personId, boolean required, boolean valid, LocalDate validUntil,
            List<String> reasons) {
    }

    /** An employee who needs a safety-training certificate and has no valid one. */
    public record SafetyGap(UUID personId, UUID employmentId, String employeeNo, String fullName, UUID jobTitleId,
            List<String> reasons) {
    }

    public record Expiring(UUID id, UUID personId, String employeeNo, String fullName, String name,
            String certificateTypeCode, LocalDate expiryDate, long daysLeft, boolean safetyTraining) {
    }

    private final HrDb db;
    private final PersonSupport support;
    private final EmployeeAccess access;
    private final HrOutbox outbox;
    private final JobCatalogue jobs;
    private final Settings settings;
    private final Notifications notifications;

    public CertificateService(HrDb db, PersonSupport support, EmployeeAccess access, HrOutbox outbox,
            JobCatalogue jobs, Settings settings, Notifications notifications) {
        this.db = db;
        this.support = support;
        this.access = access;
        this.outbox = outbox;
        this.jobs = jobs;
        this.settings = settings;
        this.notifications = notifications;
    }

    @HrTransactional(readOnly = true)
    public List<CertificateView> list(UUID personId) {
        support.requirePerson(PeoplePermissions.EMPLOYEE_VIEW, personId);
        return rows(personId);
    }

    @HrTransactional(readOnly = true)
    public List<CertificateView> rows(UUID personId) {
        return db.jdbc().sql("""
                        select * from hr.certificate where tenant_id = :t and person_id = :p
                         order by (status = 'ACTIVE') desc, expiry_date nulls last, name""")
                .param("t", support.tenant()).param("p", personId).query((rs, n) -> view(rs)).list();
    }

    @HrTransactional
    public CertificateView add(UUID personId, CertificateData data) {
        support.requirePerson(PeoplePermissions.PERSON_UPDATE, personId);
        return addTrusted(personId, data, "APP");
    }

    /** Without a permission check: ESS request approved, training result (BR-PPL-100, source TRAINING). */
    @HrTransactional
    public CertificateView addTrusted(UUID personId, CertificateData data, String source) {
        support.lockPerson(personId);
        CertificateData v = validate(data);
        UUID id = Ids.newId();
        String status = v.expiryDate() != null && v.expiryDate().isBefore(support.today()) ? "EXPIRED" : "ACTIVE";
        db.jdbc().sql("""
                        insert into hr.certificate (tenant_id, id, person_id, certificate_type_code, name, issuer,
                               certificate_no, issue_date, expiry_date, is_safety_training, status, source,
                               created_by, updated_by)
                        values (:t, :id, :p, :type, :name, :issuer, :no, :issue, :expiry, :osh, :st, :src, :a, :a)""")
                .param("t", support.tenant()).param("id", id).param("p", personId)
                .param("type", v.certificateTypeCode()).param("name", v.name()).param("issuer", v.issuer())
                .param("no", v.certificateNo()).param("issue", v.issueDate()).param("expiry", v.expiryDate())
                .param("osh", v.safetyTraining()).param("st", status).param("src", source).param("a", support.actor())
                .update();
        CertificateView c = find(id);
        publish(c, CertificateChanged.ADDED);
        return c;
    }

    @HrTransactional
    public CertificateView change(UUID personId, UUID id, int version, CertificateData data) {
        support.requirePerson(PeoplePermissions.PERSON_UPDATE, personId);
        CertificateView current = owned(personId, id);
        if ("REVOKED".equals(current.status())) {
            throw ApiException.unprocessable("certificate-revoked", "A revoked certificate cannot be changed");
        }
        CertificateData v = validate(data);
        String status = v.expiryDate() != null && v.expiryDate().isBefore(support.today()) ? "EXPIRED" : "ACTIVE";
        int updated = db.jdbc().sql("""
                        update hr.certificate set certificate_type_code = :type, name = :name, issuer = :issuer,
                               certificate_no = :no, issue_date = :issue, expiry_date = :expiry,
                               is_safety_training = :osh, status = :st,
                               expiry_alert_sent_on = case when expiry_date is distinct from :expiry then null
                                                           else expiry_alert_sent_on end,
                               version = version + 1, updated_by = :a
                         where tenant_id = :t and id = :id and version = :v""")
                .param("type", v.certificateTypeCode()).param("name", v.name()).param("issuer", v.issuer())
                .param("no", v.certificateNo()).param("issue", v.issueDate()).param("expiry", v.expiryDate())
                .param("osh", v.safetyTraining()).param("st", status).param("a", support.actor())
                .param("t", support.tenant()).param("id", id).param("v", version).update();
        PersonSupport.requireUpdated(updated, "Certificate", id);
        CertificateView c = find(id);
        publish(c, CertificateChanged.CHANGED);
        return c;
    }

    @HrTransactional
    public CertificateView revoke(UUID personId, UUID id, int version) {
        support.requirePerson(PeoplePermissions.PERSON_UPDATE, personId);
        owned(personId, id);
        int updated = db.jdbc().sql("""
                        update hr.certificate set status = 'REVOKED', version = version + 1, updated_by = :a
                         where tenant_id = :t and id = :id and version = :v and status <> 'REVOKED'""")
                .param("a", support.actor()).param("t", support.tenant()).param("id", id).param("v", version).update();
        PersonSupport.requireUpdated(updated, "Certificate", id);
        CertificateView c = find(id);
        publish(c, CertificateChanged.REVOKED);
        return c;
    }

    @HrTransactional
    public void remove(UUID personId, UUID id) {
        support.requirePerson(PeoplePermissions.PERSON_UPDATE, personId);
        CertificateView c = owned(personId, id);
        db.jdbc().sql("delete from hr.certificate where tenant_id = :t and id = :id")
                .param("t", support.tenant()).param("id", id).update();
        publish(c, CertificateChanged.REMOVED);
    }

    @HrTransactional
    public CertificateView attachScan(UUID personId, UUID id, UUID documentId) {
        support.requirePerson(PeoplePermissions.PERSON_UPDATE, personId);
        owned(personId, id);
        support.requireDocument(documentId, ProfileKeys.DOC_CERTIFICATE_SCAN, ProfileKeys.OWNER_CERTIFICATE, id);
        db.jdbc().sql("""
                        update hr.certificate set document_id = :d, version = version + 1, updated_by = :a
                         where tenant_id = :t and id = :id""")
                .param("d", documentId).param("a", support.actor()).param("t", support.tenant()).param("id", id)
                .update();
        return find(id);
    }

    // ------------------------------------------------------------------------------------------------ OSH flag

    @HrTransactional(readOnly = true)
    public SafetyStatus safetyStatus(UUID personId) {
        support.requirePerson(PeoplePermissions.EMPLOYEE_VIEW, personId);
        LocalDate today = support.today();
        List<String> reasons = reasons(personId, today);
        LocalDate validUntil = null;
        boolean valid = false;
        for (CertificateView c : rows(personId)) {
            if (c.safetyTraining() && "ACTIVE".equals(c.status())
                    && (c.expiryDate() == null || !c.expiryDate().isBefore(today))) {
                valid = true;
                if (c.expiryDate() == null) {
                    validUntil = null;
                    break;
                }
                validUntil = validUntil == null || c.expiryDate().isAfter(validUntil) ? c.expiryDate() : validUntil;
            }
        }
        return new SafetyStatus(personId, !reasons.isEmpty(), valid, valid ? validUntil : null, reasons);
    }

    /** Employees in scope whose job needs OSH training and who have no valid safety-training certificate. */
    @HrTransactional(readOnly = true)
    public List<SafetyGap> safetyGaps(UUID legalEntityId) {
        LocalDate today = support.today();
        SqlFragment scope = access.scope(PeoplePermissions.EMPLOYEE_VIEW, today, "s");
        record Row(UUID personId, UUID employmentId, String employeeNo, String fullName, UUID jobTitleId,
                boolean hazardousStatus) {
        }
        List<Row> rows = db.jdbc().sql("select e.person_id, e.id, e.employee_no, p.full_name, pa.job_title_id, "
                        + "exists (select 1 from hr.special_status s where s.tenant_id = e.tenant_id "
                        + "and s.employment_id = e.id and s.status_type = 'HAZARDOUS_JOB' and s.status = 'ACTIVE' "
                        + "and s.valid_during @> cast(:asOf as date)) from " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN
                        + " join hr.person p on p.tenant_id = e.tenant_id and p.id = e.person_id"
                        + " where e.tenant_id = :t and e.status in ('ACTIVE','SUSPENDED')"
                        + " and (cast(:le as uuid) is null or e.legal_entity_id = :le) and " + scope.sql()
                        + " and not exists (select 1 from hr.certificate c where c.tenant_id = e.tenant_id"
                        + " and c.person_id = e.person_id and c.is_safety_training and c.status = 'ACTIVE'"
                        + " and (c.expiry_date is null or c.expiry_date >= cast(:asOf as date)))"
                        + " order by e.employee_no")
                .params(scope.params()).param("t", support.tenant()).param("le", legalEntityId).param("asOf", today)
                .query((rs, n) -> new Row(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getObject(5, UUID.class), rs.getBoolean(6)))
                .list();
        Set<UUID> titleIds = new java.util.HashSet<>();
        rows.forEach(r -> {
            if (r.jobTitleId() != null) {
                titleIds.add(r.jobTitleId());
            }
        });
        Map<UUID, JobCatalogue.JobTitle> titles = titleIds.isEmpty() ? Map.of() : jobs.jobTitles(titleIds);
        List<SafetyGap> out = new ArrayList<>();
        for (Row r : rows) {
            List<String> reasons = new ArrayList<>();
            JobCatalogue.JobTitle jt = r.jobTitleId() == null ? null : titles.get(r.jobTitleId());
            if (jt != null && jt.hazardous()) {
                reasons.add("HAZARDOUS_JOB_TITLE");
            }
            if (r.hazardousStatus()) {
                reasons.add("HAZARDOUS_JOB_STATUS");
            }
            if (!reasons.isEmpty()) {
                out.add(new SafetyGap(r.personId(), r.employmentId(), r.employeeNo(), r.fullName(), r.jobTitleId(),
                        reasons));
            }
        }
        return out;
    }

    private List<String> reasons(UUID personId, LocalDate today) {
        record Emp(UUID id, UUID jobTitleId) {
        }
        List<Emp> emps = db.jdbc().sql("select e.id, pa.job_title_id from " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN
                        + " where e.tenant_id = :t and e.person_id = :p and e.status in ('ACTIVE','SUSPENDED','PRE_HIRE')")
                .param("t", support.tenant()).param("p", personId).param("asOf", today)
                .query((rs, n) -> new Emp(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class))).list();
        List<String> reasons = new ArrayList<>();
        Set<UUID> ids = new java.util.HashSet<>();
        emps.forEach(e -> {
            if (e.jobTitleId() != null) {
                ids.add(e.jobTitleId());
            }
        });
        if (!ids.isEmpty() && jobs.jobTitles(ids).values().stream().anyMatch(JobCatalogue.JobTitle::hazardous)) {
            reasons.add("HAZARDOUS_JOB_TITLE");
        }
        boolean status = !emps.isEmpty() && db.jdbc().sql("""
                        select exists (select 1 from hr.special_status s where s.tenant_id = :t and s.employment_id in (:ids)
                                          and s.status_type = 'HAZARDOUS_JOB' and s.status = 'ACTIVE'
                                          and s.valid_during @> cast(:d as date))""")
                .param("t", support.tenant()).param("ids", emps.stream().map(Emp::id).toList()).param("d", today)
                .query(Boolean.class).single();
        if (status) {
            reasons.add("HAZARDOUS_JOB_STATUS");
        }
        return reasons;
    }

    // ------------------------------------------------------------------------------------------------ expiry

    /** Certificates of employees in scope expiring within {@code days} (default: the alert setting). */
    @HrTransactional(readOnly = true)
    public List<Expiring> expiring(Integer days) {
        LocalDate today = support.today();
        int window = days != null ? days
                : (int) settings.longValue(ProfileKeys.SETTING_CERT_ALERT_DAYS, Settings.Scope.tenant(), today);
        SqlFragment scope = access.scope(PeoplePermissions.EMPLOYEE_VIEW, today, "s");
        return db.jdbc().sql("""
                        select distinct on (c.id) c.id, c.person_id, e.employee_no, p.full_name, c.name,
                               c.certificate_type_code, c.expiry_date, c.is_safety_training
                          from hr.certificate c
                          join hr.person p on p.tenant_id = c.tenant_id and p.id = c.person_id
                          join """ + " " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + " " + """
                               on e.tenant_id = c.tenant_id and e.person_id = c.person_id
                               and e.status in ('ACTIVE','SUSPENDED','PRE_HIRE')
                         where c.tenant_id = :t and c.status = 'ACTIVE' and c.expiry_date is not null
                           and c.expiry_date <= cast(:until as date) and """ + " " + scope.sql() + " " + """
                         order by c.id, e.hire_date desc""")
                .params(scope.params()).param("t", support.tenant()).param("until", today.plusDays(window))
                .param("asOf", today)
                .query((rs, n) -> {
                    LocalDate exp = rs.getObject(7, LocalDate.class);
                    return new Expiring(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                            rs.getString(4), rs.getString(5), rs.getString(6), exp,
                            ChronoUnit.DAYS.between(today, exp), rs.getBoolean(8));
                })
                .list().stream().sorted(java.util.Comparator.comparing(Expiring::expiryDate)).toList();
    }

    /**
     * Daily job (tenant context bound): ACTIVE certificates past their expiry become EXPIRED
     * ({@code people.CertificateChanged} EXPIRED); certificates of live employees expiring within the alert window
     * alert HR in scope and the employee, once a day at most.
     *
     * @return alerts sent
     */
    @HrTransactional
    public int expiryJob(LocalDate today) {
        List<UUID> expired = db.jdbc().sql("""
                        update hr.certificate set status = 'EXPIRED', version = version + 1
                         where tenant_id = :t and status = 'ACTIVE' and expiry_date < cast(:d as date) returning id""")
                .param("t", support.tenant()).param("d", today).query(UUID.class).list();
        for (UUID id : expired) {
            publish(find(id), CertificateChanged.EXPIRED);
        }
        record Due(UUID id, UUID personId, String name, LocalDate expiry, UUID employmentId, UUID legalEntityId,
                String employeeNo) {
        }
        List<Due> due = db.jdbc().sql("""
                        select distinct on (c.id) c.id, c.person_id, c.name, c.expiry_date, e.id, e.legal_entity_id,
                               e.employee_no
                          from hr.certificate c
                          join hr.employment e on e.tenant_id = c.tenant_id and e.person_id = c.person_id
                               and e.status in ('ACTIVE','SUSPENDED')
                         where c.tenant_id = :t and c.status = 'ACTIVE' and c.expiry_date is not null
                           and c.expiry_date >= cast(:d as date)
                           and (c.expiry_alert_sent_on is null or c.expiry_alert_sent_on < cast(:d as date))
                         order by c.id, e.hire_date desc""")
                .param("t", support.tenant()).param("d", today)
                .query((rs, n) -> new Due(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getObject(4, LocalDate.class), rs.getObject(5, UUID.class), rs.getObject(6, UUID.class),
                        rs.getString(7)))
                .list();
        int sent = 0;
        for (Due d : due) {
            long window = settings.longValue(ProfileKeys.SETTING_CERT_ALERT_DAYS,
                    new Settings.Scope(d.legalEntityId(), null), today);
            long daysLeft = ChronoUnit.DAYS.between(today, d.expiry());
            if (daysLeft > window) {
                continue;
            }
            var target = access.target(d.employmentId(), today);
            List<Audience> audiences = new ArrayList<>();
            target.ifPresent(t -> audiences.add(Audience.permission(PeoplePermissions.PERSON_UPDATE, t)));
            audiences.add(Audience.employee(d.employmentId()));
            notifications.send(new SendRequest(ProfileKeys.EVENT_CERT_EXPIRING, "hr", new Recipients(null, audiences),
                    Map.of("employeeNo", d.employeeNo(), "certificateName", d.name(), "expiryDate",
                            d.expiry().toString(), "daysLeft", daysLeft),
                    ProfileKeys.OWNER_CERTIFICATE, d.id(), "/people/employees/" + d.employmentId() + "/certificates",
                    "cert-expiry:" + d.id() + ":" + today, null));
            db.jdbc().sql("update hr.certificate set expiry_alert_sent_on = :d where tenant_id = :t and id = :id")
                    .param("d", today).param("t", support.tenant()).param("id", d.id()).update();
            sent++;
        }
        return sent;
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private CertificateData validate(CertificateData d) {
        LocalDate today = support.today();
        if (d.name() == null || d.name().isBlank()) {
            throw ApiException.unprocessable("invalid-certificate", "The certificate name is required");
        }
        if (d.issueDate() != null && d.issueDate().isAfter(today)) {
            throw ApiException.unprocessable("invalid-issue-date", "The issue date cannot be in the future");
        }
        if (d.expiryDate() != null && d.issueDate() != null && d.expiryDate().isBefore(d.issueDate())) {
            throw ApiException.unprocessable("invalid-expiry-date", "The expiry date is before the issue date");
        }
        if (d.certificateTypeCode() == null || d.certificateTypeCode().isBlank()) {
            throw ApiException.unprocessable("invalid-certificate", "The certificate type is required");
        }
        return new CertificateData(support.code(ProfileKeys.CL_CERTIFICATE_TYPE, d.certificateTypeCode(), today),
                d.name().strip(), blank(d.issuer()), blank(d.certificateNo()), d.issueDate(), d.expiryDate(),
                d.safetyTraining());
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private void publish(CertificateView c, String change) {
        outbox.publish(new CertificateChanged(support.tenant(), c.personId(), c.id(), c.certificateTypeCode(),
                c.safetyTraining(), c.issueDate(), c.expiryDate(), c.status(), change, support.today()));
    }

    private CertificateView owned(UUID personId, UUID id) {
        return db.jdbc().sql("select * from hr.certificate where tenant_id = :t and id = :id and person_id = :p")
                .param("t", support.tenant()).param("id", id).param("p", personId).query((rs, n) -> view(rs))
                .optional().orElseThrow(() -> ApiException.notFound("Certificate", id));
    }

    private CertificateView find(UUID id) {
        return db.jdbc().sql("select * from hr.certificate where tenant_id = :t and id = :id")
                .param("t", support.tenant()).param("id", id).query((rs, n) -> view(rs)).single();
    }

    private static CertificateView view(ResultSet rs) throws SQLException {
        return new CertificateView(rs.getObject("id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getString("certificate_type_code"), rs.getString("name"), rs.getString("issuer"),
                rs.getString("certificate_no"), rs.getObject("issue_date", LocalDate.class),
                rs.getObject("expiry_date", LocalDate.class), rs.getBoolean("is_safety_training"),
                rs.getString("status"), rs.getString("source"), rs.getObject("document_id", UUID.class),
                rs.getInt("version"));
    }
}
