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
     * @param golden          the golden-pack gate of the version (US-PAY-120, P17-02), for packs that concern
     *                        payroll: APPROVED, REJECTED, PENDING_SIGNOFF, BLOCKING, STALE (verified by another
     *                        golden pack / kernel) or NOT_VERIFIED; null when the pack does not concern payroll
     */
    record Summary(long packVersion, Set<String> relevantKeys, LocalDate changedFrom, List<AffectedRun> staleRuns,
            List<AffectedRun> retroCandidates, String golden) {
    }

    Summary onLegalPackPublished(LegalParameterPackPublished event);

    /**
     * {@code saas.LegalParameterOverridesActivated} of the current tenant (US-SAAS-034, ADR-0010 §4): a new ACTIVE
     * override set changes legal values for this tenant exactly like a pack does.
     *
     * @param overrideVersion the tenant's new override version
     * @param changedKeys     keys whose override lines changed
     * @param effectiveDate   the earliest changed date; null = today
     * @param tenantWide      a TENANT-level override changed: every legal entity's runs are concerned
     * @param legalEntityIds  otherwise only the runs of these legal entities
     */
    record OverridesActivated(int overrideVersion, Set<String> changedKeys, LocalDate effectiveDate,
            boolean tenantWide, Set<UUID> legalEntityIds) {
        public OverridesActivated {
            changedKeys = Set.copyOf(changedKeys);
            legalEntityIds = legalEntityIds == null ? Set.of() : Set.copyOf(legalEntityIds);
        }
    }

    /**
     * @param staleRuns       calculated runs not approved yet with an older override version, now {@code is_stale}
     *                        ({@code LEGAL_OVERRIDE})
     * @param retroCandidates approved / paid / closed runs with an older override version whose period the change
     *                        reaches; their employees become retro cases (cause {@code LEGAL_PACK},
     *                        ref {@code override:<version>})
     */
    record OverrideSummary(int overrideVersion, Set<String> relevantKeys, LocalDate changedFrom,
            List<AffectedRun> staleRuns, List<AffectedRun> retroCandidates) {
    }

    /** Same treatment as {@link #onLegalPackPublished}, for runs calculated with an older override version. */
    OverrideSummary onOverridesActivated(OverridesActivated event);
}
