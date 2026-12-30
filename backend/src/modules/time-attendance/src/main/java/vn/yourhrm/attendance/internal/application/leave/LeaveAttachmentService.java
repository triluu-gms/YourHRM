package vn.yourhrm.attendance.internal.application.leave;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.AttachmentFiles;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.RequestRow;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.core.api.Documents.DownloadLink;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The supporting files of a leave request for the line manager who approves it (ATT-061, BRD review 2026-12-07 §3.3).
 * Core's document service lets only holders of {@code att.leave_request.view} open leave evidence; the line manager
 * holds instead {@code att.leave_request.view_attachment} through Core's derived LINE_MANAGER role, whose data scope is
 * the org units they manage (with the subtree). Access is decided on the employment as placed on the request's start
 * date (the unit whose manager the workflow asked to approve); every download is audited with its basis.
 */
@Service
public class LeaveAttachmentService {

    static final String BASIS_VIEW = "LEAVE_REQUEST_VIEW";
    static final String BASIS_MANAGER = "LEAVE_REQUEST_VIEW_ATTACHMENT";

    private final LeaveStore store;
    private final PunchStore punches;
    private final AuthorizationService authz;
    private final AttachmentFiles files;

    public LeaveAttachmentService(LeaveStore store, PunchStore punches, AuthorizationService authz,
            AttachmentFiles files) {
        this.store = store;
        this.punches = punches;
        this.authz = authz;
        this.files = files;
    }

    @AttTransactional(readOnly = true)
    public List<AttachmentFiles.FileView> list(UUID requestId) {
        Access a = access(requestId);
        return files.list(a.request().attachmentDocumentIds());
    }

    @AttTransactional
    public DownloadLink link(UUID requestId, UUID documentId) {
        Access a = access(requestId);
        RequestRow r = a.request();
        return files.link(r.attachmentDocumentIds(), documentId, "leave_request", r.id(), r.legalEntityId(),
                r.employmentId(), a.basis());
    }

    private record Access(RequestRow request, String basis) {
    }

    private Access access(UUID requestId) {
        RequestRow r = store.request(requestId).orElseThrow(() -> ApiException.notFound("Leave request", requestId));
        AuthorizationTarget target = punches.placement(r.employmentId(), r.startDate())
                .<AuthorizationTarget>map(p -> new AuthorizationTarget.Employee(r.employmentId(), p.legalEntityId(),
                        p.orgUnitId(), p.locationId()))
                .orElse(new AuthorizationTarget.Employee(r.employmentId(), r.legalEntityId(), r.orgUnitId(), null));
        if (authz.can(AttendancePermissions.LEAVE_REQUEST_VIEW, target, r.startDate())) {
            return new Access(r, BASIS_VIEW);
        }
        if (authz.can(AttendancePermissions.LEAVE_REQUEST_VIEW_ATTACHMENT, target, r.startDate())) {
            return new Access(r, BASIS_MANAGER);
        }
        // outside the caller's scope: the request does not exist for them
        throw ApiException.notFound("Leave request", requestId);
    }
}
