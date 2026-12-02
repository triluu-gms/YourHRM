package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Read API of the identity data a statutory declaration carries (Payroll's VSS files D02-LT / TK1-TS, BR-PAY-047;
 * later PIT certificates): name, birth date, gender, nationality and the decrypted P3 identifiers (national id, SI
 * number, personal tax code). A system interface like {@link PayeeBankAccounts}: the calling module authorises its own
 * operation and must never log, publish or persist the values outside the declaration file it builds. Every person
 * revealed is recorded as a sensitive read (BR-PPL-044). Runs in the caller's tenant context.
 */
public interface StatutoryIdentities {

    /**
     * @param nationalIdType CCCD, CMND or PASSPORT
     * @param siNumber       mã số BHXH, null when the person has none yet (TK1-TS registration)
     * @param hiFacilityCode initial health-care facility (nơi KCB ban đầu)
     */
    record Identity(UUID personId, String fullName, LocalDate birthDate, String genderCode, String nationalityCode,
            String nationalIdType, String nationalId, String siNumber, String taxCode, String hiFacilityCode) {
    }

    /**
     * The identities of the persons, by person id; unknown or anonymised persons are left out.
     *
     * @param purpose        what the caller builds, e.g. {@code pay.D02_LT} (the audit records the person and the legal
     *                       entity)
     * @param legalEntityId  the legal entity the declaration is for (audit)
     */
    Map<UUID, Identity> identities(Collection<UUID> personIds, String purpose, UUID legalEntityId);
}
