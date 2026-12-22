package vn.yourhrm.people.internal.application.profile;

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
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.ApprovalSubjects;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.family.SelfServiceScope;
import vn.yourhrm.people.internal.application.family.SelfServiceScope.Self;
import vn.yourhrm.people.internal.application.person.PersonAddressService;
import vn.yourhrm.people.internal.application.person.PersonContactService;
import vn.yourhrm.people.internal.application.person.PersonService;
import vn.yourhrm.people.internal.application.person.PersonSupport;
import vn.yourhrm.people.internal.application.person.QualificationService;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrJson;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.people.internal.infra.PiiCipher;
import vn.yourhrm.people.internal.infra.PiiCipher.Subject;
import vn.yourhrm.shared.auth.api.ScopePredicate.SqlFragment;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.WorkflowCompleted;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * ESS personal-data change requests (BR-PPL-022, Dev2 ppl-p2). An employee proposes a change of one group of their
 * personal data ({@link ProfileKeys#REQUEST_TYPES}) with an effective date and, for the groups the tenant lists in
 * {@code hr.ess_evidence_required_types}, a supporting file. Groups listed in {@code hr.ess_direct_update_types}
 * (default CONTACT, EMERGENCY_CONTACT) are applied at once; the others go through the Core approval
 * {@code hr.PERSONAL_DATA_CHANGE} (HR) and are applied when approved. One open request per group and person.
 *
 * <p>The proposed values are sealed with the person's subject key ({@code proposed_enc}; a new national id is P3);
 * only the field names are plaintext. Applying reuses the person stream's services, so their validation, history
 * and events apply: addresses are effective-dated (the old one ends the day before), names / identifiers publish
 * {@code people.PersonalDataChanged}; the replaced values are kept on the request ({@code previous_enc}, identifiers
 * as last 4 only). A change that fails validation at apply time leaves the request FAILED with the reason.
 */
@Service
public class PersonalChangeRequestService {

    public static final Set<String> CONTACT_TYPES = Set.of("MOBILE", "HOME_PHONE", "PERSONAL_EMAIL", "OTHER");

    public record SubmitRequest(String requestType, LocalDate effectiveDate, Map<String, Object> values,
            UUID evidenceDocumentId, String note) {
    }

    /** {@code values}: the proposed values; a national id is shown as its last 4 characters. */
    public record RequestView(UUID id, UUID personId, UUID employmentId, String employeeNo, String fullName,
            String requestType, String channel, List<String> changedFields, Map<String, Object> values,
            Map<String, Object> previous, LocalDate effectiveDate, boolean directUpdate, UUID evidenceDocumentId,
            String status, UUID workflowInstanceId, String employeeNote, String decisionNote, Instant decidedAt,
            Instant appliedAt, Instant createdAt, int version) {
    }

    private final HrDb db;
    private final HrJson json;
    private final PiiCipher cipher;
    private final PersonSupport support;
    private final SelfServiceScope self;
    private final EmployeeAccess access;
    private final Settings settings;
    private final WorkflowService workflow;
    private final Notifications notifications;
    private final Documents documents;
    private final EmergencyContactService emergency;
    private final CertificateService certificates;
    private final PersonService persons;
    private final PersonAddressService addresses;
    private final PersonContactService contacts;
    private final QualificationService qualifications;
    private final TransactionTemplate nested;

    public PersonalChangeRequestService(@Qualifier(HrDb.TX) PlatformTransactionManager hrTm, HrDb db, HrJson json, PiiCipher cipher, PersonSupport support,
            SelfServiceScope self, EmployeeAccess access, Settings settings, WorkflowService workflow,
            Notifications notifications, Documents documents, EmergencyContactService emergency,
            CertificateService certificates, PersonService persons, PersonAddressService addresses,
            PersonContactService contacts, QualificationService qualifications) {
        this.db = db;
        this.json = json;
        this.cipher = cipher;
        this.support = support;
        this.self = self;
        this.access = access;
        this.settings = settings;
        this.workflow = workflow;
        this.notifications = notifications;
        this.documents = documents;
        this.emergency = emergency;
        this.certificates = certificates;
        this.persons = persons;
        this.addresses = addresses;
        this.contacts = contacts;
        this.qualifications = qualifications;
        this.nested = new TransactionTemplate(hrTm);
        this.nested.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    // ================================================================================================== ESS

    /** Uploads a supporting file of the caller (before submitting the request). */
    @HrTransactional
    public Documents.DocumentView uploadEvidence(String fileName, String mediaType, byte[] content) {
        Self me = self.require(PeoplePermissions.ESS_REQUEST);
        return documents.trustedUpload(new Documents.Upload(ProfileKeys.DOC_CHANGE_EVIDENCE, me.personId(), null,
                me.personId(), "Minh chứng thay đổi thông tin", null, fileName, mediaType, content));
    }

    @HrTransactional
    public RequestView submit(SubmitRequest r) {
        Self me = self.require(PeoplePermissions.ESS_REQUEST);
        return submitFor(me.personId(), me.employmentIds().getFirst(), r, "ESS");
    }

    @HrTransactional(readOnly = true)
    public List<RequestView> mine() {
        Self me = self.require(PeoplePermissions.ESS_VIEW);
        return query("r.person_id = :p", Map.of("p", me.personId()), SqlFragment_TRUE);
    }

    /** The employee withdraws a pending request (the Core approval is cancelled). */
    @HrTransactional
    public RequestView cancelMine(UUID id) {
        Self me = self.require(PeoplePermissions.ESS_REQUEST);
        RequestView r = load(id).filter(x -> x.personId().equals(me.personId()))
                .orElseThrow(() -> ApiException.notFound("Change request", id));
        if (!"PENDING_APPROVAL".equals(r.status())) {
            throw ApiException.unprocessable("invalid-status-transition", "Only a pending request can be cancelled");
        }
        db.jdbc().sql("""
                        update hr.personal_change_request set status = 'CANCELLED', decided_at = now(), decided_by = :a,
                               version = version + 1, updated_by = :a where tenant_id = :t and id = :id""")
                .param("a", support.actor()).param("t", support.tenant()).param("id", id).update();
        if (r.workflowInstanceId() != null) {
            workflow.cancelByOwner(r.workflowInstanceId(), "Cancelled by the employee");
        }
        return load(id).orElseThrow();
    }

    // ================================================================================================== HR

    /** Requests of employees in the caller's {@code hr.person.update} scope, newest first. */
    @HrTransactional(readOnly = true)
    public List<RequestView> list(String status, UUID personId) {
        SqlFragment scope = access.scope(PeoplePermissions.PERSON_UPDATE, support.today(), "s");
        Map<String, Object> p = new LinkedHashMap<>();
        StringBuilder where = new StringBuilder("true");
        if (status != null && !status.isBlank()) {
            where.append(" and r.status = :st");
            p.put("st", status);
        }
        if (personId != null) {
            where.append(" and r.person_id = :p");
            p.put("p", personId);
        }
        return query(where.toString(), p, scope);
    }

    /** HR enters a request on behalf of an employee (channel HR, same rules as ESS). */
    @HrTransactional
    public RequestView submitOnBehalf(UUID personId, SubmitRequest r) {
        support.requirePerson(PeoplePermissions.PERSON_UPDATE, personId);
        UUID employment = db.jdbc().sql("""
                        select id from hr.employment where tenant_id = :t and person_id = :p and status <> 'CANCELLED'
                         order by (status in ('PRE_HIRE','ACTIVE','SUSPENDED')) desc, hire_date desc limit 1""")
                .param("t", support.tenant()).param("p", personId).query(UUID.class).optional().orElse(null);
        return submitFor(personId, employment, r, "HR");
    }

    /** A short-lived link to the request's evidence for HR in scope. */
    @HrTransactional(readOnly = true)
    public Documents.DownloadLink evidenceLink(UUID id) {
        RequestView r = load(id).orElseThrow(() -> ApiException.notFound("Change request", id));
        support.requirePerson(PeoplePermissions.PERSON_UPDATE, r.personId());
        if (r.evidenceDocumentId() == null) {
            throw ApiException.notFound("Evidence of change request", id);
        }
        return documents.trustedLink(r.evidenceDocumentId(), null);
    }

    // ================================================================================================== flow

    private RequestView submitFor(UUID personId, UUID employmentId, SubmitRequest r, String channel) {
        String type = r.requestType() == null ? null : r.requestType().trim().toUpperCase(java.util.Locale.ROOT);
        if (type == null || !ProfileKeys.REQUEST_TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-request-type", "Unknown personal data group " + r.requestType());
        }
        Map<String, Object> values = clean(r.values());
        if (values.isEmpty()) {
            throw ApiException.unprocessable("empty-change", "The request changes nothing");
        }
        checkShape(type, values);
        LocalDate today = support.today();
        LocalDate effective = r.effectiveDate() == null ? today : r.effectiveDate();
        if (effective.isBefore(today.minusYears(1)) || effective.isAfter(today.plusYears(1))) {
            throw ApiException.unprocessable("invalid-effective-date", "The effective date is out of range");
        }
        if (r.note() != null && r.note().length() > 2000) {
            throw ApiException.unprocessable("note-too-long", "The note is at most 2000 characters");
        }
        boolean direct = types(ProfileKeys.SETTING_ESS_DIRECT_TYPES, ProfileKeys.DEFAULT_DIRECT_TYPES).contains(type);
        boolean needsEvidence = types(ProfileKeys.SETTING_ESS_EVIDENCE_TYPES, ProfileKeys.DEFAULT_EVIDENCE_TYPES)
                .contains(type);
        if (needsEvidence && r.evidenceDocumentId() == null) {
            throw ApiException.unprocessable("evidence-required", "A supporting file is required to change " + type);
        }
        if (r.evidenceDocumentId() != null) {
            Documents.DocumentView d = documents.find(r.evidenceDocumentId())
                    .filter(x -> ProfileKeys.DOC_CHANGE_EVIDENCE.equals(x.documentTypeCode())
                            && personId.equals(x.ownerEntityId()))
                    .orElseThrow(() -> ApiException.unprocessable("invalid-document",
                            "The evidence must be a file uploaded for this person's change request"));
            d.id();
        }
        UUID t = support.tenant();
        UUID id = Ids.newId();
        PiiCipher.Sealed sealed = cipher.encrypt(Subject.person(t, personId), "proposed", json.write(values));
        try {
            db.jdbc().sql("""
                            insert into hr.personal_change_request (tenant_id, id, person_id, employment_id, request_type,
                                   channel, changed_fields, proposed_enc, subject_key_version, effective_date,
                                   direct_update, evidence_document_id, status, employee_note, submitted_by,
                                   created_by, updated_by)
                            values (:t, :id, :p, :e, :type, :ch, cast(:f as text[]), :enc, :kv, :eff, :direct, :ev,
                                    'PENDING_APPROVAL', :note, :a, :a, :a)""")
                    .param("t", t).param("id", id).param("p", personId).param("e", employmentId).param("type", type)
                    .param("ch", channel).param("f", values.keySet().toArray(String[]::new))
                    .param("enc", sealed.ciphertext()).param("kv", sealed.keyVersion()).param("eff", effective)
                    .param("direct", direct).param("ev", r.evidenceDocumentId())
                    .param("note", r.note() == null || r.note().isBlank() ? null : r.note().strip())
                    .param("a", support.actor()).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("change-request-open", "A request to change " + type
                    + " is already waiting for approval; cancel it or wait for the decision");
        }
        if (direct) {
            apply(id);
            return load(id).orElseThrow();
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("requestType", type);
        summary.put("changedFields", List.copyOf(values.keySet()));
        summary.put("effectiveDate", effective.toString());
        summary.put("hasEvidence", r.evidenceDocumentId() != null);
        summary.put("channel", channel);
        ApprovalSubjects.ofPerson(db, summary, personId);
        UUID le = null;
        UUID ou = null;
        UUID loc = null;
        if (employmentId != null) {
            var target = access.target(employmentId, today);
            if (target.isPresent()) {
                le = target.get().legalEntityId();
                ou = target.get().orgUnitId();
                loc = target.get().locationId();
            }
        }
        var started = workflow.start(new StartRequest(ProfileKeys.PROCESS_PERSONAL_CHANGE,
                ProfileKeys.SUBJECT_PERSONAL_CHANGE, id, 0, "personal-change:" + id, null, personId, le, ou, loc, null,
                summary, Map.of("requestType", type), Map.of()));
        db.jdbc().sql("""
                        update hr.personal_change_request set workflow_instance_id = :w where tenant_id = :t and id = :id""")
                .param("w", started.instanceId()).param("t", t).param("id", id).update();
        if ("APPROVED".equals(started.status())) {
            apply(id);
        }
        return load(id).orElseThrow();
    }

    /** Applies the outcome of {@code hr.PERSONAL_DATA_CHANGE} (workflow listener). Idempotent. */
    @HrTransactional
    public Map<String, Object> applyOutcome(WorkflowCompleted e) {
        Optional<RequestView> found = load(e.subjectId());
        if (found.isEmpty() || !"PENDING_APPROVAL".equals(found.get().status())) {
            return Map.of("status", found.map(RequestView::status).orElse("GONE"));
        }
        RequestView r = found.get();
        String comment = e.history().stream()
                .filter(h -> !"COMPLETE".equals(h.action()) && h.comment() != null && !h.comment().isBlank())
                .reduce((a, b) -> b).map(h -> h.comment()).orElse(null);
        if (!"APPROVED".equals(e.outcome())) {
            String status = "REJECTED".equals(e.outcome()) ? "REJECTED" : "CANCELLED";
            db.jdbc().sql("""
                            update hr.personal_change_request set status = :s, decision_note = :n, decided_at = now(),
                                   decided_by = :a, version = version + 1, updated_by = :a
                             where tenant_id = :t and id = :id and status = 'PENDING_APPROVAL'""")
                    .param("s", status).param("n", comment).param("a", support.actor()).param("t", support.tenant())
                    .param("id", r.id()).update();
            notifyEmployee(r, status);
            return Map.of("status", status);
        }
        db.jdbc().sql("""
                        update hr.personal_change_request set decision_note = :n, decided_at = now(), decided_by = :a
                         where tenant_id = :t and id = :id""")
                .param("n", comment).param("a", support.actor()).param("t", support.tenant()).param("id", r.id())
                .update();
        String status = apply(r.id());
        notifyEmployee(r, status);
        return Map.of("status", status);
    }

    /** Writes the change through the person stream (checks waived for this person only). */
    private String apply(UUID id) {
        UUID t = support.tenant();
        record Sealed(UUID personId, String type, byte[] enc, int kv, LocalDate effective) {
        }
        Sealed s = db.jdbc().sql("""
                        select person_id, request_type, proposed_enc, subject_key_version, effective_date
                          from hr.personal_change_request where tenant_id = :t and id = :id for update""")
                .param("t", t).param("id", id)
                .query((rs, n) -> new Sealed(rs.getObject(1, UUID.class), rs.getString(2), rs.getBytes(3),
                        rs.getInt(4), rs.getObject(5, LocalDate.class)))
                .single();
        Map<String, Object> values = json.map(cipher.decrypt(Subject.person(t, s.personId()), "proposed", s.enc(),
                s.kv()));
        Map<String, Object> previous = new LinkedHashMap<>();
        List<UUID> written = new ArrayList<>();
        String status;
        String failure = null;
        try {
            // savepoint: a validation failure of the person stream rolls back the write only, the request records it
            nested.executeWithoutResult(tx -> EmployeeAccess.asTrustedPersonChange(s.personId(), () -> {
                write(s.personId(), s.type(), s.effective(), values, previous, written);
                return null;
            }));
            status = "APPLIED";
        } catch (ApiException e) {
            previous.clear();
            written.clear();
            status = "FAILED";
            failure = e.getMessage();
        }
        PiiCipher.Sealed prev = previous.isEmpty() ? null
                : cipher.encrypt(Subject.person(t, s.personId()), "previous", json.write(previous));
        db.jdbc().sql("""
                        update hr.personal_change_request set status = :s, applied_at = case when :s = 'APPLIED'
                               then now() end, applied_record_ids = cast(:ids as uuid[]), previous_enc = :prev,
                               decision_note = coalesce(:fail, decision_note), version = version + 1, updated_by = :a
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("ids", written.toArray(UUID[]::new))
                .param("prev", prev == null ? null : prev.ciphertext()).param("fail", failure)
                .param("a", support.actor()).param("t", t).param("id", id).update();
        return status;
    }

    private void write(UUID personId, String type, LocalDate effective, Map<String, Object> v,
            Map<String, Object> previous, List<UUID> written) {
        switch (type) {
            case "NAME" -> {
                PersonService.PersonView p = persons.get(personId);
                previous.put("familyName", p.familyName());
                previous.put("middleName", p.middleName());
                previous.put("givenName", p.givenName());
                previous.put("preferredName", p.preferredName());
                persons.update(personId, p.version(), new PersonService.PersonData(
                        str(v, "familyName", p.familyName()), v.containsKey("middleName") ? str(v, "middleName", null)
                                : p.middleName(), str(v, "givenName", p.givenName()), p.latinName(),
                        v.containsKey("preferredName") ? str(v, "preferredName", null) : p.preferredName(),
                        p.birthDate(), p.genderCode(), p.nationalityCode(), p.hiFacilityCode(), p.siBookCustody()));
                written.add(personId);
            }
            case "IDENTITY" -> {
                PersonService.PersonView p = persons.get(personId);
                previous.put("nationalIdType", p.nationalIdType());
                previous.put("nationalIdLast4", p.nationalIdMasked());
                persons.changeIdentifiers(personId, p.version(), new PersonService.IdentifierChange(
                        new PersonService.Identifiers(str(v, "nationalIdType", p.nationalIdType()),
                                str(v, "nationalId", null), null, null, null, null, null, null), Set.of()));
                written.add(personId);
            }
            case "ADDRESS" -> {
                var a = addresses.add(personId, str(v, "addressType", null), effective,
                        new PersonAddressService.AddressData(str(v, "countryCode", null), str(v, "provinceCode", null),
                                str(v, "communeCode", null), str(v, "addressLine", null)));
                written.add(a.id());
            }
            case "CONTACT" -> {
                var c = contacts.add(personId, new PersonContactService.ContactData(str(v, "contactType", null),
                        str(v, "value", null), Boolean.TRUE.equals(v.get("primary"))));
                written.add(c.id());
            }
            case "EMERGENCY_CONTACT" -> {
                String action = str(v, "action", "ADD");
                EmergencyContactService.ContactData d = new EmergencyContactService.ContactData(
                        str(v, "fullName", null), str(v, "relationshipCode", null), str(v, "phone", null),
                        str(v, "altPhone", null), str(v, "email", null), str(v, "addressText", null),
                        v.get("priority") instanceof Number n ? n.intValue() : null, null);
                switch (action) {
                    case "ADD" -> written.add(emergency.addTrusted(personId, d).id());
                    case "CHANGE" -> {
                        UUID cid = UUID.fromString(str(v, "contactId", null));
                        int version = emergency.rows(personId).stream().filter(x -> x.id().equals(cid)).findFirst()
                                .orElseThrow(() -> ApiException.notFound("Emergency contact", cid)).version();
                        written.add(emergency.changeTrusted(personId, cid, version, d).id());
                    }
                    case "REMOVE" -> {
                        UUID cid = UUID.fromString(str(v, "contactId", null));
                        emergency.removeTrusted(personId, cid);
                        written.add(cid);
                    }
                    default -> throw ApiException.unprocessable("invalid-action", "Unknown action " + action);
                }
            }
            case "EDUCATION" -> {
                var q = qualifications.add(personId, new QualificationService.QualificationData(
                        str(v, "qualificationLevelCode", null), str(v, "vocationalSkillLevelCode", null),
                        str(v, "generalEducationCode", null), str(v, "fieldOfStudy", null),
                        str(v, "institutionName", null),
                        v.get("graduationYear") instanceof Number n ? n.intValue() : null,
                        Boolean.TRUE.equals(v.get("highest"))));
                written.add(q.id());
            }
            case "CERTIFICATE" -> {
                var c = certificates.addTrusted(personId, new CertificateService.CertificateData(
                        str(v, "certificateTypeCode", null), str(v, "name", null), str(v, "issuer", null),
                        str(v, "certificateNo", null), date(v, "issueDate"), date(v, "expiryDate"),
                        Boolean.TRUE.equals(v.get("safetyTraining"))), "ESS");
                written.add(c.id());
            }
            default -> throw ApiException.unprocessable("invalid-request-type", "Unknown type " + type);
        }
    }

    /** Required keys per group, so an approver never approves a request that cannot be applied. */
    private static void checkShape(String type, Map<String, Object> v) {
        List<String> required = switch (type) {
            case "NAME" -> List.of();
            case "IDENTITY" -> List.of("nationalId");
            case "ADDRESS" -> List.of("addressType");
            case "CONTACT" -> List.of("contactType", "value");
            case "EMERGENCY_CONTACT" -> "ADD".equals(String.valueOf(v.getOrDefault("action", "ADD")))
                    ? List.of("fullName", "phone") : List.of("contactId");
            case "EDUCATION" -> List.of("qualificationLevelCode");
            case "CERTIFICATE" -> List.of("certificateTypeCode", "name");
            default -> List.of();
        };
        for (String k : required) {
            if (!v.containsKey(k)) {
                throw ApiException.unprocessable("missing-field", "Field " + k + " is required to change " + type);
            }
        }
        if ("NAME".equals(type) && !(v.containsKey("familyName") || v.containsKey("givenName")
                || v.containsKey("middleName") || v.containsKey("preferredName"))) {
            throw ApiException.unprocessable("missing-field", "A name field is required");
        }
        if ("CONTACT".equals(type) && !CONTACT_TYPES.contains(String.valueOf(v.get("contactType")))) {
            throw ApiException.unprocessable("invalid-contact-type", "Employees change MOBILE, HOME_PHONE, "
                    + "PERSONAL_EMAIL or OTHER contacts");
        }
    }

    private static Map<String, Object> clean(Map<String, Object> values) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (values != null) {
            values.forEach((k, val) -> {
                if (k != null && k.matches("^[a-zA-Z]{1,40}$") && val != null
                        && !(val instanceof String str && str.isBlank())) {
                    if (val instanceof String str && str.length() > 500) {
                        throw ApiException.unprocessable("value-too-long", "Field " + k + " is too long");
                    }
                    out.put(k, val instanceof String str ? str.strip() : val);
                }
            });
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private List<String> types(String key, List<String> fallback) {
        Object v = settings.value(key, Settings.Scope.tenant(), support.today());
        return v instanceof List<?> l ? (List<String>) l : fallback;
    }

    private void notifyEmployee(RequestView r, String status) {
        if (r.employmentId() == null) {
            return;
        }
        notifications.send(new SendRequest(ProfileKeys.EVENT_CHANGE_DECIDED, "hr",
                new Recipients(null, List.of(Notifications.Audience.employee(r.employmentId()))),
                Map.of("requestType", r.requestType(), "outcome", status), ProfileKeys.SUBJECT_PERSONAL_CHANGE, r.id(),
                "/people/me/change-requests", "personal-change:" + r.id() + ":" + status, null));
    }

    private static String str(Map<String, Object> v, String key, String fallback) {
        Object o = v.get(key);
        return o == null ? fallback : o.toString();
    }

    private static LocalDate date(Map<String, Object> v, String key) {
        Object o = v.get(key);
        try {
            return o == null ? null : LocalDate.parse(o.toString());
        } catch (RuntimeException e) {
            throw ApiException.unprocessable("invalid-date", "Field " + key + " is not a date (yyyy-MM-dd)");
        }
    }

    // ================================================================================================== read

    private static final SqlFragment SqlFragment_TRUE = new SqlFragment("(true)", Map.of());

    private Optional<RequestView> load(UUID id) {
        List<RequestView> l = query("r.id = :id", Map.of("id", id), SqlFragment_TRUE);
        return l.stream().findFirst();
    }

    private List<RequestView> query(String where, Map<String, Object> params, SqlFragment scope) {
        UUID t = support.tenant();
        return db.jdbc().sql("""
                        select r.*, e.employee_no, p.full_name from hr.personal_change_request r
                          join hr.person p on p.tenant_id = r.tenant_id and p.id = r.person_id
                          left join """ + " " + EmployeeAccess.EMPLOYMENT_SCOPE_JOIN + " " + """
                               on e.tenant_id = r.tenant_id and e.id = r.employment_id
                         where r.tenant_id = :t and """ + " " + where + " and " + scope.sql()
                        + " order by r.created_at desc limit 500")
                .params(scope.params()).params(params).param("t", t).param("asOf", support.today())
                .query((rs, n) -> view(rs, t)).list();
    }

    private RequestView view(ResultSet rs, UUID t) throws SQLException {
        UUID personId = rs.getObject("person_id", UUID.class);
        int kv = rs.getInt("subject_key_version");
        Map<String, Object> values = open(t, personId, "proposed", rs.getBytes("proposed_enc"), kv);
        Object nid = values.get("nationalId");
        if (nid != null) {
            values.put("nationalId", "••••" + PiiCipher.last4(nid.toString()));
        }
        Map<String, Object> previous = open(t, personId, "previous", rs.getBytes("previous_enc"), kv);
        Array fields = rs.getArray("changed_fields");
        return new RequestView(rs.getObject("id", UUID.class), personId, rs.getObject("employment_id", UUID.class),
                rs.getString("employee_no"), rs.getString("full_name"), rs.getString("request_type"),
                rs.getString("channel"), fields == null ? List.of() : List.of((String[]) fields.getArray()), values,
                previous, rs.getObject("effective_date", LocalDate.class), rs.getBoolean("direct_update"),
                rs.getObject("evidence_document_id", UUID.class), rs.getString("status"),
                rs.getObject("workflow_instance_id", UUID.class), rs.getString("employee_note"),
                rs.getString("decision_note"), instant(rs, "decided_at"), instant(rs, "applied_at"),
                instant(rs, "created_at"), rs.getInt("version"));
    }

    private Map<String, Object> open(UUID t, UUID personId, String column, byte[] sealed, int kv) {
        if (sealed == null) {
            return new LinkedHashMap<>();
        }
        try {
            return new LinkedHashMap<>(json.map(cipher.decrypt(Subject.person(t, personId), column, sealed, kv)));
        } catch (RuntimeException e) {
            return new LinkedHashMap<>(Map.of("unavailable", true)); // subject key destroyed (crypto-shredded)
        }
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        var ts = rs.getTimestamp(col);
        return ts == null ? null : ts.toInstant();
    }
}
