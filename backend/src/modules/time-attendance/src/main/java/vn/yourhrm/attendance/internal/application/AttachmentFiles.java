package vn.yourhrm.attendance.internal.application;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.Documents;
import vn.yourhrm.core.api.Documents.DocumentView;
import vn.yourhrm.core.api.Documents.DocumentVersionView;
import vn.yourhrm.core.api.Documents.DownloadLink;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The files a T&amp;A request cites ({@code attachment_document_ids} of a leave request or a correction), shown and
 * opened by users T&amp;A has authorised on the request itself (ATT-061: the line manager of the employment; BR-ATT-036:
 * HR and payroll viewing a correction). The caller's service checks the request's data scope first; this component
 * then reads the metadata and signs the link through Core without a second owner-record check, and audits each
 * download with the basis of access. Only documents cited by the request are served.
 */
@Component
public class AttachmentFiles {

    /** A cited file; {@code downloadable} once the antivirus scan came back clean. */
    public record FileView(UUID id, String title, String fileName, String mediaType, Long sizeBytes, String status,
            String scanStatus, Instant uploadedAt, boolean downloadable) {
    }

    private final ObjectProvider<Documents> documents;
    private final AuditLog audit;

    public AttachmentFiles(ObjectProvider<Documents> documents, AuditLog audit) {
        this.documents = documents;
        this.audit = audit;
    }

    /** The cited files that still exist (a purged one is left out), in the order cited. */
    public List<FileView> list(List<UUID> cited) {
        if (cited == null || cited.isEmpty()) {
            return List.of();
        }
        Documents docs = documents.getObject();
        return cited.stream().distinct().map(docs::find).flatMap(Optional::stream)
                .filter(d -> !"PURGED".equals(d.status())).map(AttachmentFiles::view).toList();
    }

    /**
     * A short-lived link to a cited file, audited ({@code DOWNLOAD_ATTACHMENT} on the request, with the access basis).
     *
     * @param objectType the request's audit object type, e.g. {@code leave_request}
     * @param basis      why the caller may open it, e.g. {@code LINE_MANAGER} or {@code LEAVE_REQUEST_VIEW}
     */
    public DownloadLink link(List<UUID> cited, UUID documentId, String objectType, UUID objectId, UUID legalEntityId,
            UUID employmentId, String basis) {
        if (cited == null || !cited.contains(documentId)) {
            throw ApiException.notFound("Attachment", documentId);
        }
        DownloadLink link = documents.getObject().trustedLink(documentId, null);
        audit.record(new BusinessAction("DOWNLOAD_ATTACHMENT", "att", objectType, objectId, legalEntityId,
                Map.of("documentId", documentId.toString(), "employmentId", employmentId.toString(), "basis",
                        basis)));
        return link;
    }

    static FileView view(DocumentView d) {
        DocumentVersionView v = d.versions() == null ? null : d.versions().stream()
                .filter(x -> x.versionNo() == d.currentVersionNo()).findFirst()
                .orElse(d.versions().isEmpty() ? null : d.versions().getLast());
        String scan = v == null ? null : v.scanStatus();
        boolean ok = "ACTIVE".equals(d.status()) && ("CLEAN".equals(scan) || "SKIPPED".equals(scan));
        return new FileView(d.id(), Objects.requireNonNullElse(d.title(), v == null ? null : v.fileName()),
                v == null ? null : v.fileName(), v == null ? null : v.mediaType(), v == null ? null : v.sizeBytes(),
                d.status(), scan, v == null ? null : v.createdAt(), ok);
    }
}
