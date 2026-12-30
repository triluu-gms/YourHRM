package vn.yourhrm.people.internal.application.profile;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Port of the VNeID identity connector (BR-PPL-012, IN-26; Decree 69/2024 electronic identification
 * {@code [verify-legal]}), Dev2 ppl-p2. The client app captures the data (the QR on the chip-based CCCD, or the chip
 * read over NFC through the VNeID SDK) and People sends it here; the connector validates it with the national
 * identification system and returns the identity it vouches for. People compares it with the person in memory and
 * stores only the outcome and the field names.
 *
 * <p>SAAS-P2C-09 (decision-log §21): the VNeID provider is still to be chosen {@code [vendor]}; the SaaS connector hub
 * implements this port once it is (data kept in Vietnam, no logging of identity values). Until then no bean exists in
 * production and the API answers 503 {@code vneid-unavailable} (never a simulated success); tests use a fake that
 * parses the CCCD QR text.
 */
public interface VneidConnector {

    /** VNEID_QR or VNEID_NFC. */
    record VerifyRequest(UUID tenantId, UUID verificationId, String method, String capturedData) {

        @Override
        public String toString() {
            return "VerifyRequest[" + tenantId + ", " + verificationId + ", " + method + ", <captured data>]";
        }
    }

    /**
     * The identity the national system vouches for (never stored, never logged).
     *
     * @param genderCode M or F
     */
    record Identity(String nationalId, String fullName, LocalDate birthDate, String genderCode) {

        @Override
        public String toString() {
            return "Identity[<redacted>]";
        }
    }

    /**
     * @param identity null when {@code ok} is false
     * @param level    electronic identification level (2 for the chip / VNeID app)
     */
    record Result(boolean ok, Identity identity, int level, String providerRef, String failureReason) {
    }

    String code();

    Result verify(VerifyRequest request);
}
