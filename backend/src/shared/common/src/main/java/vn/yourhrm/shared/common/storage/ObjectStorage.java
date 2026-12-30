package vn.yourhrm.shared.common.storage;

import java.net.URI;
import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;

/**
 * SPI of the SaaS object storage (BR-CORE-100, PR-16, ADR-0015), implemented by the SaaS module: VN-hosted buckets,
 * tenant prefixes, KMS encryption at rest, antivirus scanning and short-lived signed URLs. Only Core's document
 * service talks to it; other modules store files through Core.
 *
 * <p>Every key starts with {@code <tenantId>/}; the store refuses keys outside the tenant's prefix. Each stored upload
 * is scanned asynchronously and the result is reported back to Core ({@code core.api.DocumentScanResults}).
 */
public interface ObjectStorage {

    /**
     * Stores {@code content} under {@code objectKey}.
     *
     * @param scan queue an antivirus scan whose result is reported back (false for files the platform generated)
     */
    void put(UUID tenantId, String objectKey, String contentType, byte[] content, boolean scan);

    /** The stored bytes (for Core's own processing, e.g. parsing an import file or rendering a template). */
    byte[] get(UUID tenantId, String objectKey);

    /** A signed download URL valid for {@code ttl} (at most 15 minutes, NFR-CORE-010); expired URLs are refused. */
    URI signedDownloadUrl(UUID tenantId, String objectKey, String fileName, String contentType, Duration ttl);

    /**
     * Whether this store scans the uploads it is asked to scan ({@link #put} with {@code scan = true}) with a real
     * antivirus engine and reports the result to Core. A production profile without Core's own scanner refuses to
     * start unless this is true and the Security Officer accepted that scanner (CORE-P2C-05). Default false: the
     * dev / test stores only simulate the scan.
     */
    default boolean scansUploads() {
        return false;
    }

    /**
     * Whether this store offers write-once (WORM) objects with an object-lock retention in compliance mode (S3 Object
     * Lock or equivalent, in the second VN data centre). Required for the export of the audit chain anchors
     * (BR-CORE-092, ADR-0027 decision 4). The production adapter is open infrastructure work.
     */
    default boolean supportsObjectLock() {
        return false;
    }

    /**
     * Stores {@code content} write-once under {@code objectKey}: neither overwritten nor deleted by anyone (operators
     * included) before {@code retainUntil}. Storing the same bytes again under a locked key is a no-op; different
     * bytes are refused with {@link IllegalStateException}.
     *
     * @throws UnsupportedOperationException when {@link #supportsObjectLock()} is false
     */
    default void putLocked(UUID tenantId, String objectKey, String contentType, byte[] content, LocalDate retainUntil) {
        throw new UnsupportedOperationException("This object storage has no object lock (WORM) mode");
    }

    /**
     * Deletes an object (document retention purge, BR-CORE-104). A locked object is refused before its retention date
     * with {@link IllegalStateException}; a missing object is not an error.
     *
     * @throws UnsupportedOperationException when the store cannot delete
     */
    default void delete(UUID tenantId, String objectKey) {
        throw new UnsupportedOperationException("This object storage cannot delete objects");
    }

    /**
     * Deletes the objects whose key starts with {@code prefix} (itself under {@code <tenantId>/}); returns how many were
     * deleted, or -1 when the store cannot delete (the tenant purge then reports the prefix as not purged). Used by the
     * tenant purge (BR-SAAS-019) and the expiry of export files (BR-SAAS-018 / 053).
     */
    default int deletePrefix(UUID tenantId, String prefix) {
        return -1;
    }
}
