package vn.yourhrm.recruitment.internal.privacy;

import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.privacy.RetentionHandler;

/**
 * Recruitment's handler of the single SaaS retention scheduler (BR-SAAS-082, BR-REC-061, NFR-REC-009; replaces the
 * local dry-run stand-in of D-rec-dev4-12 as the daily path): categories {@code CANDIDATE} (unsuccessful applicants)
 * and {@code CANDIDATE_TALENT_POOL} (talent-pool consent). SaaS owns the policies (months, legal floors), the holds
 * and the schedule; the cut-off it sends replaces the local {@code yhrm.recruitment.retention.*} months. Every action
 * (PURGE / ANONYMISE / CRYPTO_SHRED) anonymises: the candidate key is destroyed and every P3 / personal column is
 * nulled; ARCHIVE has no meaning for candidates and only counts.
 */
@Component
class RecCandidateRetention implements RetentionHandler {

    static final Set<String> CATEGORIES = Set.of("CANDIDATE", "CANDIDATE_TALENT_POOL");

    private final CandidatePrivacyService privacy;

    RecCandidateRetention(CandidatePrivacyService privacy) {
        this.privacy = privacy;
    }

    @Override
    public String module() {
        return "rec";
    }

    @Override
    public Set<String> categories() {
        return CATEGORIES;
    }

    @Override
    public Result apply(Request request) {
        boolean countOnly = request.dryRun() || "ARCHIVE".equals(request.action());
        var run = privacy.retentionCategory(request.category(), request.cutoff(), request.heldSubjects(), countOnly);
        return new Result(run.eligible(), run.applied(), run.held(), "ARCHIVE".equals(request.action())
                ? "ARCHIVE is not applied to candidates (anonymisation only); counted"
                : "anonymised (candidate key destroyed)");
    }
}
