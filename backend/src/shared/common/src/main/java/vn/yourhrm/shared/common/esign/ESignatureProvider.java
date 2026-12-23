package vn.yourhrm.shared.common.esign;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Port of an e-signature service (BR-CORE-103, BR-SAAS-063; e-Transactions Law 2023, Decree 23/2025 [verify-legal]).
 * Implemented by the SaaS integration layer per licensed provider (vendor open: Q-06); Core's document service sends a
 * PDF, polls the status and stores the signed file with the certificate evidence. No implementation in Phase 2: Core
 * answers 503 {@code esign-unavailable}.
 *
 * <p>Implementations must keep the file and signer data in Vietnam (BR-SAAS-024) and never log the document content.
 */
public interface ESignatureProvider {

    String SENT = "SENT";
    String SIGNED = "SIGNED";
    String DECLINED = "DECLINED";
    String EXPIRED = "EXPIRED";
    String FAILED = "FAILED";

    /** Provider code stored with each request ({@code VNPT_SMARTCA}, {@code FPT_CA}, …). */
    String code();

    /** Sends the PDF for signing; returns the provider's envelope reference. */
    String send(SendRequest request);

    /** The envelope's state ({@link #SENT}, {@link #SIGNED}, {@link #DECLINED}, {@link #EXPIRED}, {@link #FAILED}). */
    Status status(UUID tenantId, String providerRef);

    /** The signed PDF and evidence of a SIGNED envelope. */
    SignedDocument fetchSigned(UUID tenantId, String providerRef);

    /** Withdraws an envelope that is still SENT (no-op when already finished). */
    void cancel(UUID tenantId, String providerRef);

    /**
     * @param requestId the caller's request id (idempotency key at the provider)
     * @param signers   in signing order
     */
    record SendRequest(UUID tenantId, UUID requestId, String title, String fileName, byte[] pdf, List<Signer> signers,
            String message) {
    }

    record Signer(int order, String name, String email) {
    }

    record SignerStatus(String email, String status, Instant signedAt, String declineReason) {
    }

    record Status(String state, List<SignerStatus> signers, String reason) {
    }

    /**
     * @param certificates one per signature: subject, issuer, serial number, validity, signing time (no private data)
     * @param auditTrail   the provider's event log of the envelope
     */
    record SignedDocument(String fileName, byte[] pdf, List<Map<String, String>> certificates,
            List<Map<String, String>> auditTrail) {
    }
}
