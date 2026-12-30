package vn.yourhrm.people.internal.application.documents;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Registration of a signed e-labour contract on the national e-labour-contract platform (BR-PPL-058, C3; Decree
 * 337/2025 [verify-legal]). PPL-INTEGRATE: SaaS connector hub (SaaS Q6, platform API not published yet). Without a
 * bean, registration stays PENDING when the tenant setting {@code hr.esign.national_platform} asks for it.
 * The payload is minimal: the platform receives the signed PDF and the contract's key terms, never other PII.
 */
public interface NationalContractRegistry {

    record Registration(UUID tenantId, UUID envelopeId, UUID legalEntityId, String contractNo, String contractType,
            LocalDate startDate, LocalDate endDate, byte[] signedPdf) {
    }

    /** Returns the platform reference; throws on a rejected registration (the message is stored as error code). */
    String register(Registration registration);
}
