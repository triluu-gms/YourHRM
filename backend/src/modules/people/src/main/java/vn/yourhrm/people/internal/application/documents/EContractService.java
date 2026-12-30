package vn.yourhrm.people.internal.application.documents;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.DocumentGeneration.Generated;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.DecisionService;
import vn.yourhrm.people.internal.application.DecisionService.Decision;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.application.contract.ContractAppendixService;
import vn.yourhrm.people.internal.application.contract.ContractAppendixService.AppendixView;
import vn.yourhrm.people.internal.application.contract.ContractDocumentService;
import vn.yourhrm.people.internal.application.contract.ContractDocuments;
import vn.yourhrm.people.internal.application.contract.ContractRecords;
import vn.yourhrm.people.internal.application.contract.ContractRecords.ContractView;
import vn.yourhrm.people.internal.application.contract.ContractService;
import vn.yourhrm.people.internal.application.decision.DecisionDocuments;
import vn.yourhrm.people.internal.application.decision.DecisionRegister;
import vn.yourhrm.people.internal.application.person.PersonSupport;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrJson;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;

/**
 * E-signature of labour contracts and appendices (BR-PPL-058) and of decisions and letters with the organisation's
 * certificate (BR-PPL-134), Dev2 ppl-p2. HR sends a DRAFT contract / appendix (employee signs first, then the
 * employer's signatory) or an APPROVED decision / issued letter (employer only): People generates the PDF from the
 * tenant's template, opens an envelope ({@code hr.econtract_envelope}) through the platform port
 * {@link DocumentSigning} and follows it (HR refresh or the daily job). When the provider reports SIGNED, the signed
 * PDF and certificate evidence are stored in Core, the record is signed through its own stream
 * ({@code ContractService.markSigned} → ACTIVE + {@code people.ContractChanged}, appendix / decision likewise), the file
 * is filed in the employee repository, and a contract is registered on the national e-labour-contract platform when
 * the tenant asks for it ({@link NationalContractRegistry}, otherwise PENDING). {@code hr.contract.esign_status}
 * mirrors the envelope.
 */
@Service
public class EContractService {

    public record SendRequest(String employerSignerName, String employerSignerEmail, String employeeEmail,
            String message) {
    }

    public record EnvelopeView(UUID id, String subjectType, UUID subjectId, UUID personId, UUID employmentId,
            UUID legalEntityId, UUID documentId, UUID signedDocumentId, String providerCode, String status,
            List<Map<String, Object>> signers, List<Map<String, Object>> certificates, String declineReason,
            String nationalPlatformStatus, String nationalPlatformRef, String nationalPlatformError, Instant sentAt,
            Instant completedAt, LocalDate expiresOn, int version) {
    }

    /** The record behind an envelope. */
    private record Subject(String type, UUID id, UUID personId, UUID employmentId, UUID legalEntityId,
            String reference, String docType, boolean employeeSigns, String signatoryName) {
    }

    private final HrDb db;
    private final HrJson json;
    private final PersonSupport support;
    private final EmployeeAccess access;
    private final Documents documents;
    private final Settings settings;
    private final Notifications notifications;
    private final AuditLog audit;
    private final ContractRecords contractRecords;
    private final ContractService contracts;
    private final ContractAppendixService appendices;
    private final ContractDocumentService contractDocuments;
    private final DecisionService decisions;
    private final DecisionRegister decisionRegister;
    private final EmployeeDocumentService repository;
    private final ObjectProvider<DocumentSigning> signing;
    private final ObjectProvider<NationalContractRegistry> national;

    public EContractService(HrDb db, HrJson json, PersonSupport support, EmployeeAccess access, Documents documents,
            Settings settings, Notifications notifications, AuditLog audit, ContractRecords contractRecords,
            ContractService contracts, ContractAppendixService appendices, ContractDocumentService contractDocuments,
            DecisionService decisions, DecisionRegister decisionRegister, EmployeeDocumentService repository,
            ObjectProvider<DocumentSigning> signing, ObjectProvider<NationalContractRegistry> national) {
        this.db = db;
        this.json = json;
        this.support = support;
        this.access = access;
        this.documents = documents;
        this.settings = settings;
        this.notifications = notifications;
        this.audit = audit;
        this.contractRecords = contractRecords;
        this.contracts = contracts;
        this.appendices = appendices;
        this.contractDocuments = contractDocuments;
        this.decisions = decisions;
        this.decisionRegister = decisionRegister;
        this.repository = repository;
        this.signing = signing;
        this.national = national;
    }

