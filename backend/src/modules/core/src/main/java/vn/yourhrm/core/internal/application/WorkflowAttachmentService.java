package vn.yourhrm.core.internal.application;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.DocumentTypeDefinition;
import vn.yourhrm.core.api.Documents.DocumentView;
import vn.yourhrm.core.api.Documents.DownloadLink;
import vn.yourhrm.core.api.Documents.Upload;
import vn.yourhrm.core.internal.application.WorkflowEngine.Instance;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Files attached to approval actions and comments (BR-CORE-054, US-CORE-054): stored through the document service as
 * {@link CoreDocumentTypes#WORKFLOW_ATTACHMENT} documents owned by the workflow instance, so the tenant's upload
 * limits (size, media types, content sniffing), the antivirus scan and the download audit apply. Only the requester
 * and the request's approvers add files; everyone who may see the request may download them. The action that cites
 * a file records its id in the immutable trail ({@code workflow_action_log.attachment_doc_ids}); the upload itself is
 * row-audited on {@code core.document}.
 */
@Service
public class WorkflowAttachmentService {

    private final WorkflowQueryService queries;
    private final DocumentService documents;
    private final DocumentTypeRegistry types;

    public WorkflowAttachmentService(WorkflowQueryService queries, DocumentService documents,
            DocumentTypeRegistry types) {
        this.queries = queries;
        this.documents = documents;
        this.types = types;
    }

    /** Uploads a file to the request; it can be cited by an action once uploaded (and downloaded once scanned). */
    @Transactional
    public DocumentView upload(UUID instanceId, String fileName, String mediaType, byte[] content) {
        Instance inst = queries.visible(instanceId, true);
        DocumentTypeDefinition type = types.find(CoreDocumentTypes.WORKFLOW_ATTACHMENT).orElseThrow();
        UUID id = documents.storeUpload(type, new Upload(CoreDocumentTypes.WORKFLOW_ATTACHMENT, inst.id(),
                inst.legalEntityId(), null, null, null, fileName, mediaType, content), true);
        return documents.find(id).orElseThrow();
    }

    @Transactional(readOnly = true)
    public List<DocumentView> list(UUID instanceId) {
        queries.visible(instanceId, false);
        return documents.listTrusted(CoreDocumentTypes.WORKFLOW_INSTANCE, instanceId).stream()
                .filter(d -> CoreDocumentTypes.WORKFLOW_ATTACHMENT.equals(d.documentTypeCode())).toList();
    }

    /** A short-lived link to a clean attachment of a request the caller may see (audited: CONFIDENTIAL). */
    @Transactional
    public DownloadLink downloadLink(UUID instanceId, UUID documentId) {
        queries.visible(instanceId, false);
        DocumentView d = documents.find(documentId)
                .filter(x -> CoreDocumentTypes.WORKFLOW_ATTACHMENT.equals(x.documentTypeCode())
                        && instanceId.equals(x.ownerEntityId()))
                .orElseThrow(() -> ApiException.notFound("Attachment", documentId));
        return documents.trustedLink(d.id(), null);
    }
}
