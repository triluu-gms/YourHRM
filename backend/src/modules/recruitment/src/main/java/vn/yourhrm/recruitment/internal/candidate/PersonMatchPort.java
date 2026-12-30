package vn.yourhrm.recruitment.internal.candidate;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Port to People's person / employee match (interface C14, BR-REC-023/051): is this candidate a current or former
 * employee of the tenant, and is the person flagged "not eligible for rehire"? People's published API has no such
 * method yet (only {@code EmployeeDirectory} by employment id), so the default adapter {@link UnavailablePersonMatch}
 * answers "no match"; the People adapter replaces it once People publishes C14 (REC-INTEGRATE).
 *
 * <p>Inputs are the candidate's normalised identifiers, passed in memory only (never logged).
 */
public interface PersonMatchPort {

    /** What is known about the candidate (any may be null). */
    record MatchQuery(String emailNormalised, String phoneNormalised, String idDocNormalised, String fullName,
            LocalDate birthDate) {
    }

    /**
     * A matching person.
     *
     * @param employmentStatus CURRENT (an active employment today) or FORMER
     * @param matchedOn        EMAIL, PHONE, ID_DOC, NAME_DOB
     */
    record PersonMatch(UUID personId, UUID employmentId, UUID legalEntityId, String employmentStatus,
            boolean rehireIneligible, List<String> matchedOn) {
    }

    /** True when a real People adapter answers (false: the stub; the UI then says the employee check was not run). */
    boolean available();

    List<PersonMatch> match(MatchQuery query);
}