    /** Whether an e-signature provider is connected (the UI hides the send buttons otherwise). */
    public boolean available() {
        return signing.getIfAvailable() != null;
    }

    // ================================================================================================== send

    @HrTransactional
    public EnvelopeView send(String subjectType, UUID subjectId, SendRequest r) {
        DocumentSigning port = port();
        String type = subjectType == null ? "" : subjectType.trim().toUpperCase(java.util.Locale.ROOT);
        if (!DocumentKeys.SUBJECT_TYPES.contains(type)) {
            throw ApiException.unprocessable("invalid-subject-type", "E-signature subjects: " + DocumentKeys.SUBJECT_TYPES);
        }
        Subject s = subject(type, subjectId);
        if (s.employmentId() != null) {
            access.require(PeoplePermissions.ESIGN_SEND, s.employmentId(), support.today());
        } else {
            support.requirePerson(PeoplePermissions.ESIGN_SEND, s.personId());
        }
        String state = switch (type) {
            case "CONTRACT" -> "DRAFT".equals(contractRecords.require(subjectId).status()) ? null : "a draft contract";
            case "APPENDIX" -> List.of("DRAFT", "PENDING_SIGNATURE").contains(appendices.find(subjectId).orElseThrow()
                    .status()) ? null : "an unsigned appendix";
            case "DECISION" -> "APPROVED".equals(decisions.find(subjectId).orElseThrow().status()) ? null
                    : "an approved decision";
            default -> null;
        };
        if (state != null) {
            throw ApiException.unprocessable("invalid-status-transition", "Only " + state + " can be sent for "
                    + "e-signature");
        }
        Generated pdf = switch (type) {
            case "CONTRACT" -> contractDocuments.generateContract(subjectId);
            case "APPENDIX" -> contractDocuments.generateAppendix(subjectId);
            case "DECISION" -> decisionRegister.generate(subjectId);
            default -> null;
        };
        UUID documentId = pdf != null ? pdf.documentId() : letterDocument(subjectId);
        byte[] content = documents.content(documentId, 1);
        List<DocumentSigning.Signer> signers = new ArrayList<>();
        if (s.employeeSigns()) {
            String email = r.employeeEmail() != null && !r.employeeEmail().isBlank() ? r.employeeEmail().strip()
                    : employeeEmail(s.personId());
            if (email == null) {
                throw ApiException.unprocessable("signer-email-missing", "The employee has no e-mail address to "
                        + "receive the signing request; give one");
            }
            signers.add(new DocumentSigning.Signer(1, "EMPLOYEE", fullName(s.personId()), email));
        }
        String employerName = r.employerSignerName() != null && !r.employerSignerName().isBlank()
                ? r.employerSignerName().strip() : s.signatoryName();
        if (employerName == null || r.employerSignerEmail() == null || r.employerSignerEmail().isBlank()) {
            throw ApiException.unprocessable("signer-email-missing", "Give the employer signatory's name and e-mail");
        }
        signers.add(new DocumentSigning.Signer(signers.size() + 1, "EMPLOYER", employerName,
                r.employerSignerEmail().strip()));
        UUID id = Ids.newId();
        long days = settings.longValue(DocumentKeys.SETTING_ESIGN_EXPIRY_DAYS,
                new Settings.Scope(s.legalEntityId(), null), support.today());
        List<Map<String, Object>> signerRows = new ArrayList<>();
        for (DocumentSigning.Signer sg : signers) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("order", sg.order());
            m.put("role", sg.role());
            m.put("name", sg.name());
            m.put("email", sg.email());
            m.put("status", "PENDING");
            signerRows.add(m);
        }
        try {
            db.jdbc().sql("""
                            insert into hr.econtract_envelope (tenant_id, id, subject_type, subject_id, person_id,
                                   employment_id, legal_entity_id, document_id, provider_code, status, signers,
                                   expires_on, created_by, updated_by)
                            values (:t, :id, :type, :sid, :p, :e, :le, :doc, :pc, 'DRAFT', cast(:sg as jsonb), :exp,
                                    :a, :a)""")
                    .param("t", support.tenant()).param("id", id).param("type", type).param("sid", subjectId)
                    .param("p", s.personId()).param("e", s.employmentId()).param("le", s.legalEntityId())
                    .param("doc", documentId).param("pc", port.code()).param("sg", json.write(signerRows))
                    .param("exp", support.today().plusDays(days)).param("a", support.actor()).update();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("envelope-open", "This " + type.toLowerCase(java.util.Locale.ROOT)
                    + " already has an open e-signature envelope; cancel it first");
        }
        String ref = port.send(new DocumentSigning.SendRequest(support.tenant(), id, s.reference(),
                s.reference().replaceAll("[^A-Za-z0-9._-]", "_") + ".pdf", content, signers, r.message()));
        db.jdbc().sql("""
                        update hr.econtract_envelope set status = 'SENT', provider_ref = :ref, sent_at = now(),
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("ref", ref).param("t", support.tenant()).param("id", id).update();
        contractStatus(s, "SENT");
        audit.record(new BusinessAction("ESIGN_SEND", "hr", "econtract_envelope", id, s.legalEntityId(),
                Map.of("subjectType", type, "subjectId", subjectId.toString(), "signers",
                        String.valueOf(signers.size()))));
        return require(id);
    }

    // ================================================================================================== follow

    /** HR asks the provider for the envelope's state now. */
    @HrTransactional
    public EnvelopeView refresh(UUID id) {
        EnvelopeView e = require(id);
        requireScope(e, PeoplePermissions.ESIGN_SEND);
        poll(e, support.today());
        return require(id);
    }

    /** Daily job: polls the open envelopes, expires the overdue ones; returns the number that changed state. */
    @HrTransactional
    public int refreshOpen(LocalDate today) {
        if (signing.getIfAvailable() == null) {
            return 0;
        }
        List<UUID> open = db.jdbc().sql("""
                        select id from hr.econtract_envelope where tenant_id = :t
                           and status in ('SENT','EMPLOYEE_SIGNED','EMPLOYER_SIGNED') order by sent_at""")
                .param("t", support.tenant()).query(UUID.class).list();
        int changed = 0;
        for (UUID id : open) {
            EnvelopeView before = require(id);
            poll(before, today);
            if (!require(id).status().equals(before.status())) {
                changed++;
            }
        }
        // national registrations left pending (no connector yet, or a transient failure)
        db.jdbc().sql("""
                        select id from hr.econtract_envelope where tenant_id = :t and status = 'COMPLETED'
                           and national_platform_status = 'PENDING'""")
                .param("t", support.tenant()).query(UUID.class).list().forEach(this::registerNational);
        return changed;
    }

    @HrTransactional
    public EnvelopeView cancel(UUID id) {
        EnvelopeView e = require(id);
        requireScope(e, PeoplePermissions.ESIGN_SEND);
        if (!DocumentKeys.OPEN_ENVELOPE.contains(e.status())) {
            throw ApiException.unprocessable("invalid-status-transition", "The envelope is " + e.status());
        }
        String ref = providerRef(id);
        if (ref != null) {
            port().cancel(support.tenant(), ref);
        }
        finish(e, "CANCELLED", null);
        return require(id);
    }

    /** Retries the national platform registration of a completed contract. */
    @HrTransactional
    public EnvelopeView retryNational(UUID id) {
        EnvelopeView e = require(id);
        requireScope(e, PeoplePermissions.ESIGN_SEND);
        if (!"COMPLETED".equals(e.status()) || !"CONTRACT".equals(e.subjectType())) {
            throw ApiException.unprocessable("invalid-status-transition", "Only a completed contract is registered");
        }
        db.jdbc().sql("""
                        update hr.econtract_envelope set national_platform_status = 'PENDING', version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("t", support.tenant()).param("id", id).update();
        registerNational(id);
        return require(id);
    }

