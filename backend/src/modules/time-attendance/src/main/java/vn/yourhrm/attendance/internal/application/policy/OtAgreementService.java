package vn.yourhrm.attendance.internal.application.policy;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.policy.OtAgreementStore;
import vn.yourhrm.attendance.internal.infra.policy.OtAgreementStore.AgreementRow;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.DocumentOwnerResolver;
import vn.yourhrm.core.api.DocumentTypeCatalogue;
import vn.yourhrm.core.api.DocumentTypeDefinition;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.Documents.DocumentView;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Collective overtime agreement of a legal entity (D-ta-dev3-04, BR-ATT-043, Dev3 ta-p2-r2). BLLĐ 2019 Art. 107(2)
 * requires the employee's consent to overtime; an agreement signed in advance with the employees is the way the AUTO
 * detection mode (approval without a person) meets it ({@code [verify-legal]}, legal sign-off before go-live). The
 * agreement has a first day, an optional exclusive end, the reference of the signed text and the file itself, a Core
 * document of type {@value #DOCUMENT_TYPE} owned by the legal entity ({@code POST /api/v1/core/documents} with
 * {@code ownerEntityId} = the legal entity, {@code att.policy.update} on it).
 *
 * <p>Enforced in two places: an OT_DETECTION set in AUTO mode is assigned only to a target of a legal entity with an
 * agreement in force on the assignment's first day ({@link PolicyService}), and the detection approves without a person
 * only on a work date the agreement covers, otherwise it falls back to CONFIRM ({@code OvertimeDetection}).
 */
@Service
public class OtAgreementService implements DocumentTypeCatalogue, DocumentOwnerResolver {

    public static final String DOCUMENT_TYPE = "ATT_OT_AGREEMENT";
    public static final String OWNER = "att.legal_entity_ot_agreement";

    public record AgreementInput(String referenceNo, UUID documentId, LocalDate validFrom, LocalDate validTo,
            String note) {
    }

    private final OtAgreementStore store;
    private final AuthorizationService authz;
    private final AuditLog audit;
    /** Lazy: Core's document service itself collects this bean as a catalogue and resolver. */
    private final ObjectProvider<Documents> documents;

    public OtAgreementService(OtAgreementStore store, AuthorizationService authz, AuditLog audit,
            ObjectProvider<Documents> documents) {
        this.store = store;
        this.authz = authz;
        this.audit = audit;
        this.documents = documents;
    }

    // ===================================================================================== document type

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<DocumentTypeDefinition> documentTypes() {
        return List.of(new DocumentTypeDefinition(DOCUMENT_TYPE, "att", OWNER,
                "Thỏa thuận làm thêm giờ chung của pháp nhân", "Collective overtime agreement of the legal entity",
                "INTERNAL", "COMPANY_RECORDS", AttendancePermissions.POLICY_VIEW, AttendancePermissions.POLICY_UPDATE,
                Set.of("application/pdf", "image/jpeg", "image/png"), null));
    }

    @Override
    public Set<String> ownerEntityTypes() {
        return Set.of(OWNER);
    }

    /** The owner id is the legal entity. */
    @Override
    public Optional<AuthorizationTarget> target(String ownerEntityType, UUID ownerEntityId) {
        return Optional.of(new AuthorizationTarget.LegalEntity(ownerEntityId));
    }

    // ======================================================================================== agreements

    @AttTransactional
    public AgreementRow create(UUID legalEntityId, AgreementInput in) {
        require(AttendancePermissions.POLICY_UPDATE, legalEntityId);
        String ref = in.referenceNo() == null ? "" : in.referenceNo().strip();
        if (ref.isEmpty() || ref.length() > 200) {
            throw ApiException.unprocessable("invalid-reference", "Give the reference of the signed agreement"
                    + " (1-200 characters)");
        }
        if (in.validFrom() == null || (in.validTo() != null && !in.validTo().isAfter(in.validFrom()))) {
            throw ApiException.unprocessable("invalid-period", "Give validFrom, and validTo after it (exclusive)");
        }
        checkDocument(legalEntityId, in.documentId());
        String note = in.note() == null || in.note().isBlank() ? null : in.note().strip();
        if (note != null && note.length() > 1000) {
            throw ApiException.unprocessable("invalid-note", "The note has at most 1000 characters");
        }
        UUID id;
        try {
            id = store.insert(legalEntityId, ref, in.documentId(), in.validFrom(), in.validTo(), note);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("ot-agreement-overlap",
                    "Another overtime agreement of the legal entity is in force in the period");
        }
        audit.record(new BusinessAction("OT_AGREEMENT_CREATE", "att", "ot_agreement", id, legalEntityId,
                Map.of("referenceNo", ref, "validFrom", in.validFrom().toString(),
                        "validTo", String.valueOf(in.validTo()))));
        return store.find(id).orElseThrow();
    }

    /** Ends the agreement: in force up to {@code validTo} (exclusive). AUTO detection then falls back to CONFIRM. */
    @AttTransactional
    public AgreementRow end(UUID id, LocalDate validTo, Integer version) {
        AgreementRow a = store.find(id).orElseThrow(() -> ApiException.notFound("Overtime agreement", id));
        require(AttendancePermissions.POLICY_UPDATE, a.legalEntityId());
        if (validTo == null || !validTo.isAfter(a.validFrom())) {
            throw ApiException.unprocessable("invalid-period", "validTo must be after " + a.validFrom());
        }
        if (!store.end(id, version == null ? a.version() : version, validTo)) {
            throw ApiException.conflict("stale-version", "The agreement was changed meanwhile; reload it");
        }
        audit.record(new BusinessAction("OT_AGREEMENT_END", "att", "ot_agreement", id, a.legalEntityId(),
                Map.of("validTo", validTo.toString())));
        return store.find(id).orElseThrow();
    }

    @AttTransactional(readOnly = true)
    public List<AgreementRow> list(UUID legalEntityId) {
        require(AttendancePermissions.POLICY_VIEW, legalEntityId);
        return store.ofLegalEntity(legalEntityId);
    }

    /** The agreement in force for the legal entity on {@code date}; no permission check (runs in the caller's tx). */
    public Optional<AgreementRow> inForce(UUID legalEntityId, LocalDate date) {
        return legalEntityId == null || date == null ? Optional.empty() : store.inForce(legalEntityId, date);
    }

    // =========================================================================================== helpers

    private void checkDocument(UUID legalEntityId, UUID documentId) {
        if (documentId == null) {
            throw ApiException.unprocessable("ot-agreement-document-required",
                    "Attach the signed agreement (a document of type " + DOCUMENT_TYPE + ")");
        }
        DocumentView d = documents.getObject().find(documentId).orElse(null);
        if (d == null || !DOCUMENT_TYPE.equals(d.documentTypeCode()) || !legalEntityId.equals(d.ownerEntityId())
                || !Set.of("PENDING_SCAN", "ACTIVE").contains(d.status())) {
            throw ApiException.unprocessable("invalid-ot-agreement-document", "Document " + documentId
                    + " is not an overtime agreement file of this legal entity");
        }
    }

    private void require(String permission, UUID legalEntityId) {
        if (legalEntityId == null || !authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "legal-entity-not-in-scope",
                    "Legal entity " + legalEntityId + " is outside your data scope");
        }
    }
}
