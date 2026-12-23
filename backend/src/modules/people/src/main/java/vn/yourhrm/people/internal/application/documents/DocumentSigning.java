package vn.yourhrm.people.internal.application.documents;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * People's port to the platform e-signature service (BR-PPL-058 / 134, IN-25). PPL-INTEGRATE: Dev4 core-p2
 * (BR-CORE-103) — the shape mirrors {@code vn.yourhrm.shared.common.esign.ESignatureProvider} of branch
 * {@code dev4/core-p2-audit-retention} (send / status / fetchSigned / cancel, states SENT / SIGNED / DECLINED /
 * EXPIRED / FAILED, per-signer status); once integrated an adapter delegates to Core's e-signature service. Without a
 * bean People answers 503 {@code esign-unavailable}. Tests register a fake.
 */
public interface DocumentSigning {

    String SENT = "SENT";
    String SIGNED = "SIGNED";
    String DECLINED = "DECLINED";
    String EXPIRED = "EXPIRED";
    String FAILED = "FAILED";

    /** Provider code stored on the envelope. */
    String code();

    /** Sends the PDF for signing in signer order; returns the provider's envelope reference. */
    String send(SendRequest request);

    Status status(UUID tenantId, String providerRef);

    /** The signed PDF and the certificate evidence of a SIGNED envelope. */
    SignedDocument fetchSigned(UUID tenantId, String providerRef);

    void cancel(UUID tenantId, String providerRef);

    /**
     * @param role EMPLOYEE (personal signature) or EMPLOYER (the organisation's certificate, BR-PPL-134)
     */
    record Signer(int order, String role, String name, String email) {
    }

    record SendRequest(UUID tenantId, UUID requestId, String title, String fileName, byte[] pdf, List<Signer> signers,
            String message) {
    }

    record SignerStatus(String email, String status, Instant signedAt, String declineReason) {
    }

    record Status(String state, List<SignerStatus> signers, String reason) {
    }

    record SignedDocument(String fileName, byte[] pdf, List<Map<String, String>> certificates,
            List<Map<String, String>> auditTrail) {
    }
}
