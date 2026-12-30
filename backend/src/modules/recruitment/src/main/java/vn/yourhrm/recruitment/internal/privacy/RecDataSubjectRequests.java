package vn.yourhrm.recruitment.internal.privacy;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.privacy.CandidatePrivacyService.Anonymised;
import vn.yourhrm.recruitment.internal.privacy.CandidatePrivacyService.Hold;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Recruitment's part of a data-subject request on a CANDIDATE (BR-REC-060, C-09): ACCESS / PORTABILITY export every
 * record with the P3 values decrypted; ERASE anonymises (crypto-shred) unless a legal hold is active, which answers
 * RETAINED_LEGAL until the hold's review date (BR-REC-062).
 */
@Component
class RecDataSubjectRequests implements DataSubjectRequestHandler {

    private final CandidatePrivacyService privacy;
    private final BusinessClock clock;

    RecDataSubjectRequests(CandidatePrivacyService privacy, BusinessClock clock) {
        this.privacy = privacy;
        this.clock = clock;
    }

    @Override
    public String module() {
        return "rec";
    }

    @Override
    public Set<String> subjectTypes() {
        return Set.of(ConsentChecks.CANDIDATE);
    }

    @Override
    public ExportPart export(Request request) {
        Map<String, List<Map<String, Object>>> data = privacy.export(request.subjectId());
        return new ExportPart(data.isEmpty() ? NOT_APPLICABLE : DONE, data, null,
                data.isEmpty() ? List.of() : List.of("Files are in Core's document service (document ids listed)"),
                clock.now());
    }

    @Override
    public Outcome erase(Request request) {
        Optional<Anonymised> result = privacy.eraseForRequest(request.subjectId(), request.requestRef());
        if (result.isEmpty()) {
            return new Outcome(NOT_APPLICABLE, null, null, List.of(), List.of(), null, clock.now());
        }
        Anonymised a = result.get();
        if ("HELD".equals(a.status())) {
            Hold h = privacy.holds(request.subjectId(), true).getFirst();
            return new Outcome(RETAINED_LEGAL, "LEGAL_HOLD", h.reviewOn(), List.of(), a.retained(),
                    "Legal hold: " + h.reason(), clock.now());
        }
        return new Outcome(DONE, "ANONYMISED", null, a.cleared(), a.retained(), null, clock.now());
    }
}