    @HrTransactional(readOnly = true)
    public EnvelopeView get(UUID id) {
        EnvelopeView e = require(id);
        requireScope(e, PeoplePermissions.ESIGN_SEND);
        return e;
    }

    /** Envelopes of a person (HR in scope of {@code hr.esign.send}). */
    @HrTransactional(readOnly = true)
    public List<EnvelopeView> ofPerson(UUID personId) {
        support.requirePerson(PeoplePermissions.ESIGN_SEND, personId);
        return db.jdbc().sql("""
                        select * from hr.econtract_envelope where tenant_id = :t and person_id = :p
                         order by created_at desc""")
                .param("t", support.tenant()).param("p", personId).query(this::map).list();
    }

    // ================================================================================================== internals

    private void poll(EnvelopeView e, LocalDate today) {
        if (!List.of("SENT", "EMPLOYEE_SIGNED", "EMPLOYER_SIGNED").contains(e.status())) {
            return;
        }
        DocumentSigning port = port();
        String ref = providerRef(e.id());
        if (e.expiresOn() != null && e.expiresOn().isBefore(today)) {
            port.cancel(support.tenant(), ref);
            finish(e, "EXPIRED", "signing-deadline-passed");
            return;
        }
        DocumentSigning.Status st = port.status(support.tenant(), ref);
        List<Map<String, Object>> signers = mergeSigners(e.signers(), st.signers());
        db.jdbc().sql("""
                        update hr.econtract_envelope set signers = cast(:sg as jsonb), last_polled_at = now()
                         where tenant_id = :t and id = :id""")
                .param("sg", json.write(signers)).param("t", support.tenant()).param("id", e.id()).update();
        switch (st.state()) {
            case DocumentSigning.SIGNED -> complete(e, port.fetchSigned(support.tenant(), ref), today);
            case DocumentSigning.DECLINED -> finish(e, "DECLINED", st.reason());
            case DocumentSigning.EXPIRED -> finish(e, "EXPIRED", st.reason());
            case DocumentSigning.FAILED -> finish(e, "FAILED", st.reason());
            default -> {
                String partial = partial(signers);
                if (partial != null && !partial.equals(e.status())) {
                    db.jdbc().sql("""
                                    update hr.econtract_envelope set status = :s, version = version + 1
                                     where tenant_id = :t and id = :id""")
                            .param("s", partial).param("t", support.tenant()).param("id", e.id()).update();
                    if ("EMPLOYEE_SIGNED".equals(partial)) {
                        contractStatus(subject(e.subjectType(), e.subjectId()), "PARTIALLY_SIGNED");
                    }
                }
            }
        }
    }

