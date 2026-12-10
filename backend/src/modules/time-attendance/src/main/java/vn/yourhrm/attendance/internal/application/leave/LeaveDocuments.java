package vn.yourhrm.attendance.internal.application.leave;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.core.api.DocumentOwnerResolver;
import vn.yourhrm.core.api.DocumentTypeCatalogue;
import vn.yourhrm.core.api.DocumentTypeDefinition;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.Documents.DocumentView;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Supporting documents of leave requests (BR-ATT-062/063, ATT-061): the SI sick-leave certificate (C65 / giấy ra
 * viện), the child's birth certificate, the medical confirmation of a prenatal visit, etc. Files are stored through
 * Core's document service ({@code POST /api/v1/core/documents}, type {@value #EVIDENCE}) <em>before</em> the request
 * exists, so they belong to the employment: uploading needs {@code att.leave_request.create} and viewing
 * {@code att.leave_request.view} on that employment (SELF scope for the employee on ESS). A request cites them in
 * {@code attachment_document_ids}; on submit every id must be such a document of the same employment.
 */
@Component
public class LeaveDocuments implements DocumentTypeCatalogue, DocumentOwnerResolver {

    public static final String EVIDENCE = "ATT_LEAVE_EVIDENCE";
    public static final String OWNER = "att.employment_leave_evidence";
    static final int MAX_ATTACHMENTS = 10;

    private final PunchStore punches;
    private final BusinessClock clock;
    /** Lazy: Core's document service itself collects this bean as a catalogue and resolver. */
    private final ObjectProvider<Documents> documents;

    public LeaveDocuments(PunchStore punches, BusinessClock clock, ObjectProvider<Documents> documents) {
        this.punches = punches;
        this.clock = clock;
        this.documents = documents;
    }

    @Override
    public String module() {
        return "att";
    }

    @Override
    public List<DocumentTypeDefinition> documentTypes() {
        return List.of(new DocumentTypeDefinition(EVIDENCE, "att", OWNER,
                "Giấy tờ kèm đơn nghỉ (giấy chứng nhận nghỉ hưởng BHXH, giấy khai sinh ...)",
                "Leave evidence (SI sick-leave certificate, birth certificate ...)", "RESTRICTED", "EMPLOYEE_FILE",
                AttendancePermissions.LEAVE_REQUEST_VIEW, AttendancePermissions.LEAVE_REQUEST_CREATE,
                Set.of("application/pdf", "image/jpeg", "image/png"), null));
    }

    @Override
    public Set<String> ownerEntityTypes() {
        return Set.of(OWNER);
    }

    /** The owner id is the employment: its placement today decides the data scope. */
    @Override
    @AttTransactional(readOnly = true)
    public Optional<AuthorizationTarget> target(String ownerEntityType, UUID ownerEntityId) {
        return punches.placement(ownerEntityId, clock.today())
                .map(p -> new AuthorizationTarget.Employee(ownerEntityId, p.legalEntityId(), p.orgUnitId(),
                        p.locationId()));
    }

    /**
     * Checks the documents a request cites: at most {@value #MAX_ATTACHMENTS}, each a leave-evidence document of
     * {@code employmentId} visible to the caller and not quarantined (a file still being scanned is accepted; Core
     * serves it only once clean).
     */
    public void check(UUID employmentId, List<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return;
        }
        if (ids.size() > MAX_ATTACHMENTS) {
            throw ApiException.unprocessable("too-many-attachments", "At most " + MAX_ATTACHMENTS + " files");
        }
        Documents docs = documents.getObject();
        for (UUID id : new HashSet<>(ids)) {
            DocumentView d;
            try {
                d = id == null ? null : docs.get(id);
            } catch (ApiException e) {
                d = null;
            }
            if (d == null || !EVIDENCE.equals(d.documentTypeCode()) || !employmentId.equals(d.ownerEntityId())
                    || !Set.of("PENDING_SCAN", "ACTIVE").contains(d.status())) {
                throw ApiException.unprocessable("invalid-attachment", "Attachment " + id
                        + " is not a leave document of this employee uploaded for the request");
            }
        }
    }
}
