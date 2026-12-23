package vn.yourhrm.payroll.internal.application.pitsign;

import java.util.UUID;

/**
 * Port: transmits a signed PIT withholding certificate, or the cancellation notice of one, to the tax authority
 * (BR-PAY-059 Phase 2; direct GDT submission, decision R2-01 places it in P2, {@code [verify-legal]} format and
 * channel). Without a bean transmission answers 503.
 *
 * <p>PAY-INTEGRATE: SaaS, the GDT / T-VAN connector of the integration hub; until then only the fake adapter
 * ({@code yhrm.payroll.pit-sign.adapter=fake}) exists.
 */
public interface TaxAuthorityGateway {

    String SENT = "SENT";
    String ACCEPTED = "ACCEPTED";
    String REJECTED = "REJECTED";

    String name();

    /**
     * @param kind     ISSUE (the signed XML) or CANCEL (number and reason, no XML)
     * @param number   symbol and number of the certificate
     */
    record TransmitRequest(UUID tenantId, UUID certificateId, UUID legalEntityId, String leTaxCode,
            String taxAuthorityCode, String kind, String number, byte[] signedXml, String reason) {
    }

    /** @param state SENT (answer later, {@link #status}), ACCEPTED or REJECTED */
    record TransmitOutcome(String state, String reference, String message) {
    }

    TransmitOutcome transmit(TransmitRequest request);

    TransmitOutcome status(UUID tenantId, String reference);
}