    private static String partial(List<Map<String, Object>> signers) {
        boolean employee = signers.stream().anyMatch(s -> "EMPLOYEE".equals(s.get("role"))
                && "SIGNED".equals(s.get("status")));
        boolean employer = signers.stream().anyMatch(s -> "EMPLOYER".equals(s.get("role"))
                && "SIGNED".equals(s.get("status")));
        return employee ? "EMPLOYEE_SIGNED" : employer ? "EMPLOYER_SIGNED" : null;
    }

    private static List<Map<String, Object>> mergeSigners(List<Map<String, Object>> rows,
            List<DocumentSigning.SignerStatus> statuses) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            if (statuses != null) {
                statuses.stream().filter(s -> s.email() != null && s.email().equalsIgnoreCase(String.valueOf(
                        r.get("email")))).findFirst().ifPresent(s -> {
                            m.put("status", s.status());
                            m.put("signedAt", s.signedAt() == null ? null : s.signedAt().toString());
                            if (s.declineReason() != null) {
                                m.put("declineReason", s.declineReason());
                            }
                        });
            }
            out.add(m);
        }
        return out;
    }

    private void complete(EnvelopeView e, DocumentSigning.SignedDocument signed, LocalDate today) {
        Subject s = subject(e.subjectType(), e.subjectId());
        Documents.DocumentView doc = documents.storeProduced(new Documents.Upload(s.docType(), s.id(),
                s.legalEntityId(), s.personId(), s.reference() + " (ký điện tử)", null,
                signed.fileName() == null ? "signed.pdf" : signed.fileName(), "application/pdf", signed.pdf()));
        switch (s.type()) {
            case "CONTRACT" -> {
                ContractView c = contractRecords.require(s.id());
                contracts.markSigned(c.id(), today, doc.id(), c.version());
            }
            case "APPENDIX" -> {
                AppendixView a = appendices.find(s.id()).orElseThrow();
                appendices.markSigned(a.id(), doc.id(), a.version());
            }
            case "DECISION" -> {
                Decision d = decisions.find(s.id()).orElseThrow();
                decisions.markSigned(d.id(), today, doc.id(), d.version());
            }
            default -> db.jdbc().sql("""
                            update hr.letter_request set document_id = :doc, version = version + 1
                             where tenant_id = :t and id = :id""")
                    .param("doc", doc.id()).param("t", support.tenant()).param("id", s.id()).update();
        }
        UUID filed = repository.fileTrusted(s.personId(), s.employmentId(), DocumentKeys.CATEGORY_ESIGNED, doc.id(),
                s.reference(), "hr." + switch (s.type()) {
                    case "CONTRACT" -> "contract";
                    case "APPENDIX" -> "contract_appendix";
                    case "DECISION" -> "decision";
                    default -> "letter_request";
                }, s.id());
        boolean register = "CONTRACT".equals(s.type()) && settings.booleanValue(DocumentKeys.SETTING_NATIONAL_PLATFORM,
                new Settings.Scope(s.legalEntityId(), null), today);
        db.jdbc().sql("""
                        update hr.econtract_envelope set status = 'COMPLETED', signed_document_id = :doc,
                               certificates = cast(:cert as jsonb), audit_trail = cast(:trail as jsonb),
                               completed_at = now(), national_platform_status = :np, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("doc", doc.id()).param("cert", json.write(signed.certificates() == null ? List.of()
                        : signed.certificates()))
                .param("trail", json.write(signed.auditTrail() == null ? List.of() : signed.auditTrail()))
                .param("np", register ? "PENDING" : "NONE").param("t", support.tenant()).param("id", e.id()).update();
        contractStatus(s, "SIGNED");
        audit.record(new BusinessAction("ESIGN_COMPLETED", "hr", "econtract_envelope", e.id(), s.legalEntityId(),
                Map.of("subjectType", s.type(), "signedDocumentId", doc.id().toString(), "repositoryId",
                        filed.toString())));
        notifyEmployee(s, e.id(), "COMPLETED");
        if (register) {
            registerNational(e.id());
        }
    }

    private void registerNational(UUID envelopeId) {
        NationalContractRegistry registry = national.getIfAvailable();
        if (registry == null) {
            return; // stays PENDING until the SaaS connector exists
        }
        EnvelopeView e = require(envelopeId);
        ContractView c = contractRecords.require(e.subjectId());
        String status;
        String ref = null;
        String error = null;
        try {
            ref = registry.register(new NationalContractRegistry.Registration(support.tenant(), e.id(),
                    e.legalEntityId(), c.contractNo(), c.contractTypeCode(), c.startDate(), c.endDate(),
                    documents.content(e.signedDocumentId(), 1)));
            status = "REGISTERED";
        } catch (RuntimeException ex) {
            status = "FAILED";
            error = ex instanceof ApiException a ? a.code() : "registration-failed";
        }
        db.jdbc().sql("""
                        update hr.econtract_envelope set national_platform_status = :s, national_platform_ref = :ref,
                               national_platform_error = :err, version = version + 1
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("ref", ref).param("err", error).param("t", support.tenant())
                .param("id", envelopeId).update();
        if (ref != null) {
            db.jdbc().sql("""
                            update hr.contract set national_platform_ref = :ref, updated_at = now()
                             where tenant_id = :t and id = :id""")
                    .param("ref", ref).param("t", support.tenant()).param("id", c.id()).update();
        }
    }

    private void finish(EnvelopeView e, String status, String reason) {
        db.jdbc().sql("""
                        update hr.econtract_envelope set status = :s, decline_reason = :r, completed_at = now(),
                               version = version + 1 where tenant_id = :t and id = :id""")
                .param("s", status).param("r", reason).param("t", support.tenant()).param("id", e.id()).update();
        Subject s = subject(e.subjectType(), e.subjectId());
        contractStatus(s, switch (status) {
            case "DECLINED" -> "DECLINED";
            case "EXPIRED" -> "EXPIRED";
            default -> "NONE";
        });
        audit.record(new BusinessAction("ESIGN_" + status, "hr", "econtract_envelope", e.id(), e.legalEntityId(),
                Map.of("subjectType", e.subjectType())));
        if (!"CANCELLED".equals(status)) {
            notifyEmployee(s, e.id(), status);
        }
    }

    private void contractStatus(Subject s, String esign) {
        if ("CONTRACT".equals(s.type())) {
            db.jdbc().sql("""
                            update hr.contract set esign_status = :s, updated_at = now()
                             where tenant_id = :t and id = :id""")
                    .param("s", esign).param("t", support.tenant()).param("id", s.id()).update();
        }
    }

    private void notifyEmployee(Subject s, UUID envelopeId, String outcome) {
        if (s.employmentId() == null || !s.employeeSigns()) {
            return;
        }
        notifications.send(new Notifications.SendRequest(DocumentKeys.EVENT_ESIGN_DONE, "hr",
                new Recipients(null, List.of(Notifications.Audience.employee(s.employmentId()))),
                Map.of("subjectType", s.type(), "reference", s.reference(), "outcome", outcome),
                "hr.econtract_envelope", envelopeId, "/people/me/employee-documents",
                "esign:" + envelopeId + ":" + outcome, null));
    }

    private Subject subject(String type, UUID id) {
        return switch (type) {
            case "CONTRACT" -> {
                ContractView c = contractRecords.find(id).orElseThrow(() -> ApiException.notFound("Contract", id));
                yield new Subject(type, id, c.personId(), c.employmentId(), c.legalEntityId(), "HĐLĐ " + c.contractNo(),
                        ContractDocuments.CONTRACT_DOC, true, c.signatoryName());
            }
            case "APPENDIX" -> {
                AppendixView a = appendices.find(id).orElseThrow(() -> ApiException.notFound("Appendix", id));
                ContractView c = contractRecords.require(a.contractId());
                yield new Subject(type, id, c.personId(), c.employmentId(), c.legalEntityId(),
                        "Phụ lục " + a.appendixNo(), ContractDocuments.APPENDIX_DOC, true, c.signatoryName());
            }
            case "DECISION" -> {
                Decision d = decisions.find(id).orElseThrow(() -> ApiException.notFound("Decision", id));
                if (d.employmentId() == null) {
                    throw ApiException.unprocessable("invalid-subject", "Collective decisions are signed on paper");
                }
                UUID person = db.jdbc().sql("select person_id from hr.employment where tenant_id = :t and id = :e")
                        .param("t", support.tenant()).param("e", d.employmentId()).query(UUID.class).single();
                yield new Subject(type, id, person, d.employmentId(), d.legalEntityId(), "QĐ " + d.decisionNo(),
                        DecisionDocuments.DECISION_DOC, false, d.signatoryName());
            }
            default -> db.jdbc().sql("""
                            select l.person_id, l.employment_id, e.legal_entity_id, l.letter_type, l.document_number
                              from hr.letter_request l
                              join hr.employment e on e.tenant_id = l.tenant_id and e.id = l.employment_id
                             where l.tenant_id = :t and l.id = :id""")
                    .param("t", support.tenant()).param("id", id)
                    .query((rs, n) -> new Subject("LETTER", id, rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                            rs.getObject(3, UUID.class), DocumentCatalogues.letterName(rs.getString(4))[0]
                                    + (rs.getString(5) == null ? "" : " " + rs.getString(5)),
                            DocumentKeys.DOC_LETTER, false, null))
                    .optional().orElseThrow(() -> ApiException.notFound("Letter request", id));
        };
    }

    /** Checks the subject's state when sending. */
    private UUID letterDocument(UUID letterId) {
        return db.jdbc().sql("""
                        select document_id from hr.letter_request where tenant_id = :t and id = :id and status = 'ISSUED'
                           and document_id is not null""")
                .param("t", support.tenant()).param("id", letterId).query(UUID.class).optional()
                .orElseThrow(() -> ApiException.unprocessable("invalid-status-transition",
                        "Only an issued letter can be signed"));
    }

    private String employeeEmail(UUID personId) {
        return db.jdbc().sql("""
                        select contact_value from hr.person_contact where tenant_id = :t and person_id = :p
                           and contact_type in ('PERSONAL_EMAIL','WORK_EMAIL')
                         order by (contact_type = 'PERSONAL_EMAIL') desc, is_primary desc, created_at limit 1""")
                .param("t", support.tenant()).param("p", personId).query(String.class).optional().orElse(null);
    }

    private String fullName(UUID personId) {
        return db.jdbc().sql("select full_name from hr.person where tenant_id = :t and id = :p")
                .param("t", support.tenant()).param("p", personId).query(String.class).single();
    }

    private DocumentSigning port() {
        DocumentSigning p = signing.getIfAvailable();
        if (p == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "esign-unavailable",
                    "No e-signature provider is connected for this tenant");
        }
        return p;
    }

    private String providerRef(UUID id) {
        return db.jdbc().sql("select provider_ref from hr.econtract_envelope where tenant_id = :t and id = :id")
                .param("t", support.tenant()).param("id", id).query(String.class).optional().orElse(null);
    }

    private void requireScope(EnvelopeView e, String permission) {
        try {
            if (e.employmentId() != null) {
                access.require(permission, e.employmentId(), support.today());
            } else {
                support.requirePerson(permission, e.personId());
            }
        } catch (ApiException ex) {
            throw ApiException.notFound("E-signature envelope", e.id());
        }
    }

    private EnvelopeView require(UUID id) {
        return db.jdbc().sql("select * from hr.econtract_envelope where tenant_id = :t and id = :id")
                .param("t", support.tenant()).param("id", id).query(this::map).optional()
                .orElseThrow(() -> ApiException.notFound("E-signature envelope", id));
    }

    private EnvelopeView map(ResultSet rs, int n) throws SQLException {
        Timestamp sent = rs.getTimestamp("sent_at");
        Timestamp done = rs.getTimestamp("completed_at");
        String cert = rs.getString("certificates");
        return new EnvelopeView(rs.getObject("id", UUID.class), rs.getString("subject_type"),
                rs.getObject("subject_id", UUID.class), rs.getObject("person_id", UUID.class),
                rs.getObject("employment_id", UUID.class), rs.getObject("legal_entity_id", UUID.class),
                rs.getObject("document_id", UUID.class), rs.getObject("signed_document_id", UUID.class),
                rs.getString("provider_code"), rs.getString("status"), json.listOfMaps(rs.getString("signers")),
                cert == null ? List.of() : json.listOfMaps(cert), rs.getString("decline_reason"),
                rs.getString("national_platform_status"), rs.getString("national_platform_ref"),
                rs.getString("national_platform_error"), sent == null ? null : sent.toInstant(),
                done == null ? null : done.toInstant(), rs.getObject("expires_on", LocalDate.class),
                rs.getInt("version"));
    }

    Optional<EnvelopeView> find(UUID id) {
        return db.jdbc().sql("select * from hr.econtract_envelope where tenant_id = :t and id = :id")
                .param("t", support.tenant()).param("id", id).query(this::map).optional();
    }
}
