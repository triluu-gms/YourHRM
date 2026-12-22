package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * {@code people.IdentityVerified} (BR-PPL-012, IN-26, Dev2 ppl-p2): a VNeID check of a person finished. Field NAMES
 * only (D7): the identity values read from the chip / QR are never published, stored or logged.
 *
 * @param method           VNEID_QR or VNEID_NFC
 * @param outcome          VERIFIED, MISMATCH or FAILED
 * @param mismatchedFields names of the person fields that differ from the VNeID data
 */
public record IdentityVerified(UUID tenantId, UUID personId, UUID verificationId, String method, int assuranceLevel,
        String outcome, List<String> mismatchedFields, LocalDate effectiveDate) implements PeopleEvent {

    public IdentityVerified {
        mismatchedFields = List.copyOf(mismatchedFields);
    }

    @Override
    public String eventType() {
        return "people.IdentityVerified";
    }

    @Override
    public UUID legalEntityId() {
        return null;
    }

    @Override
    public UUID employmentId() {
        return null;
    }
}
