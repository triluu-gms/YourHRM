package vn.yourhrm.attendance.internal.application.timesheet;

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
 * Supporting files of attendance correction requests (BR-ATT-036; BRD review 2026-12-07 §3.3): a client's
 * confirmation of on-site work, a travel order, etc. As for leave evidence ({@code LeaveDocuments}), the files are
 * stored through Core's document service ({@code POST /api/v1/core/documents}, type {@value #EVIDENCE}) <em>before</em>
 * the request exists, owned by the employment, and the request cites them in
 * {@code timesheet_correction.attachment_document_ids}; every id must be such a document of the same employment. So
 * the HR and payroll views of the correction show them ({@code /timesheet-corrections/{id}/attachments}, read with
 * {@code att.timesheet.view} on the employment), not only the approver's workflow task.
 *
 * <p>Uploading and opening one's own files needs {@code att.timesheet_correction.request} on the employment (SELF scope
 * for the employee on ESS), which is why that is also the type's view permission: the ESS role deliberately has no
 * {@code att.timesheet.view}.
 */
@Component
public class CorrectionDocuments implements DocumentTypeCatalogue, DocumentOwnerResolver {

    public static final String EVIDENCE = "ATT_CORRECTION_EVIDENCE";
    public static final String OWNER = "att.employment_correction_evidence";
    static final int MAX_ATTACHMENTS = 10;

    private final PunchStore punches;
    private final BusinessClock clock;
    /** Lazy: Core's document service itself collects this bean as a catalogue and resolver. */
    private final ObjectProvider<Documents> documents;

    public CorrectionDocuments(PunchStore punches, BusinessClock clock, ObjectProvider<Documents> documents) {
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
                "Giấy tờ kèm yêu cầu điều chỉnh chấm công (xác nhận làm việc tại khách hàng, lệnh công tác ...)",
                "Attendance correction evidence (client confirmation, travel order ...)", "CONFIDENTIAL",
                "EMPLOYEE_FILE", AttendancePermissions.TIMESHEET_CORRECTION_REQUEST,
                AttendancePermissions.TIMESHEET_CORRECTION_REQUEST, null, null));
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
     * Checks the documents a request cites: at most {@value #MAX_ATTACHMENTS}, distinct, each a correction-evidence
     * document of {@code employmentId} that is not quarantined (a file still being scanned is accepted; Core serves it
     * only once clean). The caller has already been authorised on the employment, so the metadata is read without a
     * second user check. Returns the ids in the order given, without duplicates.
     */
    public List<UUID> check(UUID employmentId, List<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<UUID> distinct = ids.stream().distinct().toList();
        if (distinct.size() > MAX_ATTACHMENTS) {
            throw ApiException.unprocessable("too-many-attachments", "At most " + MAX_ATTACHMENTS + " files");
        }
        Documents docs = documents.getObject();
        for (UUID id : new HashSet<>(distinct)) {
            DocumentView d = id == null ? null : docs.find(id).orElse(null);
            if (d == null || !EVIDENCE.equals(d.documentTypeCode()) || !employmentId.equals(d.ownerEntityId())
                    || !Set.of("PENDING_SCAN", "ACTIVE").contains(d.status())) {
                throw ApiException.unprocessable("invalid-attachment", "Attachment " + id
                        + " is not a correction document of this employee uploaded for the request");
            }
        }
        return distinct;
    }
}
