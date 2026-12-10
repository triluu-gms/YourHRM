package vn.yourhrm.core.internal.application;

import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.shared.common.delivery.EmailAttachments;
import vn.yourhrm.shared.common.error.ApiException;

/** The current clean version of an attached document, for the SaaS e-mail adapter (payslip exception, R2-17). */
@Component
class CoreEmailAttachments implements EmailAttachments {

    private final DocumentService documents;

    CoreEmailAttachments(DocumentService documents) {
        this.documents = documents;
    }

    @Override
    @Transactional(readOnly = true)
    public byte[] content(UUID documentId) {
        int version = documents.find(documentId)
                .orElseThrow(() -> ApiException.notFound("document", documentId)).currentVersionNo();
        return documents.content(documentId, version);
    }
}
