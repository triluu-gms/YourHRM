package vn.yourhrm.payroll.api;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import vn.yourhrm.shared.common.legal.LegalParameterPackPublished;

/**
 * {@code saas.LegalParameterPackPublished} for Payroll (US-PAY-026): a new legal pack takes effect by configuration
 * only. The kernel reads every legal value from the Legal Parameter Service by key and date (bracket count, rates,
 * caps included), so the next calculation uses the new values without a release; this job handles the runs already
 * calculated with the previous pack. Delivered by the platform event bus once per tenant inside that tenant's
 * {@code TenantContext}; idempotent.
 */
public interface PayrollLegalPackJobs {

    /**
     * A run calculated with an older pack whose period ends on or after the earliest changed date.
     *
     * @param status the run status (APPROVED, PAID, CLOSED: a retro candidate, US-PAY-085)
     */
    record AffectedRun(UUID runId, String runNo, UUID legalEntityId, UUID payGroupId, LocalDate periodStart,
            LocalDate periodEnd, String status, Long legalPackVersion) {
    }

    /**
     * @param relevantKeys    changed keys the payroll reads; empty = the pack does not concern payroll
     * @param changedFrom     the earliest changed date (today when the pack gives none)
     * @param staleRuns       calculated runs not approved yet, now {@code is_stale} ({@code LEGAL_PACK}): they must
     *                        be recalculated before submission / approval
     * @param retroCandidates approved / paid / closed runs whose period the change reaches
     */
    record Summary(long packVersion, Set<String> relevantKeys, LocalDate changedFrom, List<AffectedRun> staleRuns,
            List<AffectedRun> retroCandidates) {
    }

    Summary onLegalPackPublished(LegalParameterPackPublished event);
}
