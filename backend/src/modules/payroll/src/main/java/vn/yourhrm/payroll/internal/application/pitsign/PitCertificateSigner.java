package vn.yourhrm.payroll.internal.application.pitsign;

import java.time.Instant;
import java.util.UUID;

/**
 * Port: signs the data XML of a PIT withholding certificate with the legal entity's organisation certificate
 * (BR-PAY-059 Phase 2, {@code [verify-legal]} Nghị định 70/2025). Without a bean signing answers 503.
 *
 * <p>PAY-INTEGRATE: Core/SaaS, Core's {@code ESignService} (BR-CORE-103) is internal to Core and envelope-based
 * (people sign a PDF by e-mail); an organisation-seal signing of an XML through {@code vn.yourhrm.core.api} (or the
 * SaaS e-signature service) is needed, then an adapter of this port over it. Until then only the fake adapter
 * ({@code yhrm.payroll.pit-sign.adapter=fake}) exists.
 */
public interface PitCertificateSigner {

    String PENDING = "PENDING";
    String SIGNED = "SIGNED";
    String FAILED = "FAILED";

    /** The adapter name stored with each request. */
    String name();

    /**
     * @param leTaxCode the legal entity's tax code (the organisation certificate's subject)
     */
    record SignRequest(UUID tenantId, UUID certificateId, UUID legalEntityId, String leTaxCode, String fileName,
            byte[] xml) {
    }

    /**
     * @param state         PENDING (asynchronous, ask again with {@link #status}), SIGNED or FAILED
     * @param signedXml     the signed XML when SIGNED
     * @param signerSubject the subject of the certificate that signed
     */
    record SignOutcome(String state, String providerRef, byte[] signedXml, String signerSubject, Instant signedAt,
            String message) {
    }

    SignOutcome sign(SignRequest request);

    SignOutcome status(UUID tenantId, String providerRef);
}
