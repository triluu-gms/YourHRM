package vn.yourhrm.core.api;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The document service (BR-CORE-100/101, interface P-21): every module stores files through it. Files live in the
 * SaaS object storage under the tenant's prefix; Core keeps the metadata, the versions and the access rules. A new
 * file or version is usable only after its antivirus scan came back clean.
 *
 * <p>Each call checks the current user against the document type's permissions on the owner record.
 */
public interface Documents {

    /**
     * @param ownerEntityId   the owner record; required (attach after creating the record)
     * @param legalEntityId   the owner's legal entity (scope fallback and filtering), optional
     * @param subjectPersonId the person the file is about (DSR fan-out), optional
     * @param confidentiality null = the type's default
     */
    record Upload(String documentTypeCode, UUID ownerEntityId, UUID legalEntityId, UUID subjectPersonId, String title,
            String confidentiality, String fileName, String mediaType, byte[] content) {

        public Upload {
            Objects.requireNonNull(documentTypeCode, "documentTypeCode");
            Objects.requireNonNull(ownerEntityId, "ownerEntityId");
            Objects.requireNonNull(content, "content");
        }
    }

    record DocumentVersionView(int versionNo, String fileName, String mediaType, long sizeBytes, String sha256,
            String source, String scanStatus, Instant createdAt, UUID uploadedBy) {
    }

    record DocumentView(UUID id, String documentTypeCode, String ownerModule, String ownerEntityType,
            UUID ownerEntityId, UUID legalEntityId, String title, String confidentiality, String retentionClass,
            String status, int currentVersionNo, List<DocumentVersionView> versions) {
    }

    record DownloadLink(URI url, Instant expiresAt, String fileName) {
    }

    DocumentView upload(Upload upload);

    /** A new version of the file; the previous versions stay available. */
    DocumentView addVersion(UUID documentId, String fileName, String mediaType, byte[] content);

    DocumentView get(UUID documentId);

    List<DocumentView> list(String ownerEntityType, UUID ownerEntityId);

    /** A short-lived signed URL of a clean version (null = current); confidential downloads are audited. */
    DownloadLink downloadLink(UUID documentId, Integer versionNo);

    /**
     * The bytes of a clean or generated version, for the owning module's own server-side processing (e.g. Payroll
     * encrypts a generated payslip PDF before e-mailing it, US-PAY-096; merges payslips into a print batch,
     * US-PAY-097). No user access check: the calling module has authorised its action; it must only read documents of
     * the types it owns.
     */
    byte[] content(UUID documentId, int versionNo);

    /**
     * Metadata of a document without the user check, for the owning module's own server-side checks after it
     * authorised the caller on the owner record (e.g. T&amp;A checks that a correction request cites evidence of the
     * same employment). Must only be used for documents of the types the calling module owns.
     */
    Optional<DocumentView> find(UUID documentId);

    /**
     * A short-lived signed URL of a clean version (null = current) without the owner-record check, for the owning
     * module after it authorised the caller itself on a record the file belongs to (e.g. T&amp;A: the line manager of
     * the employment opens the evidence of a leave request, ATT-061). The scan, TTL and download audit rules apply as
     * for {@link #downloadLink}. Must only be used for documents of the types the calling module owns.
     */
    DownloadLink trustedLink(UUID documentId, Integer versionNo);

    /**
     * Stores a user upload without the owner-record check, for the owning module after it authorised the caller itself
     * (e.g. Recruitment: the career-site service account or an employee applying on the internal board attaches a CV
     * to the candidate profile the application intake created). Validated and antivirus-scanned like {@link #upload}.
     * Must only be used for documents of the types the calling module owns.
     */
    DocumentView trustedUpload(Upload upload);

    /**
     * Stores a file the calling module produced itself (not a user upload): ACTIVE at once, no antivirus scan, no
     * owner-record access check (the calling module has authorised its action), the type's default confidentiality.
     * For document types the calling module owns (e.g. the encrypted payslip of an e-mail, a payslip print batch).
     */
    DocumentView storeProduced(Upload upload);
}
